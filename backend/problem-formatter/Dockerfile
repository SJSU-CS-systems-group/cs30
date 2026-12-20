# Renders a problem statement to HTML for addproblem/addproblems. Stock bapctools builds the
# statement; make4ht converts bt's LaTeX build.
#   docker build -t cs30-problem-formatter backend/problem-formatter
#
#   BT_VERSION   bapctools version, unpatched. render.sh fails loudly if a bump moves what it relies on.
ARG PYTHON_VERSION=3.12
FROM python:${PYTHON_VERSION}-slim

ARG BT_VERSION=2026.12.0

ENV DEBIAN_FRONTEND=noninteractive \
    PYTHONDONTWRITEBYTECODE=1 \
    PYTHONUNBUFFERED=1

# The TeX packages bapctools' bapc.cls needs (frcursive is only in fonts-extra), plus make4ht.
RUN apt-get update && apt-get install -y --no-install-recommends \
        latexmk \
        texlive-latex-extra \
        texlive-fonts-recommended \
        texlive-fonts-extra \
        texlive-lang-english \
        texlive-pictures \
        texlive-science \
        texlive-extra-utils \
        tex4ht \
    && rm -rf /var/lib/apt/lists/* \
    && command -v make4ht

RUN pip install --no-cache-dir bapctools==${BT_VERSION}

COPY cs30-html.cfg /opt/cs30/cs30-html.cfg
COPY render.sh /usr/local/bin/render
RUN chmod 0755 /usr/local/bin/render

ENTRYPOINT ["render"]
