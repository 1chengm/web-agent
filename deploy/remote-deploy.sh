#!/usr/bin/env bash
# 服务器端部署脚本（由 CI 通过 scp 上传到 /tmp 后执行）
# 用法: bash remote-deploy.sh <tag> <image-namespace> [app-dir] [builder-tag]
set -euo pipefail

TAG="${1:?missing tag}"
NAMESPACE="${2:?missing namespace}"
APP_DIR="${3:-/root/web-agent}"
BUILDER_TAG="${4:-latest}"

mkdir -p "$APP_DIR/data/sites" "$APP_DIR/logs" "$APP_DIR/certs" "$APP_DIR/sandbox-certs"
cd "$APP_DIR"
test -f docker-compose.prod.yml || { echo "缺少 docker-compose.prod.yml"; exit 1; }
test -f .env || { echo "缺少 .env（请先参考 deploy/.env.example 在 $APP_DIR 创建 .env）"; exit 1; }

set_kv() {
  local key="$1" val="$2"
  if grep -q "^${key}=" .env; then
    sed -i "s|^${key}=.*|${key}=${val}|" .env
  else
    printf '%s=%s\n' "$key" "$val" >> .env
  fi
}

PREV="$(sed -n 's/^APP_VERSION=//p' .env | head -n1)"
echo "当前版本: ${PREV:-无} -> 目标版本: $TAG（沙箱镜像: $BUILDER_TAG）"

# 记录上一版用于回滚，更新业务版本号、固定沙箱哈希版本与镜像命名空间
set_kv APP_VERSION_PREV "$PREV"
set_kv APP_VERSION "$TAG"
set_kv BUILDER_VERSION "$BUILDER_TAG"
set_kv IMAGE_NAMESPACE "$NAMESPACE"

# 1) 拉取前后端应用镜像；沙箱镜像按内容哈希仅在本地不存在时拉取
docker compose -f docker-compose.prod.yml pull
BUILDER_IMAGE="docker.cnb.cool/${NAMESPACE}/builder:${BUILDER_TAG}"
if docker image inspect "$BUILDER_IMAGE" >/dev/null 2>&1; then
  echo "构建沙箱镜像本地已就绪，跳过拉取: $BUILDER_IMAGE"
else
  echo "拉取构建沙箱镜像: $BUILDER_IMAGE"
  docker pull "$BUILDER_IMAGE"
fi

# 2) 重建并启动服务
docker compose -f docker-compose.prod.yml up -d --remove-orphans

# 3) 双重健康自检：前端 80 返回 200 + 后端 8080 已就绪（/api/auth/me 返回 200 或 401）
if command -v curl >/dev/null 2>&1; then
  frontend_ok=0
  backend_ok=0
  for _ in $(seq 1 30); do
    if [ "$frontend_ok" != "1" ] && curl -fsS -o /dev/null http://127.0.0.1/; then
      frontend_ok=1
    fi
    if [ "$backend_ok" != "1" ]; then
      code="$(curl -s -o /dev/null -w '%{http_code}' http://127.0.0.1:8080/api/auth/me || true)"
      if [ "$code" = "200" ] || [ "$code" = "401" ]; then
        backend_ok=1
      fi
    fi
    if [ "$frontend_ok" = "1" ] && [ "$backend_ok" = "1" ]; then
      break
    fi
    sleep 2
  done

  if [ "$frontend_ok" != "1" ] || [ "$backend_ok" != "1" ]; then
    echo "服务自检失败 (frontend_ok=$frontend_ok, backend_ok=$backend_ok)"
    docker compose -f docker-compose.prod.yml logs --tail=80 backend || true
    if [ -n "$PREV" ] && [ "$PREV" != "$TAG" ]; then
      echo "回滚到上一版本: $PREV"
      set_kv APP_VERSION "$PREV"
      docker compose -f docker-compose.prod.yml pull
      docker compose -f docker-compose.prod.yml up -d
    fi
    exit 1
  fi
else
  echo "服务器无 curl，跳过 HTTP 自检，改为打印容器状态"
  sleep 5
  docker compose -f docker-compose.prod.yml ps
fi

# 4) 自动清理更老的历史版本镜像：
#    - backend / frontend 仅保留当前版 $TAG、回滚版 $PREV 与 latest
#    - builder 仅保留当前固定内容哈希版 $BUILDER_TAG 与 latest
REPO_PREFIX="docker.cnb.cool/${NAMESPACE}"
for svc in backend frontend; do
  docker images --format "{{.Repository}}:{{.Tag}}" "${REPO_PREFIX}/${svc}" 2>/dev/null \
    | while IFS= read -r img; do
        tag="${img##*:}"
        if [ "$tag" = "<none>" ] || [ "$tag" = "$TAG" ] || [ "$tag" = "latest" ] || { [ -n "$PREV" ] && [ "$tag" = "$PREV" ]; }; then
          continue
        fi
        docker rmi "$img" >/dev/null 2>&1 || true
      done
done

docker images --format "{{.Repository}}:{{.Tag}}" "${REPO_PREFIX}/builder" 2>/dev/null \
  | while IFS= read -r img; do
      tag="${img##*:}"
      if [ "$tag" = "<none>" ] || [ "$tag" = "$BUILDER_TAG" ] || [ "$tag" = "latest" ]; then
        continue
      fi
      docker rmi "$img" >/dev/null 2>&1 || true
    done

# 清理已退出的临时沙箱容器与悬空旧层
docker container prune -f >/dev/null 2>&1 || true
docker image prune -f >/dev/null 2>&1 || true

echo "部署成功: $TAG (builder=$BUILDER_TAG | https://www.epsilon.beauty/ | http://118.24.57.135/)"
