#!/usr/bin/env bash
# =============================================================================
# web-agent 安全沙箱出网网桥初始化脚本（宿主机一次性执行，支持幂等重跑）
#
# 目标：
#   创建专用 Docker 网桥 webagent-sandbox-net（默认子网 172.30.0.0/24），
#   通过 iptables DOCKER-USER 链强制执行「仅允许访问公网，物理阻断私网与宿主机」策略：
#     ✅ 允许：公网 DNS (UDP/TCP 53)、HTTP/HTTPS (TCP 80/443)、已建立连接回包
#     ❌ 阻断：RFC1918 私网（10/8、172.16/12、192.168/16）、链路本地/云元数据（169.254/16）、
#              CGNAT（100.64/10）、回环（127/8）以及宿主机自身公网 IP
#
# 用法（在部署服务器 root 权限下执行）：
#   sudo bash deploy/setup-sandbox-network.sh [HOST_PUBLIC_IP]
#   例如：sudo bash deploy/setup-sandbox-network.sh 118.24.57.135
#
# 执行完毕后，在 /root/web-agent/.env 中配置：
#   WEBAGENT_SANDBOX_NETWORK=webagent-sandbox-net
# 并重启 backend 容器即可生效（agent-browser / curl / pip / npm 可安全访问公网）。
# =============================================================================
set -euo pipefail

NETWORK_NAME="${SANDBOX_NETWORK_NAME:-webagent-sandbox-net}"
SUBNET="${SANDBOX_SUBNET:-172.30.0.0/24}"
BRIDGE_IF="${SANDBOX_BRIDGE_IF:-br-wa-sandbox}"
HOST_PUBLIC_IP="${1:-${DEPLOY_HOST:-}}"
CHAIN_NAME="WEBAGENT_SANDBOX_EGRESS"

if [ "$(id -u)" -ne 0 ]; then
  echo "请使用 root 权限运行本脚本（sudo bash $0）" >&2
  exit 1
fi

# 1. 幂等创建专用 Docker 网桥
if ! docker network inspect "$NETWORK_NAME" >/dev/null 2>&1; then
  echo "[1/3] 创建 Docker 沙箱网络: $NETWORK_NAME ($SUBNET, if=$BRIDGE_IF)"
  docker network create \
    --driver bridge \
    --subnet "$SUBNET" \
    --opt "com.docker.network.bridge.name=$BRIDGE_IF" \
    --opt "com.docker.network.bridge.enable_icc=false" \
    "$NETWORK_NAME"
else
  echo "[1/3] Docker 沙箱网络已存在: $NETWORK_NAME"
fi

# 2. 幂等重建自定义出网过滤链（挂在 DOCKER-USER，优先级高于 Docker 默认放行规则）
echo "[2/3] 配置 iptables $CHAIN_NAME 安全出网规则..."
iptables -N "$CHAIN_NAME" 2>/dev/null || iptables -F "$CHAIN_NAME"

# 放行已建立/关联回包
iptables -A "$CHAIN_NAME" -m conntrack --ctstate ESTABLISHED,RELATED -j ACCEPT

# 放行 DNS 解析（允许宿主机或外部 DNS 53 端口，便于容器内域名解析）
iptables -A "$CHAIN_NAME" -p udp --dport 53 -j ACCEPT
iptables -A "$CHAIN_NAME" -p tcp --dport 53 -j ACCEPT

# 硬阻断所有私网、链路本地（云元数据 169.254.169.254）、CGNAT、回环与多播地址
for cidr in \
  10.0.0.0/8 \
  172.16.0.0/12 \
  192.168.0.0/16 \
  169.254.0.0/16 \
  100.64.0.0/10 \
  127.0.0.0/8 \
  224.0.0.0/4; do
  iptables -A "$CHAIN_NAME" -d "$cidr" -j DROP
done

# 阻断访问宿主机自身公网 IP（防止沙箱通过公网 IP 回环打宿主机 PG/Redis/MinIO/SSH）
if [ -n "$HOST_PUBLIC_IP" ]; then
  echo "      额外阻断宿主机公网 IP: $HOST_PUBLIC_IP"
  iptables -A "$CHAIN_NAME" -d "$HOST_PUBLIC_IP/32" -j DROP
fi

# 仅放行公网 HTTP / HTTPS 出站，其余端口默认 DROP
iptables -A "$CHAIN_NAME" -p tcp --dport 80 -j ACCEPT
iptables -A "$CHAIN_NAME" -p tcp --dport 443 -j ACCEPT
iptables -A "$CHAIN_NAME" -j DROP

# 3. 将过滤链挂载到 DOCKER-USER 顶部（防重复挂载）
if ! iptables -C DOCKER-USER -s "$SUBNET" -j "$CHAIN_NAME" 2>/dev/null; then
  iptables -I DOCKER-USER 1 -s "$SUBNET" -j "$CHAIN_NAME"
fi

# 同样阻断容器直接访问宿主机 INPUT（如访问网关 172.30.0.1 上的宿主机端口，DNS 53 除外）
if ! iptables -C INPUT -i "$BRIDGE_IF" -p udp --dport 53 -j ACCEPT 2>/dev/null; then
  iptables -I INPUT 1 -i "$BRIDGE_IF" -p udp --dport 53 -j ACCEPT
fi
if ! iptables -C INPUT -i "$BRIDGE_IF" -m conntrack --ctstate ESTABLISHED,RELATED -j ACCEPT 2>/dev/null; then
  iptables -I INPUT 1 -i "$BRIDGE_IF" -m conntrack --ctstate ESTABLISHED,RELATED -j ACCEPT
fi
if ! iptables -C INPUT -i "$BRIDGE_IF" -j DROP 2>/dev/null; then
  iptables -A INPUT -i "$BRIDGE_IF" -j DROP
fi

echo "[3/3] 完成！请在 /root/web-agent/.env 中设置："
echo "      WEBAGENT_SANDBOX_NETWORK=$NETWORK_NAME"
echo "      然后重启后端容器（docker compose -f docker-compose.prod.yml up -d backend）。"
echo "      注：服务器重启后如需持久化 iptables 规则，可执行 netfilter-persistent save 或将本脚本加入开机自启。"
