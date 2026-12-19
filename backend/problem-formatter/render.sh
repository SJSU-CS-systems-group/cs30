#!/usr/bin/env bash
# render <problem-dir>
# Writes index.html and problem.css for the problem's English statement into <problem-dir>.
set -euo pipefail
export HOME=/tmp

stmt=$(cd "$1" && pwd)
cd "$stmt"

# bt exits 1 on any warning, so success is judged by the PDF it produced instead.
rm -f problem.*.pdf
bt pdf --no-bar --lang en || true
[[ -e problem.en.pdf ]] || { echo "bt pdf failed to build the statement" >&2; exit 1; }
rm -f problem.*.pdf  # a symlink into this container's /tmp

# bt leaves its prepared LaTeX (problem.tex with samples.tex and constants.tex) in its tmpdir.
shopt -s nullglob
builds=(/tmp/bapctools_*/*/latex/en)
if [[ ${#builds[@]} -ne 1 || ! -f ${builds[0]}/problem.tex ]]; then
    echo "bt's LaTeX build directory not found under /tmp (bapctools layout changed?)" >&2
    exit 1
fi
build=${builds[0]}
cd "$build"

printf '\\def\\lang{en}\\input{problem.tex}\n' > html.tex
bt_latex=$(python3 -c 'import bapctools, os; print(os.path.join(os.path.dirname(bapctools.__file__), "resources", "latex"))')
# The same search path bt gives latexmk; samples.tex names files relative to the problem's parent.
if ! TEXINPUTS="$build:$(dirname "$stmt"):$bt_latex:" make4ht -c /opt/cs30/cs30-html.cfg -d out html.tex > make4ht.log 2>&1 \
    || [[ ! -f out/html.html ]] || grep -q '^! ' html.log; then
    tail -n 40 make4ht.log >&2
    grep -A5 '^! ' html.log >&2 || true
    echo "make4ht failed" >&2
    exit 1
fi

cat out/html.css - > "$stmt/problem.css" <<'CSS'
/* The app's statement panel sets the page width and colors, not tex4ht. */
body { max-width: none; margin: 0; padding: 0; }
pre.lstinputlisting span { color: inherit !important; }
.verse span[style*="margin-right"] { margin-right: 0 !important; }
/* The contest letter bt puts before the title. */
.titlemark { display: none; }
/* Sample tables span the full width, like tabularx{\textwidth} in print. */
div.sample table.tabular { width: 100%; table-layout: fixed; border-collapse: collapse; margin: 1em 0; }
div.sample table.tabular td { width: 50%; border: 1px solid; padding: 0.3em 0.5em; vertical-align: top; }
div.sample table.tabular tr.hline { display: none; }
div.sample pre { margin: 0; white-space: pre-wrap; overflow-wrap: anywhere; }
CSS

# The frontend serves only index.html and problem.css, so images go in as data URIs.
python3 - out "$stmt/index.html" <<'PY'
import base64, mimetypes, re, sys
from pathlib import Path

out, dest = Path(sys.argv[1]), Path(sys.argv[2])

def embed(m):
    f = out / m.group(2)
    mime = mimetypes.guess_type(f.name)[0]
    if not f.is_file() or not mime or not mime.startswith("image/"):
        sys.exit(f"statement image cannot be embedded: {m.group(2)}")
    return f"{m.group(1)}data:{mime};base64,{base64.b64encode(f.read_bytes()).decode()}{m.group(3)}"

html = (out / "html.html").read_text()
dest.write_text(re.sub(r"""(<img\b[^>]*?\bsrc=['"])(?!data:)([^'"]+)(['"])""", embed, html))
PY
