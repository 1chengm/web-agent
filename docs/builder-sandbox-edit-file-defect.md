# 构建沙箱 Windows 缺陷与根治方案（方案 1 + 方案 2）

## 1. 真实根因（已通过官方文档 + GitHub Issue #3850 + 2.0.5 字节码实证）

1. **Windows `ProcessBuilder` 调 `docker.exe` 双引号被吞（AgentScope Issue #3850）**
   - 官方 `DockerSandbox.doExec()` 通过 `ProcessBuilder("docker", "exec", "-w", workspaceRoot, containerId, "sh", "-c", command)` 执行容器命令。
   - Windows JDK `ProcessImpl` 序列化 `argv` 给 `CreateProcess` 时不会转义参数内的 `"`，导致 `docker.exe` 吞掉命令中全部双引号：
     - 官方 `BaseSandboxFilesystem.edit()`（`python3 -c "..."`）→ 报 `SyntaxError: invalid syntax`；
     - 模型在 `execute` 中执行含双引号的 `sed` / `python` → 报 `unterminated string literal`。
2. **`docker cp` 在 Windows Docker Desktop 下产出 `root:root` 属主**
   - 官方 `DockerSandbox.uploadFile()` 走 `docker cp`，写入容器的新文件属主为 `root:root`，导致容器内非 root 用户 `agent`（uid 1001）二次编辑时报 `PermissionError`。
3. **官方 `write_file` 禁止覆写已存在文件**
   - 内置 `FilesystemTool.write_file` 强制拒绝覆写已有文件，在「固定 Vue 3 骨架模板 + 改写 `HomeView.vue`/`style.css`/`index.html`」场景下导致模型被迫多轮探查与局部拼装，拖慢构建耗时至 7~8 分钟。

## 2. 最终根治方案

### 方案 1：自定义 `StdinDockerSandboxClient` + `StdinDockerSandbox`（官方 `SandboxClient` SPI）
- 通过 `DockerFilesystemSpec.client(new StdinDockerSandboxClient())` 注入 [SandboxSpecFactory.java](../src/main/java/com/mcc/webagent/agent/sandbox/SandboxSpecFactory.java)。
- `doExec()` 改用 `docker exec -i -w <workspaceRoot> <containerId> sh -s`，将脚本以 UTF-8 字节流经 **stdin** 喂给容器，彻底绕过 Windows 命令行解析，全平台零转义差异。
- `uploadFile()` 改用 `docker exec mkdir -p` + `docker exec -i dd of=<path> status=none`，无宿主机临时文件、无 shell 引号解析，以容器 `agent` 用户身份原样写入，彻底消除 `root:root` 权限报错。

### 方案 2：构建器专用文件工具集 `BuilderFilesystemTools`（官方 `disableFilesystemTools()` + `toolkit()`）
- 在 [WebBuilderServiceImpl.java](../src/main/java/com/mcc/webagent/agent/builder/impl/WebBuilderServiceImpl.java) 中对 `web-builder` 禁用默认 `FilesystemTool`，注册 [BuilderFilesystemTools.java](../src/main/java/com/mcc/webagent/agent/builder/BuilderFilesystemTools.java)：
  - `write_file`：支持直接创建或覆写 `/workspace` 文件；
  - `write_files`：单次工具调用批量创建/覆写最多 20 个文件，显著减少大模型往返次数；
  - `edit_file` / `read_file` / `list_files` / `grep_files`：直接委托修复后的 `AbstractSandboxFilesystem`；
  - 工具层内置只读骨架基线保护（硬拦截 `vite.config.ts`、`tsconfig.json`、`tailwind.config.js`、`postcss.config.js`、`src/main.ts`、`pnpm-lock.yaml`、`.env*`、路径穿越等）。
- 同步优化 [VueScaffoldGuide.java](../src/main/java/com/mcc/webagent/agent/builder/VueScaffoldGuide.java)，引导模型首次新建应用直接一次 `write_files` 落盘后执行 `pnpm run build`。
