#!/usr/bin/env bash
#
# One-time setup of a cs30 server on a fresh Ubuntu/Debian VPS. Safe to re-run: it never
# overwrites an existing config file and skips what is already in place.
#
#   sudo ./cs30-install.sh
#
# Before running:
#   1. A DNS name pointing at this server, and ports 443 (and 22) open.
#   2. The TLS certificate for it in /etc/ssl/cs30/fullchain.pem and /etc/ssl/cs30/privkey.pem.
#   3. A Google OAuth client (Google Cloud Console > APIs & Services > Credentials > Create
#      OAuth client ID > Web application). The script prints the redirect URIs to register.
#
# It asks for anything below that is not already set in the environment:
#   CS30_DOMAIN               e.g. cs30.example.edu
#   CS30_ADMIN_EMAIL          Google account that can open /admin
#   CS30_GOOGLE_CLIENT_ID
#   CS30_GOOGLE_CLIENT_SECRET
#   CS30_TIMEZONE             default America/Los_Angeles
#   CS30_CANVAS_URL           optional, e.g. https://sjsu.instructure.com
#
set -euo pipefail

APP_ROOT=/opt/cs30
BACKEND_USER=cs30backend
JUDGE_USER=cs30judge
POOL_GROUP=cs30problems
CERT_DIR=/etc/ssl/cs30
BACKEND_HOME=/home/$BACKEND_USER
JUDGE_HOME=/home/$JUDGE_USER
POOL_DIR=$BACKEND_HOME/problems
STUDENTS_DIR=$BACKEND_HOME/students
BACKEND_CONF=$BACKEND_HOME/.config/cs30.properties
JUDGE_CONF=$JUDGE_HOME/judge.properties
BACKUP_DIR=/var/backups/cs30-db
REPO=SJSU-CS-systems-group/cs30

step() { printf '\n\033[1m== %s ==\033[0m\n' "$*"; }
log()  { printf '  %s\n' "$*"; }
die()  { printf 'ERROR: %s\n' "$*" >&2; exit 1; }

# ask VAR "question" [default] [secret]: keeps VAR if already set, otherwise reads the terminal.
ask() {
  local var=$1 question=$2 default=${3:-} secret=${4:-} reply
  [ -n "${!var:-}" ] && return 0
  [ -r /dev/tty ] || die "$var is not set and there is no terminal to ask on"
  if [ -n "$secret" ]; then
    read -rsp "$question: " reply < /dev/tty; echo
  else
    read -rp "$question${default:+ [$default]}: " reply < /dev/tty
  fi
  printf -v "$var" '%s' "${reply:-$default}"
}

[ "$(id -u)" -eq 0 ] || die "run as root: sudo $0"
command -v apt-get >/dev/null || die "only Ubuntu/Debian (apt) is supported"

step "Certificate"
[ -f "$CERT_DIR/fullchain.pem" ] && [ -f "$CERT_DIR/privkey.pem" ] || die \
  "put the certificate in $CERT_DIR/fullchain.pem and the key in $CERT_DIR/privkey.pem, then re-run"
log "found $CERT_DIR/fullchain.pem and privkey.pem"

step "Settings"
if [ -f "$BACKEND_CONF" ]; then
  log "$BACKEND_CONF exists, keeping it (delete it to be asked again)"
else
  ask CS30_DOMAIN "Domain name of this server (e.g. cs30.example.edu)"
  ask CS30_ADMIN_EMAIL "Admin Google email"
  log "Register these redirect URIs on the Google OAuth client:"
  for p in callback ta/callback admin/callback; do log "  https://$CS30_DOMAIN/$p"; done
  ask CS30_GOOGLE_CLIENT_ID "Google OAuth client id"
  ask CS30_GOOGLE_CLIENT_SECRET "Google OAuth client secret" "" secret
  ask CS30_TIMEZONE "Timezone" "America/Los_Angeles"
  ask CS30_CANVAS_URL "Canvas URL (empty if not used)"
  [ -n "$CS30_DOMAIN" ] && [ -n "$CS30_ADMIN_EMAIL" ] && [ -n "$CS30_GOOGLE_CLIENT_ID" ] \
    && [ -n "$CS30_GOOGLE_CLIENT_SECRET" ] || die "domain, admin email and Google client id/secret are required"
