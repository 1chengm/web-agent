# web-agent 前端镜像：构建 Vue SPA 并托管 Nginx 主站与独立沙箱域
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
    && mkdir -p /etc/nginx/snippets /etc/nginx/templates-ssl /etc/nginx/certs /etc/nginx/sandbox-certs
COPY nginx-app-locations.inc /etc/nginx/snippets/app-locations.inc
COPY nginx.conf /etc/nginx/conf.d/default.conf
COPY nginx-ssl.conf.template /etc/nginx/templates-ssl/ssl.conf
COPY nginx-sandbox-ssl.conf.template /etc/nginx/templates-ssl/sandbox-ssl.conf
COPY docker-entrypoint-ssl.sh /docker-entrypoint.d/40-enable-ssl.sh
RUN sed -i 's/\r$//' /docker-entrypoint.d/40-enable-ssl.sh \
    && chmod +x /docker-entrypoint.d/40-enable-ssl.sh
COPY --from=build /build/dist /usr/share/nginx/html
ENV TZ=Asia/Shanghai
EXPOSE 80 443
