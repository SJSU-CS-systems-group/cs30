#!/usr/bin/env bash
#
# cs30 release updater.
#
# Installs published GitHub Releases. Modelled on `apt upgrade`: it shows what would
# change and asks before doing it, and it never modifies a running jar in place.
#
#   cs30-update              show what is available, ask, then update
#   cs30-update --check      report only, change nothing
#   cs30-update --yes        skip the prompt (for scripts and timers)
#   cs30-update v1.2.3       install a specific version
#   cs30-update --rollback   go back to the previous release
#   cs30-update --list       show what is installed locally
#
# Layout under /opt/cs30:
#
#   releases/v1.2.3/{cs30.jar, kt-judge.jar}   one directory per version
#   current -> releases/v1.2.3                 the ONLY symlink
#
# systemd units must reach the jars through current:
#
#   ExecStart=/usr/bin/java -jar /opt/cs30/current/cs30.jar serve
#
# One symlink and no aliases, deliberately. A second name for the same jar invites
# someone to `cp` a build over it, which writes straight through into a release directory
# and quietly makes v1.2.3 no longer v1.2.3 — destroying the thing rollback relies on.
#
# Keeping old versions on disk is what makes rollback instant and possible with no
# network. A running JVM holds its jar open, so updating means switching a symlink to a
# new directory, never overwriting a file in place.
#
# Environment overrides:
#   CS30_APP_ROOT      default /opt/cs30
#   CS30_REPO          default SJSU-CS-systems-group/cs30
#   CS30_HEALTH_URL    default https://127.0.0.1/health
#   CS30_JUDGE_URL     default http://127.0.0.1:8000
#   CS30_KEEP          how many releases to keep (default 3)
#   CS30_JUDGE_IMAGE   image ref the judge expects (default <sandbox>:latest). The pulled
#                      per-release image is retagged to this, because the judge's /ready
#                      probe inspects that exact string. Set it if judge.image is not
#                      :latest, or /ready will 503 after an update.
#   CS30_FORMATTER_IMAGE    published problem formatter image (default
#                      ghcr.io/sjsu-cs-systems-group/cs30-problem-formatter)
#   CS30_FORMATTER_LOCAL    name the backend runs it as for addproblem (default
#                      cs30-problem-formatter). The pulled per-release image is retagged to it.
#
set -euo pipefail

REPO="${CS30_REPO:-SJSU-CS-systems-group/cs30}"
APP_ROOT="${CS30_APP_ROOT:-/opt/cs30}"
HEALTH_URL="${CS30_HEALTH_URL:-https://127.0.0.1/health}"
JUDGE_URL="${CS30_JUDGE_URL:-http://127.0.0.1:8000}"
KEEP="${CS30_KEEP:-3}"
SANDBOX_IMAGE="${CS30_SANDBOX_IMAGE:-ghcr.io/sjsu-cs-systems-group/judge-sandbox}"
JUDGE_IMAGE="${CS30_JUDGE_IMAGE:-$SANDBOX_IMAGE:latest}"
FORMATTER_IMAGE="${CS30_FORMATTER_IMAGE:-ghcr.io/sjsu-cs-systems-group/cs30-problem-formatter}"
FORMATTER_LOCAL="${CS30_FORMATTER_LOCAL:-cs30-problem-formatter}"

BACKEND_UNIT="${CS30_BACKEND_UNIT:-cs30.service}"
JUDGE_UNIT="${CS30_JUDGE_UNIT:-kt-judge.service}"

RELEASES="$APP_ROOT/releases"
CURRENT="$APP_ROOT/current"

log()  { printf '%s\n' "$*"; }
warn() { printf 'WARNING: %s\n' "$*" >&2; }
die()  { printf 'ERROR: %s\n' "$*" >&2; exit 1; }
bold() { printf '\033[1m%s\033[0m\n' "$*"; }

# ---------------------------------------------------------------------------- args

TARGET_TAG=""
CHECK_ONLY=0
ASSUME_YES=0
DO_ROLLBACK=0
LIST_ONLY=0

while [ $# -gt 0 ]; do
  case "$1" in
    --check)    CHECK_ONLY=1 ;;
    -y|--yes)   ASSUME_YES=1 ;;
    --rollback) DO_ROLLBACK=1 ;;
    --list)     LIST_ONLY=1 ;;
    -h|--help)  sed -n '3,30p' "$0" | sed 's/^# \{0,1\}//'; exit 0 ;;
    -*)         die "unknown option: $1  (try --help)" ;;
    *)
      [ -z "$TARGET_TAG" ] || die "only one version can be given"
      case "$1" in v*) TARGET_TAG="$1" ;; *) TARGET_TAG="v$1" ;; esac
      ;;
  esac
  shift
