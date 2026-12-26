#!/bin/sh
set -eu

MAIN_DOMAIN="${MAIN_DOMAIN:-www.epsilon.beauty}"
SANDBOX_DOMAIN="${SANDBOX_DOMAIN:-sandbox.epsilon.beauty}"
MAIN_ORIGIN="https://${MAIN_DOMAIN}"

CERT_FILE="/etc/nginx/certs/fullchain.pem"
KEY_FILE="/etc/nginx/certs/privkey.pem"
SSL_TEMPLATE="/etc/nginx/templates-ssl/ssl.conf"
SSL_TARGET="/etc/nginx/conf.d/ssl.conf"

SANDBOX_CERT_FILE="/etc/nginx/sandbox-certs/fullchain.pem"
SANDBOX_KEY_FILE="/etc/nginx/sandbox-certs/privkey.pem"
SANDBOX_SSL_TEMPLATE="/etc/nginx/templates-ssl/sandbox-ssl.conf"
SANDBOX_SSL_TARGET="/etc/nginx/conf.d/sandbox-ssl.conf"
RUNTIME_CONFIG_FILE="/usr/share/nginx/html/runtime-config.js"

if [ -s "$CERT_FILE" ] && [ -s "$KEY_FILE" ]; then
    sed "s|__MAIN_DOMAIN__|${MAIN_DOMAIN}|g" "$SSL_TEMPLATE" > "$SSL_TARGET"
    echo "[epsilon-nginx] 已启用主站 HTTPS: ${MAIN_DOMAIN}"
else
    rm -f "$SSL_TARGET"
    echo "[epsilon-nginx] 未检测到主站证书，当前仅启用 HTTP 80"
fi

if [ -s "$SANDBOX_CERT_FILE" ] && [ -s "$SANDBOX_KEY_FILE" ] && [ -n "$SANDBOX_DOMAIN" ]; then
    sed \
        -e "s|__SANDBOX_DOMAIN__|${SANDBOX_DOMAIN}|g" \
        -e "s|__MAIN_ORIGIN__|${MAIN_ORIGIN}|g" \
        "$SANDBOX_SSL_TEMPLATE" > "$SANDBOX_SSL_TARGET"
    printf 'window.__EPSILON_RUNTIME__ = { sandboxOrigin: "https://%s" };\n' "$SANDBOX_DOMAIN" > "$RUNTIME_CONFIG_FILE"
    echo "[epsilon-nginx] 已启用独立沙箱域 HTTPS: https://${SANDBOX_DOMAIN}"
else
    rm -f "$SANDBOX_SSL_TARGET"
    printf 'window.__EPSILON_RUNTIME__ = { sandboxOrigin: "" };\n' > "$RUNTIME_CONFIG_FILE"
    echo "[epsilon-nginx] 未检测到沙箱证书，sandboxOrigin 为空"
fi
