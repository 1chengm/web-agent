FROM node:20-bookworm-slim

ENV npm_config_registry=https://registry.npmmirror.com
ENV PIP_INDEX_URL=https://mirrors.aliyun.com/pypi/simple/
ENV PIP_TRUSTED_HOST=mirrors.aliyun.com

RUN apt-get update && apt-get install -y --no-install-recommends \
      python3 python3-venv python3-pip git curl ca-certificates \
      chromium fonts-noto-cjk fonts-noto-color-emoji fontconfig \
 && rm -rf /var/lib/apt/lists/* \
 && python3 -m venv /opt/venv \
 && /opt/venv/bin/pip install --no-cache-dir --upgrade pip \
 && /opt/venv/bin/pip install --no-cache-dir \
      pandas numpy matplotlib pillow seaborn \
      openpyxl python-docx python-pptx pypdf "pymupdf<2" reportlab markdown \
      requests beautifulsoup4 lxml \
 && fc-cache -fv \
 && npm install -g pnpm@9 agent-browser esbuild \
 && npm cache clean --force \
 && useradd -m -s /bin/bash agent \
 && mkdir -p /workspace /opt/vue-starter /opt/pnpm-store /usr/local/lib/epsilon-ptc \
 && chown -R agent:agent /workspace /opt/vue-starter /opt/pnpm-store /opt/venv

COPY scripts/html2pdf.mjs /usr/local/lib/epsilon-ptc/html2pdf.mjs
COPY scripts/ptc-runner.mjs /usr/local/lib/epsilon-ptc/runner.mjs
RUN chmod 0755 /usr/local/lib/epsilon-ptc/html2pdf.mjs /usr/local/lib/epsilon-ptc/runner.mjs \
 && ln -sf /usr/local/lib/epsilon-ptc/html2pdf.mjs /usr/local/bin/html2pdf

# Global env so USER agent inherits registry, shared offline store, Python venv, and headless Chromium for agent-browser
ENV PATH="/opt/venv/bin:${PATH}"
ENV MPLCONFIGDIR="/tmp/matplotlib"
ENV npm_config_store_dir=/opt/pnpm-store
ENV AGENT_BROWSER_EXECUTABLE_PATH=/usr/bin/chromium
ENV AGENT_BROWSER_ARGS="--no-sandbox,--disable-dev-shm-usage"
ENV AGENT_BROWSER_NO_VERSION_CHECK=1

USER agent

# Pre-warm Vue 3 + Vite + Tailwind + Router(Hash) + Lucide starter & pnpm store (no post-install chown copy bloat)
WORKDIR /opt/vue-starter
COPY --chown=agent:agent template/package.json template/pnpm-lock.yaml ./
RUN pnpm install --frozen-lockfile
COPY --chown=agent:agent template/ ./
RUN pnpm run build && rm -rf dist

WORKDIR /workspace
