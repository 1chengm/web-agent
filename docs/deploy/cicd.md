# web-agent 构建与部署指南（CNB CI/CD）

> 仓库：https://cnb.cool/1chengm/web-agent  
> 服务器：`118.24.57.135`（前端 Nginx 监听 `80` 端口，HTTP 访问 `http://118.24.57.135/`）

---

## 1. 与 `im-service` 架构的关键差异

`web-agent` 相比 `im-service` 多了三项核心运行依赖，已在镜像与编排中全部打通：

| 差异点 | `im-service` | `web-agent` 适配方案 |
| :--- | :--- | :--- |
| **JDK / 前端包管理器** | JDK 17 + `npm ci` | **JDK 21** + **`pnpm@9` (`pnpm-lock.yaml`)** |
| **Docker 构建沙箱（DooD）** | 无 | 后端镜像从 `docker:27-cli` 拷贝静态 `docker` 客户端；`docker-compose.prod.yml` 挂载 `/var/run/docker.sock`；CI 同步构建推送第 3 个镜像 `builder`，`remote-deploy.sh` 自动拉取到宿主机 |
| **SSE 流式 + 站点托管** | `/api` `/upload` `/ws` | `frontend/nginx.conf` 针对 `/api/chat/turns/*/events` 关闭缓冲与 gzip（600s 超时）；`backend` 与 `frontend` 共享 `./data:/data`，Nginx 经内部子请求 `/_authz` 鉴权后直出 `/sites/` 与 `/sites-preview/` |

---

## 2. 文件清单

| 文件 | 作用 |
| :--- | :--- |
| `.cnb.yml` | CNB 流水线：任意分支 `push` 仅构建推送 3 个镜像；`v*` tag `tag_push` 构建推送 + SSH 部署 |
| `Dockerfile` | 后端多阶段镜像（Maven 3.9 JDK 21 → JRE 21 + 静态 `docker` CLI） |
| `.mvn/ci-settings.xml` | CI Maven 阿里云镜像（仅代理 `central`，保留 `maven-central-direct` 兜底最新构件） |
| `frontend/Dockerfile` | 前端多阶段镜像（Node 20 + `pnpm@9` → Nginx 1.27） |
| `frontend/nginx.conf` | 80 端口统一入口：SPA + SSE 无缓冲反代 + `/api` + `/_authz` 鉴权静态站点托管 |
| `builder-image/Dockerfile` | Vue 3 + Vite + Tailwind 离线预热构建沙箱镜像（CI 推送为 `builder` 镜像） |
| `docker-compose.prod.yml` | 服务器生产编排（`backend` + `frontend` + 共享 `./data` + Docker socket） |
| `deploy/remote-deploy.sh` | 服务器端部署脚本（拉取应用与沙箱镜像、启停、80+8080 双健康自检、失败自动回滚） |
| `deploy/.env.example` | 服务器 `/root/web-agent/.env` 模板 |
| `.cnb-secrets.example.yml` | 密钥仓库 `1chengm/my-secrets/web-agent.yml` 模板 |

---

## 3. 首次部署（服务器一次性准备）

### 3.1 检查服务器 80 端口占用与基础设施
```bash
ssh root@118.24.57.135

# 确认 80 端口未被其他 nginx / 服务占用（如已被占需先释放或改为转发）
ss -tlnp | grep ':80 '

# 确认 Docker 与 Docker Compose 可用
docker --version
docker compose version
```

### 3.2 创建部署目录与 `.env`
```bash
mkdir -p /root/web-agent/{data/sites,logs}
cd /root/web-agent

# 参考仓库 deploy/.env.example 创建 .env 并填写真实密码与 API Key
vi .env
```

> **提示**：由于 PostgreSQL / Redis / MinIO 与 `web-agent` 在同一台机器 `118.24.57.135` 上，若容器内访问公网 IP `118.24.57.135` 被安全组拦截，只需把 `.env` 中的 `118.24.57.135` 替换为 `host.docker.internal`（compose 已配置 `host-gateway`），但 `MINIO_SERVE_BASE_URL` 仍保留 `http://118.24.57.135`（给浏览器访问头像用）。

### 3.3 确认 CNB 密钥仓库
在 `1chengm/my-secrets` 仓库创建 `web-agent.yml`（参考 `.cnb-secrets.example.yml`），确认 `allow_slugs` 包含 `1chengm/web-agent`。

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

### 4.2 打 `v*` Tag 发版（构建 + 推送 + SSH 自动部署到 `118.24.57.135:80`）
```bash
git tag v0.1.0
git push origin v0.1.0
```

CI 会自动同步 `docker-compose.prod.yml` 与 `deploy/remote-deploy.sh` 到服务器，拉取三镜像，重启服务并校验 `http://127.0.0.1/` 与 `http://127.0.0.1:8080/api/auth/me`；若健康检查失败将自动回滚到 `APP_VERSION_PREV`。

---

## 5. 手动回滚与运维命令

```bash
ssh root@118.24.57.135
cd /root/web-agent

# 查看状态与日志
docker compose -f docker-compose.prod.yml ps
docker compose -f docker-compose.prod.yml logs -f backend
docker compose -f docker-compose.prod.yml logs -f frontend

# 手动回滚到上一版本
PREV=$(sed -n 's/^APP_VERSION_PREV=//p' .env)
sed -i "s|^APP_VERSION=.*|APP_VERSION=$PREV|" .env
docker compose -f docker-compose.prod.yml pull
docker pull "docker.cnb.cool/1chengm/web-agent/builder:$PREV"
docker compose -f docker-compose.prod.yml up -d
```