done

command -v curl >/dev/null || die "curl is not installed"

# ------------------------------------------------------------------- installed state

# The live version is the name of whatever 'current' points at. No state file that can
# drift away from what is actually on disk.
installed_version() {
  [ -L "$CURRENT" ] || return 0
  basename "$(readlink -f "$CURRENT")"
}

# Version stamped into a jar at build time. Used only to label a pre-existing flat
# install during migration.
jar_version() {
  command -v unzip >/dev/null || return 0
  unzip -p "$1" META-INF/MANIFEST.MF 2>/dev/null \
    | tr -d '\r' | sed -n 's/^Implementation-Version: //p' | head -1
}

# An install predating this script has the jars sitting loose in $APP_ROOT. Move them
# into the releases layout so there is something to roll back to, rather than silently
# leaving the old jars to be overwritten.
migrate_flat_layout() {
  [ -L "$CURRENT" ] && return 0
  [ -f "$APP_ROOT/cs30.jar" ] && [ ! -L "$APP_ROOT/cs30.jar" ] || return 0

  local v
  v="$(jar_version "$APP_ROOT/cs30.jar")"
  [ -n "$v" ] || v="unknown"
  case "$v" in v*) ;; *) v="v$v" ;; esac

  log "Found jars directly in $APP_ROOT with no release layout."
  log "Moving them into releases/$v so they remain available to roll back to."
  log ""

  mkdir -p "$RELEASES/$v"
  mv "$APP_ROOT/cs30.jar" "$RELEASES/$v/cs30.jar"
  [ -f "$APP_ROOT/kt-judge.jar" ] && [ ! -L "$APP_ROOT/kt-judge.jar" ] \
    && mv "$APP_ROOT/kt-judge.jar" "$RELEASES/$v/kt-judge.jar"

  ln -sfn "$RELEASES/$v" "$CURRENT"
  log "Migrated to releases/$v. Units must point at $APP_ROOT/current/."
  log ""
}

mkdir -p "$RELEASES"
migrate_flat_layout

INSTALLED="$(installed_version)"