fi

step "Packages"
export DEBIAN_FRONTEND=noninteractive
apt-get update -q
apt-get install -y -q openjdk-21-jre-headless git postgresql docker.io acl curl unzip jq openssl sudo
systemctl enable --now postgresql docker

step "Users and groups"
getent group "$POOL_GROUP" >/dev/null || groupadd --system "$POOL_GROUP"
for u in "$BACKEND_USER" "$JUDGE_USER"; do
  id "$u" >/dev/null 2>&1 || useradd --system --create-home --shell /usr/sbin/nologin "$u"
  # Backend: docker for the problem formatter. Judge: docker for the sandbox. Both root-equivalent.
  usermod -aG "$POOL_GROUP,docker" "$u"
done
log "$BACKEND_USER, $JUDGE_USER in $POOL_GROUP and docker"

step "Directories"
install -d -m 755 "$APP_ROOT" "$APP_ROOT/scripts"
install -d -o "$BACKEND_USER" -g "$BACKEND_USER" -m 700 "$BACKEND_HOME/.config" "$BACKUP_DIR"
# The judge reads the pool through the backend's home: traverse only, no listing.
setfacl -m g:"$POOL_GROUP":x "$BACKEND_HOME"
install -d -o "$BACKEND_USER" -g "$POOL_GROUP" -m 2750 "$POOL_DIR"
setfacl -d -m g:"$POOL_GROUP":rX "$POOL_DIR"
install -d -o "$BACKEND_USER" -g "$BACKEND_USER" -m 2700 "$STUDENTS_DIR"
for d in "$POOL_DIR" "$STUDENTS_DIR"; do
  [ -d "$d/.git" ] || sudo -u "$BACKEND_USER" git -C "$d" init -q
done
chgrp "$BACKEND_USER" "$CERT_DIR" "$CERT_DIR/privkey.pem"
chmod 750 "$CERT_DIR"; chmod 640 "$CERT_DIR/privkey.pem"
log "problem pool $POOL_DIR, student repos $STUDENTS_DIR"

step "Database and backend config"
if [ ! -f "$BACKEND_CONF" ]; then
  DB_PASS=$(openssl rand -hex 24)
  if sudo -u postgres psql -tAc "SELECT 1 FROM pg_roles WHERE rolname='cs30'" | grep -q 1; then
    sudo -u postgres psql -qc "ALTER ROLE cs30 WITH LOGIN PASSWORD '$DB_PASS'"
  else
    sudo -u postgres psql -qc "CREATE ROLE cs30 WITH LOGIN PASSWORD '$DB_PASS'"
  fi
  sudo -u postgres psql -tAc "SELECT 1 FROM pg_database WHERE datname='cs30db'" | grep -q 1 \
    || sudo -u postgres createdb -O cs30 cs30db
  install -o "$BACKEND_USER" -g "$BACKEND_USER" -m 600 /dev/null "$BACKEND_CONF"
  cat > "$BACKEND_CONF" <<EOF
server.port=443
server.ssl.enabled=true
server.ssl.certificate=$CERT_DIR/fullchain.pem
server.ssl.certificate-private-key=$CERT_DIR/privkey.pem
server.compression.enabled=true
server.compression.mime-types=text/html,text/css,text/plain,application/javascript,text/javascript,application/json,application/wasm,image/svg+xml
app.timezone=$CS30_TIMEZONE

spring.datasource.url=jdbc:postgresql://localhost:5432/cs30db
spring.datasource.username=cs30
spring.datasource.password=$DB_PASS
spring.jpa.hibernate.ddl-auto=update

google.client-id=$CS30_GOOGLE_CLIENT_ID
google.client-secret=$CS30_GOOGLE_CLIENT_SECRET
google.redirect-uri=https://$CS30_DOMAIN/callback
google.ta-redirect-uri=https://$CS30_DOMAIN/ta/callback
google.admin-redirect-uri=https://$CS30_DOMAIN/admin/callback
admin-email=$CS30_ADMIN_EMAIL

cs30.backend.url=https://$CS30_DOMAIN
judge.url=http://127.0.0.1:8000
docker.path=/usr/bin/docker
backup.directory=$BACKUP_DIR
cs30.kiosk-secret=$(openssl rand -hex 24)
cs30.allowed-ips=

