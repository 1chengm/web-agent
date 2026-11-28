# web-agent 前端镜像（多阶段）：Node 20 + pnpm 构建 → Nginx 静态托管 + 反代后端 + 站点预览/发布托管 + 可选 443 HTTPS
# 构建上下文 = ./frontend
FROM node:20-alpine AS build
WORKDIR /build
RUN npm config set registry https://registry.npmmirror.com \
    && npm install -g pnpm@9
ENV npm_config_registry=https://registry.npmmirror.com
COPY package.json pnpm-lock.yaml ./
RUN pnpm install --frozen-lockfile
COPY . .
RUN pnpm run build

FROM nginx:1.27-alpine
RUN rm -f /etc/nginx/conf.d/default.conf \
    && mkdir -p /etc/nginx/snippets /etc/nginx/templates-ssl /etc/nginx/certs
COPY nginx-app-locations.inc /etc/nginx/snippets/app-locations.inc
COPY nginx.conf /etc/nginx/conf.d/default.conf
COPY nginx-ssl.conf.template /etc/nginx/templates-ssl/ssl.conf
COPY docker-entrypoint-ssl.sh /docker-entrypoint.d/40-enable-ssl.sh
RUN sed -i 's/\r$//' /docker-entrypoint.d/40-enable-ssl.sh \
    && chmod +x /docker-entrypoint.d/40-enable-ssl.sh
COPY --from=build /build/dist /usr/share/nginx/html
ENV TZ=Asia/Shanghai
EXPOSE 80 443
