#!/bin/sh
set -eu

CERT_FILE="/etc/nginx/certs/fullchain.pem"
KEY_FILE="/etc/nginx/certs/privkey.pem"
SSL_TEMPLATE="/etc/nginx/templates-ssl/ssl.conf"
SSL_TARGET="/etc/nginx/conf.d/ssl.conf"

if [ -s "$CERT_FILE" ] && [ -s "$KEY_FILE" ]; then
    cp "$SSL_TEMPLATE" "$SSL_TARGET"
    echo "[epsilon-nginx] 检测到 SSL 证书，已为 www.epsilon.beauty 启用 443 HTTPS 与 80->443 跳转"
else
    rm -f "$SSL_TARGET"
    echo "[epsilon-nginx] 未检测到 $CERT_FILE / $KEY_FILE，当前仅以 HTTP 80 端口运行"
fi
