FROM node:20-bookworm-slim

RUN apt-get update && apt-get install -y --no-install-recommends \
      python3 python3-venv python3-pip git ca-certificates \
      fonts-noto-cjk fontconfig \
 && rm -rf /var/lib/apt/lists/* \
 && python3 -m venv /opt/venv \
 && /opt/venv/bin/pip install --no-cache-dir --upgrade pip \
 && /opt/venv/bin/pip install --no-cache-dir \
      pandas numpy matplotlib pillow seaborn \
      openpyxl python-docx pypdf reportlab markdown \
 && fc-cache -fv \
 && npm install -g pnpm@9 \
 && npm cache clean --force \
 && useradd -m -s /bin/bash agent \
 && mkdir -p /workspace /opt/vue-starter /opt/pnpm-store \
 && chown -R agent:agent /workspace /opt/vue-starter /opt/pnpm-store

# Global env so USER agent inherits registry, shared offline store, and prebuilt Python venv
ENV PATH="/opt/venv/bin:${PATH}"
ENV MPLCONFIGDIR="/tmp/matplotlib"
ENV npm_config_registry=https://registry.npmmirror.com
ENV npm_config_store_dir=/opt/pnpm-store

USER agent

# Pre-warm Vue 3 + Vite + Tailwind + Router(Hash) + Lucide starter & pnpm store (no post-install chown copy bloat)
WORKDIR /opt/vue-starter
COPY --chown=agent:agent template/package.json template/pnpm-lock.yaml ./
RUN pnpm install --frozen-lockfile
COPY --chown=agent:agent template/ ./
RUN pnpm run build && rm -rf dist

WORKDIR /workspace
