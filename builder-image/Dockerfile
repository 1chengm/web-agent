FROM node:20-bookworm

RUN apt-get update && apt-get install -y --no-install-recommends \
      python3 git ca-certificates \
 && rm -rf /var/lib/apt/lists/*

# Global pnpm@9 install (do NOT use corepack or root `pnpm config set`)
RUN npm install -g pnpm@9

# Global env so USER agent inherits registry & shared offline store
ENV npm_config_registry=https://registry.npmmirror.com
ENV npm_config_store_dir=/opt/pnpm-store

# Pre-warm Vue 3 + Vite + Tailwind + Router(Hash) + Lucide starter & pnpm store
WORKDIR /opt/vue-starter
COPY template/package.json template/pnpm-lock.yaml ./
RUN pnpm install --frozen-lockfile
COPY template/ ./
RUN pnpm run build && rm -rf dist

# Create non-root agent user (do NOT force -u 1000; node user already owns 1000)
RUN useradd -m -s /bin/bash agent \
 && mkdir -p /workspace /opt/pnpm-store \
 && chown -R agent:agent /workspace /opt/vue-starter /opt/pnpm-store

USER agent
WORKDIR /workspace
