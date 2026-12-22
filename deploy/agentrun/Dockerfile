# ==============================================================================
# 阿里云 AgentRun AIO 定制沙箱镜像配方（离线手动构建推 ACR，不纳入 .cnb.yml CI）
#
# 构建示例（将 BASE_IMAGE 替换为阿里云 AgentRun 官方 AIO 基础镜像）：
#   docker build --platform linux/amd64 \
#     --build-arg BASE_IMAGE=<官方 AIO 基础镜像地址> \
#     -f deploy/agentrun/Dockerfile \
#     -t <你的 ACR 命名空间>/agentrun-aio-epsilon:v1 .
#   docker push <你的 ACR 命名空间>/agentrun-aio-epsilon:v1
#
# 说明：
# - 仅预装高 ROI 通用组件（中文字体、全局 agent-browser CLI、通用绘图与办公文档 Python 库）；
# - 刻意不预装 websocket-client / pypdfium2 等低 ROI 偏门包；
# - 保持基础镜像默认 USER / ENTRYPOINT / CMD 不变，确保内置 Chrome 145 (CDP 9222) 与 MCP 服务正常启动。
# ==============================================================================
ARG BASE_IMAGE=registry.cn-hangzhou.aliyuncs.com/agentrun/sandbox-aio:latest
FROM ${BASE_IMAGE}

ENV npm_config_registry=https://registry.npmmirror.com

RUN apt-get update && apt-get install -y --no-install-recommends \
      fonts-noto-cjk fontconfig \
 && rm -rf /var/lib/apt/lists/* \
 && fc-cache -fv \
 # 清理 AIO 基础镜像中 pip global.user=true 导致的 --user / --target 冲突
 && for cfg in /etc/pip.conf /root/.config/pip/pip.conf /home/user/.config/pip/pip.conf; do \
      if [ -f "$cfg" ]; then sed -i '/^\s*user\s*=/Id' "$cfg"; fi; \
    done \
 # 在基础镜像已有 numpy/pandas/openpyxl/python-docx/Pillow/requests 上补齐高 ROI 通用库
 && PIP_USER=0 python3 -m pip install --no-cache-dir \
      -i https://mirrors.aliyun.com/pypi/simple/ \
      matplotlib seaborn pypdf reportlab markdown python-pptx \
 # 全局安装 agent-browser 至 /usr/local/bin，使 root 与 user 均直接可用（复用常驻 Chrome CDP 9222）
 && npm_config_prefix=/usr/local npm install -g agent-browser \
 && npm cache clean --force \
 && agent-browser --version
