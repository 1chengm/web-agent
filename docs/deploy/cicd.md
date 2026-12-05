# Epsilon（web-agent）构建与部署指南（CNB CI/CD）

> **仓库**：`https://cnb.cool/1chengm/web-agent`  
> **线上域名**：`https://www.epsilon.beauty/`（自动 HTTPS 跳转，兜底 IP：`http://118.24.57.135/`）  
> **服务器**：`118.24.57.135`（前端 Nginx 监听 `80` / `443` 端口，后端 Spring Boot 仅监听本机 `127.0.0.1:8080`）

---

## 1. 运行拓扑与核心能力依赖

| 组件 / 能力 | 生产落地方案 |
| :--- | :--- |
| **JDK / 前端构建** | **JDK 21**（Maven 多阶段镜像）+ **Node 20 & `pnpm@9`**（产物由 Nginx 1.27 托管） |
| **HTTPS / 证书自动启用** | 1Panel 将 `fullchain.pem` 与 `privkey.pem` 推送至宿主机 `./certs`（默认 `/root/web-agent/certs`）；容器启动时 `frontend/docker-entrypoint-ssl.sh` 自动检测证书并渲染 `nginx-ssl.conf.template` 开启 443 HTTPS 与 80→443 重定向，无证书时平滑降级 80 端口运行 |
| **Docker 构建沙箱（DooD）** | 后端镜像内置静态 `docker` CLI；`docker-compose.prod.yml` 挂载 `/var/run/docker.sock`；CI 同步构建推送第 3 个镜像 `builder`，`remote-deploy.sh` 自动拉取对应 tag 供 `web_app` 模式沙箱使用 |
| **SSE 流式 + 静态站点鉴权** | `frontend/nginx-app-locations.inc` 统一被 80 / 443 复用：对 `/api/chat/turns/*/events` 关闭缓冲与 gzip（600s 超时）；`backend` 与 `frontend` 共享 `./data:/data`，Nginx 经内部子请求 `/_authz` 鉴权后直出 `/sites/` 与 `/sites-preview/` |
| **邮件推送 & 第三方 OAuth** | 生产通过 `.env` 配置阿里云邮件推送 SMTP（`smtpdm.aliyun.com:465` SSL）、GitHub OAuth 2.0 与 QQ 互联 OAuth 2.0，且 Nginx 透传 `X-Real-IP` / `X-Forwarded-For` / `X-Forwarded-Proto` 配合 Spring `forward-headers-strategy: native` 识别真实客户端 IP |

---

## 2. 部署相关文件清单

| 文件 | 作用 |
| :--- | :--- |
| `.cnb.yml` | CNB 流水线：任意分支 `push` 仅构建推送 3 个镜像；`v*` tag `tag_push` 构建推送 + SSH 自动部署 |
| `Dockerfile` | 后端多阶段镜像（Maven 3.9 JDK 21 → JRE 21 + 静态 `docker` CLI） |
| `.mvn/ci-settings.xml` | CI Maven 镜像配置（`central` 走阿里云镜像，保留 `maven-central-direct` 直连拉取 AgentScope 2.x 构件） |
| `frontend/Dockerfile` | 前端多阶段镜像（Node 20 + `pnpm@9` → Nginx 1.27 + SSL 入口脚本） |
| `frontend/nginx.conf` | 80 端口默认配置（IP 兜底与本机 `127.0.0.1` 健康自检） |
| `frontend/nginx-app-locations.inc` | 80 / 443 共享路由片段（`/_authz`、`/sites/`、`/sites-preview/`、SSE 无缓冲、`/api/`、SPA） |
| `frontend/nginx-ssl.conf.template` | 443 HTTPS 与 80→443 自动跳转模板 |
| `frontend/docker-entrypoint-ssl.sh` | Nginx 容器入口脚本：自动检测 `/etc/nginx/certs/` 决定是否启用 HTTPS |
| `builder-image/Dockerfile` | Vue 3 + Vite + Tailwind + 离线 `pnpm` Store 构建沙箱镜像（CI 推送为 `builder`） |
| `docker-compose.prod.yml` | 生产编排（`backend` + `frontend` + `./data` + `./certs` + `/var/run/docker.sock`） |
| `deploy/remote-deploy.sh` | 服务器端部署脚本（拉取三镜像、重建容器、80 + 8080 双健康自检、失败自动回滚） |
| `deploy/.env.example` | 服务器 `/root/web-agent/.env` 完整模板（含大模型槽位、PPT 配图、邮件推送、GitHub/QQ OAuth） |
| `.cnb-secrets.example.yml` | 密钥仓库 `1chengm/my-secrets/web-agent.yml` 模板 |

