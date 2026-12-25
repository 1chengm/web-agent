# ==============================================================================
# 阿里云 AgentRun AIO 定制沙箱镜像配方（离线手动构建推 ACR，不纳入 .cnb.yml CI）
#
# 构建示例（使用 deploy/agentrun 作最小上下文，避免打包整个仓库）：
#   docker build --platform linux/amd64 \
#     -f deploy/agentrun/Dockerfile \
#     -t crpi-t8kcyld2ucfzqar4.cn-hangzhou.personal.cr.aliyuncs.com/epsilon-agent/epsilon:v1 \
#     deploy/agentrun
#   docker push crpi-t8kcyld2ucfzqar4.cn-hangzhou.personal.cr.aliyuncs.com/epsilon-agent/epsilon:v1
#
# 说明：
# - 仅预装高 ROI 通用组件（中文字体、全局 agent-browser CLI、通用绘图与办公文档 Python 库）；
# - 刻意不预装 websocket-client / pypdfium2 等低 ROI 偏门包；
# - 保持基础镜像默认 USER / ENTRYPOINT / CMD 不变，确保内置 Chrome 145 (CDP 9222) 与 MCP 服务正常启动。
# ==============================================================================
ARG BASE_IMAGE=serverless-registry.cn-hangzhou.cr.aliyuncs.com/functionai/sandbox-all-in-one:v0.10.1
FROM ${BASE_IMAGE}

ENV npm_config_registry=https://registry.npmmirror.com
ENV PIP_INDEX_URL=https://mirrors.aliyun.com/pypi/simple/
ENV PIP_TRUSTED_HOST=mirrors.aliyun.com
ENV MPLCONFIGDIR=/tmp/matplotlib
ENV AGENT_BROWSER_NO_VERSION_CHECK=1

RUN apt-get update && apt-get install -y --no-install-recommends \
      fonts-noto-cjk fontconfig \
 && rm -rf /var/lib/apt/lists/* \
 && fc-cache -fv \
 # 清理 AIO 基础镜像中 pip global.user=true 导致的 --user / --target 冲突
 && for cfg in /etc/pip.conf /root/.config/pip/pip.conf /home/user/.config/pip/pip.conf; do \
      if [ -f "$cfg" ]; then sed -i '/^\s*user\s*=/Id' "$cfg"; fi; \
    done \
 # 在基础镜像已有 numpy/pandas/openpyxl/python-docx/Pillow/requests 上补齐高 ROI 通用库（锁定 pymupdf<2 避开 2.x 拉入 onnxruntime 膨胀）
 && PIP_USER=0 PIP_BREAK_SYSTEM_PACKAGES=1 python3 -m pip install --no-cache-dir \
      -i https://mirrors.aliyun.com/pypi/simple/ \
      matplotlib seaborn pypdf "pymupdf<2" reportlab markdown python-pptx beautifulsoup4 lxml \
 # 暴露内置 Chrome 至 PATH，便于脚本与工具直接探测
 && ([ -x /usr/local/chrome/chrome ] && ln -sf /usr/local/chrome/chrome /usr/local/bin/chromium || true) \
 # 全局安装 agent-browser 与 esbuild（供 PTC run_code 毫秒级剥离 TypeScript）至 /usr/local/bin
 && npm_config_prefix=/usr/local npm install -g agent-browser esbuild \
 && npm cache clean --force \
 && mkdir -p /usr/local/lib/epsilon-ptc \
 && agent-browser --version

COPY html2pdf.mjs /usr/local/lib/epsilon-ptc/html2pdf.mjs
COPY ptc-runner.mjs /usr/local/lib/epsilon-ptc/runner.mjs
RUN chmod 0755 /usr/local/lib/epsilon-ptc/html2pdf.mjs /usr/local/lib/epsilon-ptc/runner.mjs \
 && ln -sf /usr/local/lib/epsilon-ptc/html2pdf.mjs /usr/local/bin/html2pdf
