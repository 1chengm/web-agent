FROM node:20-bookworm-slim

RUN apt-get update && apt-get install -y --no-install-recommends \
      python3 git ca-certificates \
 && rm -rf /var/lib/apt/lists/* \
 && npm install -g pnpm@9 \
 && npm cache clean --force \
 && useradd -m -s /bin/bash agent \
 && mkdir -p /workspace /opt/vue-starter /opt/pnpm-store \
 && chown -R agent:agent /workspace /opt/vue-starter /opt/pnpm-store

# Global env so USER agent inherits registry & shared offline store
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