---

## 3. 首次部署（服务器一次性准备）

### 3.1 检查端口、证书与 Docker 环境
```bash
ssh root@118.24.57.135

# 确认 80 / 443 端口未被其他服务占用
ss -tlnp | grep -E ':(80|443) '

# 确认 Docker 与 Docker Compose 可用
docker --version
docker compose version
```

### 3.2 初始化目录、证书与 `.env`
```bash
mkdir -p /root/web-agent/{data/sites,logs,certs}
cd /root/web-agent

# 1) 如启用 HTTPS，通过 1Panel 将域名证书推送至 /root/web-agent/certs/fullchain.pem 与 privkey.pem
# 2) 参考仓库 deploy/.env.example 创建 .env 并填写真实配置
vi .env
```

> **关键 `.env` 注意事项**：
> - PostgreSQL / Redis / MinIO 与应用同机时，若容器访问公网 IP `118.24.57.135` 被安全组拦截，可将内网连接地址改为 `host.docker.internal`（compose 已配置 `host-gateway`），但 `MINIO_SERVE_BASE_URL` 保持 `https://www.epsilon.beauty`。
> - 阿里云邮件推送要求 `WEBAGENT_MAIL_FROM_ADDRESS` 与 `WEBAGENT_MAIL_SMTP_USERNAME` 完全一致（例如 `no-reply@mail.epsilon.beauty`）。
> - GitHub / QQ OAuth 回调地址分别填写 `https://www.epsilon.beauty/oauth/github/callback` 与 `https://www.epsilon.beauty/oauth/qq/callback`；QQ 互联未申请 UnionID 权限前务必保持 `WEBAGENT_OAUTH_QQ_UNION_ID_ENABLED=false`。
> - 首次建库或大版本数据结构升级时，请人工核对并执行 [docs/schema.sql](../schema.sql)（严禁由代码自动执行清库脚本）。

### 3.3 确认 CNB 密钥仓库
在 `1chengm/my-secrets` 仓库维护 `web-agent.yml`（参考 `.cnb-secrets.example.yml`），确认 `allow_slugs` 包含 `1chengm/web-agent`。

---

## 4. 触发构建与发版

### 4.1 分支 Push（仅构建推送镜像，不部署）
```bash
git push origin master
```
产物镜像：
- `docker.cnb.cool/1chengm/web-agent/backend:master`（同步更新 `latest`）
- `docker.cnb.cool/1chengm/web-agent/frontend:master`（同步更新 `latest`）
- `docker.cnb.cool/1chengm/web-agent/builder:master`（同步更新 `latest`）

### 4.2 打 `v*` Tag 发版（构建 + 推送 + SSH 自动部署）
```bash
git tag -a v0.4.2 -m "Release v0.4.2"
git push origin master v0.4.2
```
CI 会自动同步 `docker-compose.prod.yml` 与 `deploy/remote-deploy.sh` 到服务器，拉取 `backend` / `frontend` / `builder` 三镜像，重建服务并校验前端 `http://127.0.0.1/` 与后端 `127.0.0.1:8080` 就绪状态；若健康检查失败将自动回滚到 `APP_VERSION_PREV`。

---

## 5. 常用运维与手动回滚命令

```bash
ssh root@118.24.57.135
cd /root/web-agent

# 查看容器状态与实时日志
docker compose -f docker-compose.prod.yml ps
docker compose -f docker-compose.prod.yml logs -f backend
docker compose -f docker-compose.prod.yml logs -f frontend

# 修改 .env 后单独重建后端使其生效
docker compose -f docker-compose.prod.yml up -d --force-recreate backend

# 手动回滚到上一版本
PREV=$(sed -n 's/^APP_VERSION_PREV=//p' .env)
sed -i "s|^APP_VERSION=.*|APP_VERSION=$PREV|" .env
docker compose -f docker-compose.prod.yml pull
docker pull "docker.cnb.cool/1chengm/web-agent/builder:$PREV"
docker compose -f docker-compose.prod.yml up -d
```