if [ "$LIST_ONLY" -eq 1 ]; then
  bold "Installed releases in $RELEASES"
  if [ -d "$RELEASES" ] && [ -n "$(ls -A "$RELEASES" 2>/dev/null)" ]; then
    for d in "$RELEASES"/*; do
      [ -d "$d" ] || continue
      if [ "$(basename "$d")" = "$INSTALLED" ]; then
        printf '  %-14s (current)\n' "$(basename "$d")"
      else
        printf '  %s\n' "$(basename "$d")"
      fi
    done
  else
    log "  none"
  fi
  exit 0
fi

# ------------------------------------------------------------------ target version

if [ "$DO_ROLLBACK" -eq 1 ]; then
  [ -n "$TARGET_TAG" ] && die "--rollback takes no version"

  # Most recently modified release that is not the live one.
  PREV="$(ls -1t "$RELEASES" 2>/dev/null | grep -vx "$INSTALLED" | head -1 || true)"
  [ -n "$PREV" ] || die "no previous release on disk to roll back to (see --list)"
  TARGET_TAG="$PREV"
  log "Rolling back to $TARGET_TAG"
fi

if [ -n "$TARGET_TAG" ]; then
  TAG="$TARGET_TAG"
else
  # /releases/latest redirects to /releases/tag/<newest non-prerelease>. Reading the
  # redirect needs no API call, no token, and no jq — and skips prereleases.
  TAG="$(basename "$(curl -fsSLI -o /dev/null -w '%{url_effective}' \
    "https://github.com/$REPO/releases/latest")")" \
    || die "could not reach github.com/$REPO"

  case "$TAG" in
    v*) ;;
    *)  die "no published release found. Tag one, or name a version." ;;
  esac
fi

# ---------------------------------------------------------------------- the report

bold "cs30"
printf '  Installed:  %s\n' "${INSTALLED:-none}"
printf '  Available:  %s\n' "$TAG"
log ""

if [ "$INSTALLED" = "$TAG" ] && [ "$DO_ROLLBACK" -eq 0 ]; then
  log "Already up to date."
  exit 0
fi

if [ "$CHECK_ONLY" -eq 1 ]; then
  log "An update is available. Run 'cs30-update' to install it."
  exit 0
fi

# Release notes make the approval an informed one rather than a reflex. Best effort:
# no jq, no network, or a missing release body all just mean no notes.
if [ "$DO_ROLLBACK" -eq 0 ] && command -v jq >/dev/null; then
  NOTES="$(curl -fsS "https://api.github.com/repos/$REPO/releases/tags/$TAG" 2>/dev/null \
    | jq -r '.body // ""' || true)"

  if [ -n "$NOTES" ]; then
    # Just the change lines, without the "## What's Changed" heading, the trailing
    # "Full Changelog" link, or the by-whom-and-where tail on each line. A wall of text
    # gets skimmed, which defeats the point of showing it at all.
    TRIMMED="$(printf '%s\n' "$NOTES" \
      | sed -n 's/^\* //p' \
      | sed 's/ by @.*$//')"
    [ -n "$TRIMMED" ] || TRIMMED="$NOTES"

    TOTAL="$(printf '%s\n' "$TRIMMED" | wc -l | tr -d ' ')"
    bold "  Changes"
    printf '%s\n' "$TRIMMED" | head -10 | sed 's/^/    - /'
    [ "$TOTAL" -gt 10 ] && printf '    ... and %s more\n' "$((TOTAL - 10))"
    printf '    https://github.com/%s/releases/tag/%s\n' "$REPO" "$TAG"
    log ""
  fi
fi

bold "  This will"
printf '    - install %s into %s\n' "$TAG" "$RELEASES/$TAG"
printf '    - restart %s and %s (a few seconds of downtime)\n' "$JUDGE_UNIT" "$BACKEND_UNIT"
printf '    - roll back automatically if the backend does not come back up\n'
log ""

# Rollback restores jars, not data. Hibernate runs with ddl-auto=update, so a release
# that changed the schema has already migrated the database by the time anyone notices a
# problem, and going back to older jars does not undo that.
warn "Rollback restores jars only. It does not revert database schema changes."
log ""

if [ "$ASSUME_YES" -eq 0 ]; then
  # No terminal means nobody can answer, so refuse rather than guess. Silently assuming
  # "yes" here would turn every cron job and pipeline into an unattended deploy.
  if [ ! -r /dev/tty ]; then
    die "no terminal to prompt on. Re-run with --yes to update without asking."
  fi

  # Read from the terminal, not stdin, so this still prompts when piped from curl.
  printf 'Proceed? [y/N] '
  read -r reply < /dev/tty || reply=""
  case "$reply" in
    [yY]|[yY][eE][sS]) ;;
    *) log "Cancelled. Nothing was changed."; exit 0 ;;
  esac
  log ""
fi

# ------------------------------------------------------------------------ download

# Already on disk (a rollback, or a re-run) means nothing to fetch.
if [ -f "$RELEASES/$TAG/cs30.jar" ] && [ -f "$RELEASES/$TAG/kt-judge.jar" ]; then
  log "==> $TAG is already downloaded"
else
  STAGE="$(mktemp -d)"
  trap 'rm -rf "$STAGE"' EXIT

  log "==> downloading $TAG"
  for asset in cs30.jar kt-judge.jar SHA256SUMS.txt; do
    curl -fL --retry 3 --progress-bar -o "$STAGE/$asset" \
      "https://github.com/$REPO/releases/download/$TAG/$asset" \
      || die "could not download $asset from $TAG"
  done

  # Verify before anything reaches a release directory, so a truncated download can
  # never become an installed release.
  log "==> verifying"
  ( cd "$STAGE" && sha256sum -c SHA256SUMS.txt ) || die "checksum verification failed"

  mkdir -p "$RELEASES/$TAG"
  install -m 644 "$STAGE/cs30.jar"     "$RELEASES/$TAG/cs30.jar"
  install -m 644 "$STAGE/kt-judge.jar" "$RELEASES/$TAG/kt-judge.jar"
  chmod 755 "$RELEASES/$TAG"
fi

# ------------------------------------------------------------------- sandbox image

# The judge resolves its sandbox from judge.image and /ready inspects that exact string,
# so pulling the versioned tag is not enough — it also has to answer to the configured
# name. Retagging locally does that without touching hand-managed config.
install_image() {
  command -v docker >/dev/null || { warn "docker not installed — skipping sandbox image"; return 0; }

  if docker pull --quiet "$SANDBOX_IMAGE:$TAG" >/dev/null 2>&1; then
    # The judge's /ready probe inspects the exact ref from judge.image, so the pulled
    # per-release image has to also answer to that name. Retagging locally does it without
    # touching hand-managed config.
    [ "$JUDGE_IMAGE" = "$SANDBOX_IMAGE:$TAG" ] || docker tag "$SANDBOX_IMAGE:$TAG" "$JUDGE_IMAGE"

    # Record the digest so a rollback can restore this exact image.
    docker image inspect --format '{{if .RepoDigests}}{{index .RepoDigests 0}}{{end}}' \
      "$SANDBOX_IMAGE:$TAG" > "$RELEASES/$TAG/judge-image" 2>/dev/null || true
    log "==> sandbox image $TAG in place as $JUDGE_IMAGE"
  else
    warn "could not pull $SANDBOX_IMAGE:$TAG — judge /ready may 503"
    warn "  the GHCR package may be private; 'docker login ghcr.io' or make it public"
  fi
}

install_image

# The backend renders problem statements (addproblem) with this image, under the fixed local
# name FORMATTER_LOCAL. Not fatal: without it only adding problems fails, not the site.
install_formatter_image() {
  command -v docker >/dev/null || { warn "docker not installed - skipping problem formatter image"; return 0; }

  if docker pull --quiet "$FORMATTER_IMAGE:$TAG" >/dev/null 2>&1; then
    docker tag "$FORMATTER_IMAGE:$TAG" "$FORMATTER_LOCAL"
    # Record the digest so a rollback can restore this exact image.
    docker image inspect --format '{{if .RepoDigests}}{{index .RepoDigests 0}}{{end}}' \
      "$FORMATTER_IMAGE:$TAG" > "$RELEASES/$TAG/formatter-image" 2>/dev/null || true
    log "==> problem formatter image $TAG in place as $FORMATTER_LOCAL"
  else
    warn "could not pull $FORMATTER_IMAGE:$TAG - adding problems will fail until it is in place"
    warn "  the GHCR package may be private; 'docker login ghcr.io' or make it public"
  fi
}

install_formatter_image

# -------------------------------------------------------------------------- switch

PREV_RELEASE=""
[ -L "$CURRENT" ] && PREV_RELEASE="$(readlink -f "$CURRENT")"

# The atomic step. Everything above this line is reversible by deleting a directory.
ln -sfn "$RELEASES/$TAG" "$CURRENT"
log "==> current -> $TAG"

if ! command -v systemctl >/dev/null; then
  warn "systemd not available — jars are installed but nothing was restarted"
  exit 0
fi

rollback() {
  warn "rolling back"
  [ -n "$PREV_RELEASE" ] || die "no previous release to roll back to — services are down"

  ln -sfn "$PREV_RELEASE" "$CURRENT"

  # Put the previous release's sandbox image back under the ref the judge inspects, so a
  # rollback reverts the image as well as the jars.
  if [ -r "$PREV_RELEASE/judge-image" ] && command -v docker >/dev/null; then
    docker tag "$(cat "$PREV_RELEASE/judge-image")" "$JUDGE_IMAGE" 2>/dev/null \
      || warn "could not restore the previous sandbox image"
  fi
  if [ -r "$PREV_RELEASE/formatter-image" ] && command -v docker >/dev/null; then
    docker tag "$(cat "$PREV_RELEASE/formatter-image")" "$FORMATTER_LOCAL" 2>/dev/null \
      || warn "could not restore the previous problem formatter image"
  fi

  systemctl restart "$JUDGE_UNIT"   || true
  systemctl restart "$BACKEND_UNIT" || true
  die "rolled back to $(basename "$PREV_RELEASE"). Nothing was upgraded."
}

# Judge first — the backend calls it on startup — but never fatal. A broken judge stops
# grading; it should not take the site down or block the update.
log "==> restarting $JUDGE_UNIT"
if systemctl restart "$JUDGE_UNIT" 2>/dev/null; then
  judge_up=""
  for _ in $(seq 1 10); do
    sleep 3
    curl -fsS --max-time 5 "$JUDGE_URL/health" >/dev/null 2>&1 && { judge_up=1; break; }
  done

  if [ -n "$judge_up" ]; then
    if curl -fsS --max-time 5 "$JUDGE_URL/ready" >/dev/null 2>&1; then
      log "    judge ready"
    else
      warn "judge is up but not ready (docker or sandbox image) — continuing"
    fi
  else
    warn "judge did not come up — continuing"
  fi
else
  warn "$JUDGE_UNIT is not installed or failed to restart — continuing"
fi

# Backend second. This one is the gate.
log "==> restarting $BACKEND_UNIT"
systemctl restart "$BACKEND_UNIT" || rollback

for _ in $(seq 1 20); do
  sleep 3
  if curl -fsS --insecure --max-time 5 "$HEALTH_URL" >/dev/null 2>&1; then
    log ""
    bold "Updated to $TAG."

    # Keep a few old releases so rollback always has a target. Never touches the live one.
    ( cd "$RELEASES" && ls -1t | grep -vx "$TAG" | tail -n "+$KEEP" | xargs -r rm -rf -- )
    exit 0
  fi
done

warn "backend did not pass its health check"
rollback
