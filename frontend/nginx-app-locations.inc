# 共享路由片段（由 80 与 443 server 块共同 include，单一事实来源）：
#   1) 内部鉴权子请求（/_authz）
#   2) 正式发布站点（/sites/）与不可变预览站点（/sites-preview/）
#   3) SSE 长连接无缓冲反代（/api/chat/turns/{id}/events）
#   4) 常规后端 API 与文件读取（/api/）
#   5) 主站前端 SPA（/）

# -----------------------------------------------------------------
# 1. 内部鉴权子请求（外网不可直访）
# -----------------------------------------------------------------
location = /_authz {
    internal;
    proxy_pass http://backend:8080/internal/site-authz;
    proxy_pass_request_body off;
    proxy_set_header Content-Length "";
    proxy_set_header X-Original-URI $request_uri;
    proxy_set_header Host $host;
    proxy_set_header X-Forwarded-Proto $scheme;
    proxy_connect_timeout 2s;
    proxy_read_timeout 3s;
}

# -----------------------------------------------------------------
# 2. 正式发布站点：/sites/{userId}/{siteId}/ -> /data/sites/{userId}/{siteId}/current/
# -----------------------------------------------------------------
location ~ ^/sites/([0-9]+)/([0-9]+)$ {
    return 302 /sites/$1/$2/;
}

location ~ ^/sites/([0-9]+)/([0-9]+)(/|/.*\.html)$ {
    auth_request /_authz;
    root /data;
    add_header Cache-Control "no-cache, no-store, must-revalidate" always;
    add_header Content-Security-Policy "default-src 'self' data: blob: https:; script-src 'self' 'unsafe-inline'; style-src 'self' 'unsafe-inline'; img-src 'self' data: blob: https:; font-src 'self' data: https:; connect-src 'none'; form-action 'none'; object-src 'none'; base-uri 'self'; frame-ancestors 'self';" always;
    try_files /sites/$1/$2/current$3 /sites/$1/$2/current/index.html =404;
}

location ~ ^/sites/([0-9]+)/([0-9]+)(/.*)$ {
    auth_request /_authz;
    root /data;
    add_header Cache-Control "public, max-age=31536000, immutable" always;
    add_header Content-Security-Policy "default-src 'self' data: blob: https:; script-src 'self' 'unsafe-inline'; style-src 'self' 'unsafe-inline'; img-src 'self' data: blob: https:; font-src 'self' data: https:; connect-src 'none'; form-action 'none'; object-src 'none'; base-uri 'self'; frame-ancestors 'self';" always;
    try_files /sites/$1/$2/current$3 =404;
}

# -----------------------------------------------------------------
# 3. 不可变版本预览：/sites-preview/{userId}/{siteId}/v{n}/ -> /data/sites/{userId}/{siteId}/v{n}/
# -----------------------------------------------------------------
location ~ ^/sites-preview/([0-9]+)/([0-9]+)/v([0-9]+)$ {
    return 302 /sites-preview/$1/$2/v$3/;
}

location ~ ^/sites-preview/([0-9]+)/([0-9]+)/v([0-9]+)(/|/.*\.html)$ {
    auth_request /_authz;
    root /data;
    add_header Cache-Control "no-cache, no-store, must-revalidate" always;
    add_header Content-Security-Policy "default-src 'self' data: blob: https:; script-src 'self' 'unsafe-inline'; style-src 'self' 'unsafe-inline'; img-src 'self' data: blob: https:; font-src 'self' data: https:; connect-src 'none'; form-action 'none'; object-src 'none'; base-uri 'self'; frame-ancestors 'self';" always;
    try_files /sites/$1/$2/v$3$4 /sites/$1/$2/v$3/index.html =404;
}

location ~ ^/sites-preview/([0-9]+)/([0-9]+)/v([0-9]+)(/.*)$ {
    auth_request /_authz;
    root /data;
    add_header Cache-Control "public, max-age=31536000, immutable" always;
    add_header Content-Security-Policy "default-src 'self' data: blob: https:; script-src 'self' 'unsafe-inline'; style-src 'self' 'unsafe-inline'; img-src 'self' data: blob: https:; font-src 'self' data: https:; connect-src 'none'; form-action 'none'; object-src 'none'; base-uri 'self'; frame-ancestors 'self';" always;
    try_files /sites/$1/$2/v$3$4 =404;
}

# -----------------------------------------------------------------
# 4. SSE 长连接事件流（禁止缓冲，长超时防止构建过程断流）
# -----------------------------------------------------------------
location ~ ^/api/chat/turns/[0-9]+/events$ {
    proxy_pass http://backend:8080;
    proxy_http_version 1.1;
    proxy_set_header Connection "";
    proxy_set_header Host $host;
    proxy_set_header X-Real-IP $remote_addr;
    proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;
    proxy_set_header X-Forwarded-Proto $scheme;

    proxy_buffering off;
    proxy_cache off;
    gzip off;
    chunked_transfer_encoding on;
    proxy_read_timeout 600s;
    proxy_send_timeout 600s;
    add_header X-Accel-Buffering no;
}

# -----------------------------------------------------------------
# 5. 常规后端 API（含 /api/files/upload 与 /api/files/view/* 文件读取）
# -----------------------------------------------------------------
location /api/ {
    proxy_pass http://backend:8080;
    proxy_http_version 1.1;
    proxy_set_header Host $host;
    proxy_set_header X-Real-IP $remote_addr;
    proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;
    proxy_set_header X-Forwarded-Proto $scheme;
    proxy_read_timeout 300s;
}

# 禁止外网直接探测 /internal/
location /internal/ {
    return 404;
}

# -----------------------------------------------------------------
# 6. 主站前端 SPA
# -----------------------------------------------------------------
location / {
    root /usr/share/nginx/html;
    index index.html;
    try_files $uri $uri/ /index.html;
}