canvas.url=$CS30_CANVAS_URL
canvas.token=
# CLI token for the cs30 command, from the admin dashboard
cs30.cli.token=
EOF
  log "wrote $BACKEND_CONF (database password generated)"
fi

step "Judge config"
if [ -f "$JUDGE_CONF" ]; then
  log "$JUDGE_CONF exists, keeping it"
else
  install -o "$JUDGE_USER" -g "$JUDGE_USER" -m 600 /dev/null "$JUDGE_CONF"
  cat > "$JUDGE_CONF" <<EOF
server.port=8000
judge.image=ghcr.io/sjsu-cs-systems-group/judge-sandbox:latest
judge.concurrency.max-queue-size=100
judge.timeouts.run-all-wall-seconds=60
judge.limits.max-custom-cases=3
judge.sandbox.memory-mb=2560
judge.sandbox.group=$POOL_GROUP
EOF
  log "wrote $JUDGE_CONF"
fi

step "Services"
cat > /etc/systemd/system/cs30.service <<EOF
[Unit]
Description=CS30 course platform
After=network.target postgresql.service
Wants=postgresql.service

[Service]
Type=simple
WorkingDirectory=$APP_ROOT
User=$BACKEND_USER
SupplementaryGroups=$POOL_GROUP
AmbientCapabilities=CAP_NET_BIND_SERVICE
ExecStart=/usr/bin/java -jar $APP_ROOT/current/cs30.jar serve
Restart=on-failure
RestartSec=5
SuccessExitStatus=143
StandardOutput=journal
StandardError=journal

[Install]
WantedBy=multi-user.target
EOF
cat > /etc/systemd/system/kt-judge.service <<EOF
[Unit]
Description=CS30 Kotlin Judge
After=docker.service
Requires=docker.service

[Service]
Type=simple
User=$JUDGE_USER
SupplementaryGroups=$POOL_GROUP
WorkingDirectory=$APP_ROOT
ExecStart=/usr/bin/java -jar $APP_ROOT/current/kt-judge.jar --spring.config.location=file:$JUDGE_CONF --server.address=127.0.0.1 --server.ssl.enabled=false
Restart=on-failure
RestartSec=2
SuccessExitStatus=143
StandardOutput=journal
StandardError=journal

[Install]
WantedBy=multi-user.target
EOF
systemctl daemon-reload
systemctl enable -q cs30.service kt-judge.service
log "installed and enabled cs30.service and kt-judge.service"

step "Commands"
here=$(cd "$(dirname "$0")" && pwd)
if [ -f "$here/cs30-update.sh" ]; then
  install -m 755 "$here/cs30-update.sh" "$APP_ROOT/scripts/cs30-update.sh"
else
  curl -fsSL -o "$APP_ROOT/scripts/cs30-update.sh" \
    "https://raw.githubusercontent.com/$REPO/main/scripts/cs30-update.sh"
  chmod 755 "$APP_ROOT/scripts/cs30-update.sh"
fi
ln -sfn "$APP_ROOT/scripts/cs30-update.sh" /usr/local/bin/cs30-update
cat > /usr/local/bin/cs30 <<EOF
#!/bin/sh
# The cs30 CLI, as the backend user so it reads $BACKEND_CONF.
exec sudo -u $BACKEND_USER -H /usr/bin/java -jar $APP_ROOT/current/cs30.jar "\$@"
EOF
chmod 755 /usr/local/bin/cs30
log "cs30-update and cs30 are on the PATH"

step "Latest release"
cs30-update --yes

domain=$(sed -n 's|^cs30.backend.url=||p' "$BACKEND_CONF")
cat <<EOF

$(printf '\033[1mcs30 is running at %s\033[0m' "$domain")

Next:
  1. Sign in at $domain/admin with the admin email and create a CLI token.
  2. In a course YAML set
       problemGitRepo: $POOL_DIR
       studentGitRepo: $STUDENTS_DIR
     then:  cs30 --token <token> addcourse --course-file course.yml
  3. Add problems (2025-09 packages; the folder must be readable by $BACKEND_USER):
       cs30 --token <token> addproblems <dir>

Later: 'sudo cs30-update' installs new releases, 'sudo journalctl -u cs30 -f' shows logs.
EOF
