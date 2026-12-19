#!/usr/bin/env bash
# render <problem-dir>
# Writes index.html and problem.css for the problem's English statement into <problem-dir>.
set -euo pipefail
export HOME=/tmp

stmt=$(cd "$1" && pwd)
cd "$stmt"

# bt exits 1 on any warning, so success is judged by the PDF it produced instead.
rm -f problem.*.pdf
bt pdf --no-bar --no-time-limit --lang en || true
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

# problemtools' problem.css, which the app showed before, mapped onto make4ht's markup.
cat out/html.css - > "$stmt/problem.css" <<'CSS'
body { max-width: none; margin: 0; padding: 0; }
.problemheader { text-align: center; }
.problembody { font-family: 'Times New Roman', Georgia, serif; font-size: 1.1em; text-align: justify; padding-top: 1.5em; }
.problembody h2, .problembody h3, div.sample tr:first-child td { font-family: Arial, Helvetica, sans-serif; }
.problembody h3.likesectionHead { font-size: 1.5em; }
.problembody p { text-align: justify; }
td { vertical-align: top; }
.verse { margin: 1em 40px; }
.verse p, .verseline { margin: 0; }
.verse span[style*="margin-right"] { display: none; }
div.sample > p:empty, div.sample > p.noindent:empty { display: none; }
div.sample table.tabular { width: 100%; table-layout: fixed; border-collapse: separate; border-spacing: 2px; margin: 0; }
div.sample table.tabular td { width: 50%; border: 0; padding: 1px; white-space: normal !important; }
div.sample tr:first-child td { font-weight: bold; }
div.sample tr:first-child span { font-size: inherit; font-family: inherit; }
div.sample tr:not(:first-child):not(.hline) td { border-width: 1px; border-style: solid; }
div.sample tr.hline { display: none; }
div.sample table.tabular, div.sample colgroup { border: 0 !important; }
div.sample pre { margin: 0; white-space: pre-wrap; overflow-wrap: anywhere; font-family: monospace; }
div.sample pre .label { display: none; }
div.sample pre span { font-family: inherit; font-size: inherit; color: inherit !important; }
CSS

# The page problemtools made: a centered title and problem ID, the body in a problembody block.
# The frontend serves only index.html and problem.css, so images go in as data URIs.
python3 - out "$stmt/index.html" "$(basename "$stmt")" <<'PY'
import base64, html as htmllib, mimetypes, re, sys
from pathlib import Path

out, dest, problem_id = Path(sys.argv[1]), Path(sys.argv[2]), sys.argv[3]

def embed(m):
    f = out / m.group(2)
    mime = mimetypes.guess_type(f.name)[0]
    if not f.is_file() or not mime or not mime.startswith("image/"):
        sys.exit(f"statement image cannot be embedded: {m.group(2)}")
    return f"{m.group(1)}data:{mime};base64,{base64.b64encode(f.read_bytes()).decode()}{m.group(3)}"

def header(m):
    title = re.sub(r"<span class='titlemark'>.*?</span>|<a [^>]*></a>", "", m.group(1), flags=re.S).strip()
    return (f'<div class="problemheader"><h1>{title}</h1>'
            f'<h3>Problem ID: {htmllib.escape(problem_id)}</h3></div>')

html = (out / "html.html").read_text()
html, found = re.subn(r"<h3 class='sectionHead'[^>]*>(.*?)</h3>", header, html, count=1, flags=re.S)
if not found:
    sys.exit("problem title heading not found in make4ht output")
html = re.sub(r"<body[^>]*>", r'\g<0><div class="problembody">', html, count=1).replace("</body>", "</div></body>", 1)
dest.write_text(re.sub(r"""(<img\b[^>]*?\bsrc=['"])(?!data:)([^'"]+)(['"])""", embed, html))
PY
