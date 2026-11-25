# web-agent 前端镜像（多阶段）：Node 20 + pnpm 构建 → Nginx 静态托管 + 反代后端 + 站点预览/发布托管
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
RUN rm -f /etc/nginx/conf.d/default.conf
COPY nginx.conf /etc/nginx/conf.d/default.conf
COPY --from=build /build/dist /usr/share/nginx/html
ENV TZ=Asia/Shanghai
EXPOSE 80
