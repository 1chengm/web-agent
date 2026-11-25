# M0 AgentScope 2.0.5 源码级调研与底座冻结结论

> **调研基线**：2026-11-22 | **Java**：OpenJDK 21 | **Spring Boot**：`4.1.1` | **MyBatis-Plus**：`3.5.17`（`mybatis-plus-spring-boot4-starter`）| **AgentScope**：`2.0.5` | **MinIO**：`9.0.4` | **JJWT**：`0.13.0`  
> **验证手段**：基于本地 Maven 仓库中 AgentScope `2.0.5`、MinIO `9.0.4`、Spring Boot `4.1.1` 与 MyBatis-Plus `3.5.17` 的 JAR 包执行 `javap -c -p` 字节码与 POM 依赖核验。

---

## 0. 环境与依赖兼容性基线

1. **Maven 直连中央仓（避开阿里云镜像缺失扩展包）**  
   本机 `settings.xml` 默认将 `central` 镜像至 `alimaven`，缺失 `io.agentscope:agentscope-extensions-*`。必须在 `pom.xml` 中显式配置 `<repository><id>maven-central-direct</id><url>https://repo1.maven.org/maven2</url></repository>`（`id` 不为 `central`）。
2. **OkHttp 5.x KMP 拆分与 BOM 对齐**  
   - `agentscope-core:2.0.5` 依赖 `okhttp:5.3.2` + `okhttp-jvm:5.3.2`；`dashscope-sdk-java:2.22.9` 传递 `okhttp:4.12.0` / `okhttp-sse:4.12.0` / `logging-interceptor:4.12.0`；`io.minio:minio:9.0.4` 声明 `okhttp:5.5.1`（其 POM 仅引用 754 字节的 KMP 占位 stub，真正字节码在 `okhttp-jvm:5.5.1`）。
   - **决策**：在 `pom.xml` `<dependencyManagement>` 中导入 `com.squareup.okhttp3:okhttp-bom:5.5.1` 与 `com.squareup.okio:okio-bom:3.18.1`，将所有 `okhttp` / `okhttp-jvm` / `okhttp-sse` / `logging-interceptor` 与 `okio` / `okio-jvm` 统一锁在 `5.5.1` / `3.18.1`，彻底消除 `4.12.0` 降级与 KMP stub/实现版本分裂，同时 `ObjectStoragePort` 保留可替换抽象边界。
3. **Jackson 双栈彻底隔离（Jackson 3 vs Jackson 2）**  
   - Spring Boot `4.1.1` WebMVC 与 SSE 默认使用 Jackson 3（`tools.jackson:3.1.5`，`JsonMapper`），不注册 `com.fasterxml.jackson.databind.ObjectMapper` Bean。
   - AgentScope `2.0.5`、`jjwt-jackson:0.13.0` 与 MyBatis-Plus `JacksonTypeHandler` 使用 Jackson 2（`com.fasterxml.jackson:2.21.5`，`ObjectMapper`）。
   - **决策**：保持 Boot 默认 `JsonMapper` 承接 HTTP/SSE；通过独立 `Jackson2Config` 初始化 `JacksonTypeHandler.setObjectMapper(...)` 并仅以非 `@Primary` 具名 Bean `@Bean("jackson2ObjectMapper")` 供给内部组件，严禁混用或回退 `preferred-json-mapper=jackson2`。
4. **MyBatis-Plus Boot 4 测试 Starter 字节码差异**  
   `mybatis-plus-spring-boot4-starter-test:3.5.17` 中的 `@MybatisPlusTest` 注解字节码仍引用 Boot 3 已移除的 `org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase`。项目统一采用 Boot `4.1.1` 原生测试 starter（`spring-boot-starter-webmvc-test`、`spring-boot-starter-data-redis-test`、`spring-boot-starter-jdbc-test`、`spring-boot-starter-security-test`）。

---

## 1. Probe 1 — `DistributedStore`、PG/JDBC DDL、CAS 与 `AgentState` 隔离

### 1.1 `JdbcDistributedStore` vs `PostgresDistributedStore`
通过 `javap` 检查 `agentscope-extensions-jdbc:2.0.5` 与 `agentscope-extensions-postgresql:2.0.5`：
- 两者均实现 `io.agentscope.harness.agent.DistributedStore`：
  ```java
  public interface DistributedStore {
    AgentStateStore agentStateStore();
    BaseStore baseStore();
    default SandboxSnapshotSpec sandboxSnapshotSpec();
    default SandboxExecutionGuard sandboxExecutionGuard();
    default MessageBus messageBus();
    default AsyncToolRegistry asyncToolRegistry();
    default TaskRepository taskRepository();
    default SessionTurnGate sessionTurnGate();
    default TeamClient teamClient();
    static DistributedStore.Builder builder();
  }
  ```
- **选用 `JdbcDistributedStore.create(DataSource)`**（`agentscope-extensions-jdbc:2.0.5`）：官方统一 JDBC 扩展，自动识别 `PostgresDialect`，不仅覆盖 `agentscope_store` 与 `agentscope_sessions`，还内置快照表与基于 PostgreSQL Advisory Lock 的分布式锁。

### 1.2 自动建表 DDL、索引与 CAS / 锁机制
- **`agentscope_store`**（`JdbcStore`）：
  - 字段：`(namespace_path VARCHAR(2048) NOT NULL, item_key VARCHAR(2048) NOT NULL, value_json TEXT NOT NULL, version BIGINT NOT NULL, updated_at BIGINT NOT NULL, PRIMARY KEY (namespace_path, item_key))`
  - 索引：`CREATE INDEX IF NOT EXISTS agentscope_store_namespace_idx ON agentscope_store (namespace_path)`
  - 命名空间序列化：`NS_SEPARATOR = "\u001f"` 拼接 `List<String>`。
- **`agentscope_sessions`**（`JdbcAgentStateStore`）：
  - 字段：`(session_id VARCHAR(255) NOT NULL, state_key VARCHAR(255) NOT NULL, item_index INT NOT NULL DEFAULT 0, state_data TEXT NOT NULL, version BIGINT NOT NULL DEFAULT 0, created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP, updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP, PRIMARY KEY (session_id, state_key, item_index))`
  - 索引：`CREATE INDEX IF NOT EXISTS agentscope_sessions_session_idx ON agentscope_sessions (session_id)`
- **`agentscope_snapshots`**（`JdbcRemoteSnapshotClient`）：
  - 字段：`(snapshot_id VARCHAR(512) NOT NULL PRIMARY KEY, data BYTEA NOT NULL, created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP)`
- **CAS 与并发控制**：
  - `BaseStore.putIfVersion(List<String> namespace, String key, Map<String, Object> value, long expectedVersion)` 返回 `boolean`（基于 `version` 乐观锁更新）；
  - `AgentStateStore.saveIfVersion(String userId, String sessionId, String stateKey, State state, long expectedVersion)` 返回新 `long` 版本号；
  - `PostgresDialect.tryEnter(String, int)` 使用 `pg_try_advisory_lock(composeLockKey)`（SHA-256 映射为 64-bit `long`）+ 100ms 轮询退避。

### 1.3 关键发现：`ReActAgent` `AgentState` 槽位键不含 `agentId`
对 `ReActAgent.loadOrCreateAgentStateForSlot` 与 `JdbcAgentStateStore.slotId(String userId, String sessionId)` 反编译确认：
- `ReActAgent` 写入 `AgentStateStore` 时恒定使用 `stateKey = "agent_state"`；
- `JdbcAgentStateStore.slotId(userId, sessionId)` 拼接格式为 `userId + ":" + sessionId`（总长不超过 255 字符，空白 `sessionId` 直接抛 `IllegalArgumentException`），**不包含 `agentId`**。
- **架构约束**：为避免 `chat` 与 `web_app` 短期上下文串扰，每个会话必须分配全局唯一的派生 `sessionId`（例如 `"conv-" + conversationId` 或 `"mode:" + mode + ":conv:" + conversationId`）。

---

## 2. Probe 2 — `RemoteFilesystemSpec(IsolationScope.USER)` 与跨模式 `MEMORY.md` 共享

### 2.1 `IsolationScope` 与 `RemoteFilesystemSpec` 命名空间规则
- `io.agentscope.harness.agent.IsolationScope` 枚举常量为：`SESSION`、`USER`、`AGENT`、`GLOBAL`（注意第 3 个常量为 `AGENT`，并非 `SHARED`）。
- `io.agentscope.harness.agent.filesystem.spec.RemoteFilesystemSpec.lambda$storeNamespace$1`（`javap -c`）：
  - `SESSION` → `["agents", agentName, "sessions", sessionIdOrDefault]`
  - `USER` → `["agents", agentName, "users", userIdOrAnonymous]`
  - `AGENT` → `["agents", agentName, "shared"]`
  - `GLOBAL` → `["global"]`
- `RemoteFilesystemSpec.toFilesystem(Path, String, NamespaceFactory)` 通过 `OverlayFilesystem` 路由并追加最后一段子命名空间：
  - `AGENTS.md`、`MEMORY.md`、`tools.json` → `"root"` 段 → `["agents", agentName, "users", userId, "root"]`（`RemoteFilesystem.normalizePath` 会补前导 `/`，`MEMORY.md` 对应 `item_key = "/MEMORY.md"`）
  - `memory/` → `"memory"` 段 → `["agents", agentName, "users", userId, "memory"]`
  - `skills/` → `"skills"`，`subagents/` → `"subagents"`，`knowledge/` → `"knowledge"`

### 2.2 关键发现：`HarnessAgent` 默认回退 `LocalFilesystemSpec`
对 `HarnessAgentBuilderSupport.resolveFilesystem` 反编译确认：即使配置了 `.distributedStore(store)`，若未显式传入 `.filesystem(...)`，框架仍默认使用 `LocalFilesystemSpec`！  
**强制要求**：必须显式调用 `.filesystem(new RemoteFilesystemSpec(sharedStore).isolationScope(IsolationScope.USER))`，长期记忆才会真实落入 PG `agentscope_store`。

### 2.3 跨模式共享方案：`SharedUserMemoryStore`
由于 `IsolationScope.USER` 在 `namespace[1]` 嵌入了 `agentName`（`"chat"` vs `"web-app"`），在 `BaseStore` 外层包装 `SharedUserMemoryStore` 执行精准归一化：
- 当且仅当 `ns.size() >= 4 && "agents".equals(ns.get(0)) && "users".equals(ns.get(2))`，且满足以下任一条件时，将 `ns.get(1)` 归一化为 `"shared-user"`：
  1. `ns.size() == 4`（基础用户根前缀）；
  2. `"memory".equals(ns.get(4))`（`memory/YYYY-MM-DD.md` 日志目录及其 `search`）；
  3. `"root".equals(ns.get(4))` 且 `key` 为 `null`（`search` 扫描）或 `"MEMORY.md"` / `"/MEMORY.md"`。
- 效果：`chat` 与 `web-app` 无缝读写同一份用户级 `MEMORY.md` 与 `memory/`，同时 `AGENTS.md`、`tools.json`、`skills/` 及其他用户的全部文件保持严格隔离，且完整透传 `putIfVersion` CAS 语义。

---

## 3. Probe 3 — `DurableRuntime` 缺失验证与 Turn 执行策略冻结

### 3.1 `DurableRuntime` 存在性核验
核查 AgentScope `2.0.5` 全量 JAR 与 Maven Central `2.1.0-BETA1`：`io.agentscope:agentscope-durable` 与 `DurableRuntime`（含 HITL `pause/respond` 托管层）**尚未在 `2.0.5` 发布**。

### 3.2 `HarnessAgent` / `AgentRun` / `AgentEvent` / `DashScopeChatModel` 实测签名
- **`HarnessAgent`**：
  - `public AgentRun<AgentEvent> prepareRun(List<Msg> msgs, RuntimeContext ctx)`
  - `public Flux<AgentEvent> streamEvents(List<Msg> msgs, RuntimeContext ctx)`
  - `public Mono<Msg> call(Msg msg, RuntimeContext ctx)`
  - `public void interrupt(String userId, String sessionId)` / `interrupt(RuntimeContext)`
  - `public ReActAgent getDelegate()`（`getDelegate().getAgentState(userId, sessionId)` 可直接从 `AgentStateStore` 冷加载 `AgentState`）
- **`AgentRun<T>`**（`io.agentscope.core.agent.AgentRun`）：
  - `runId()`, `status()`（`CREATED, QUEUED, RUNNING, COMPLETED, FAILED, CANCELLED`）, `stream()`, `termination()`, `cancel()`, `interrupt()`。
- **`AgentEvent` & `AgentEventType`**：共 31 个枚举值（含 `TEXT_BLOCK_DELTA`、`THINKING_BLOCK_DELTA`、`TOOL_CALL_START`、`TOOL_RESULT_END`、`MODEL_CALL_END`、`AGENT_RESULT`、`EXCEED_MAX_ITERS`、`REQUIRE_USER_CONFIRM` 等），支持 `withSource(String)` 标识事件来源（`"main"` / `"web-builder"`）。
- **`DashScopeChatModel`**：通过 `DashScopeChatModel.builder().apiKey(...).modelName(...).stream(true)...build()` 构建，调用接口为 `Flux<ChatResponse> stream(List<Msg>, List<ToolSchema>, GenerateOptions)`。

### 3.3 冻结决策（M1）
按 `docs/agent-architecture.md` §5.1 立即启用**兜底方案：`TurnRunner`**：
- `POST /api/chat/turns` 写 `chat_turn(status='RUNNING')`（依赖 PG 部分唯一索引 `uk_turn_active` 防同会话并发），提交 Spring 异步线程池执行 `HarnessAgent.prepareRun(...)`；
- `AgentEventMapper` 将内部 `AgentEvent` 映射为标准 9 类 SSE 帧写入 Redis Stream `turn:{id}:events`（`XRANGE` 补帧 + 实时推送 + 15s 心跳）；
- `POST /api/chat/turns/{id}/stop` 触发 `AgentRun.interrupt()` / `HarnessAgent.interrupt(...)` 并落终态 `STOPPED`。

---

## 4. Probe 4 — `subagentFactory`、`SandboxLifecycleMiddleware` 与 `<1MB` 快照

### 4.1 字节码实测结论
- **`HarnessAgent$Builder.subagentFactory`**：签名接受 `Function<String, Agent>`，调用方（`HarnessAgentBuilderSupport`）传入的是子 Agent `name`（**不传入 `RuntimeContext`**），无法在子 Agent 装配阶段按每次请求动态感知会话/站点上下文。
- **`SandboxLifecycleMiddleware`**：仅提供 `setBeforeStartCallback(Consumer<RuntimeContext>)`、`acquireForCall(RuntimeContext)`、`releaseForCall(RuntimeContext)`；`releaseForCall` 在流完成后立即触发 `sandbox.stop()` → `doPersistWorkspace()` → `sandbox.shutdown()`，**不存在 `beforeRelease` / `beforePersist` 生命周期钩子**。
- **`DockerSandbox.doPersistWorkspace()`**：直接执行 `tar -cf - -C <workspaceRoot> .`，仅排除 bind-mount 路径，**不会自动排除 `node_modules`**。
- **`AbstractSandboxFilesystem`**：提供 `execute(RuntimeContext, String command, Integer timeoutSeconds)` 与 `downloadFiles(RuntimeContext, List<String>)` / `read` 等标准文件操作接口。

### 4.2 冻结决策（M2）
按 `docs/agent-architecture.md` §2.2 立即采用 **方案 2：显式受控工具 `build_and_preview_site(instruction)`**：
1. `web-app` 主 Agent 注册纯 Java 工具 `build_and_preview_site`，工具内部编程式驱动 Runtime B（`web-builder`，显式 `.disableMemoryHooks().disableMemoryTools()`），将 `web-builder` 的 `streamEvents()` 打上 `source = "web-builder"` 实时桥接至当前 Turn 的 SSE 流；
2. Runtime B 构建成功后、在退出前由 Java 侧在沙箱内执行 `rm -rf node_modules` 并通过 `AbstractSandboxFilesystem` 单次打包提取 `dist/` 与轻量源码快照（`< 1MB`），确定性调用 `PublishService.stagePreview()`；
3. 主 Agent 拿到工具返回的 `{version, artifactId, previewUrl, summary}` 后向用户输出总结。

---

## 5. Probe 5 — `AgentRunFilesystemSpec` 静态核查（M5 NAS 就绪度）

对 `agentscope-extensions-sandbox-agentrun:2.0.5` 中的 `AgentRunFilesystemSpec` 与 `AgentRunSandboxClient.resolveWorkspaceRoot` 进行 `javap -c` 静态核查：
- `AgentRunSandboxClient.resolveWorkspaceRoot` 在显式配置 `WorkspaceSpec.getRoot()` 时**原样返回该路径**，不会自动拼接 `sessionId`；未配置时采用 `options.getWorkspaceRoot()`（随机 UUID `sessionId` 会映射为 26 位 Crockford Base32 `sandboxId`）。
- **M5 约束**：未来切至阿里云 AgentRun + NAS 时，`SandboxSpecFactory` 必须显式为每个站点设置独立 `WorkspaceSpec.root("/mnt/nas/workspace/webapp-site-" + siteId)`，严禁所有站点共用同一个 `/mnt/nas/workspace` 根路径。

---

## 6. M0 架构决策汇总表

| 维度 | 调研发现（`2.0.5` 实证） | M0–M5 冻结决策 |
|---|---|---|
| 分布式存储 | `JdbcDistributedStore` 覆盖 4 张表 + PG Advisory Lock | 采用 `JdbcDistributedStore.create(dataSource)` |
| `AgentState` 隔离 | `slotId = userId + ":" + sessionId`（无 `agentId`） | 每会话强制分配唯一派生 `sessionId` |
| 跨模式 `MEMORY.md` | `IsolationScope.USER` 含 `agentName`；默认回退本地 FS | 显式传入 `RemoteFilesystemSpec(new SharedUserMemoryStore(...))` |
| Turn 执行与断连 | 无 `DurableRuntime` / `agentscope-durable` | 采用 §5.1 `TurnRunner` + Redis Stream `turn:{id}:events` |
| Runtime B 委派与快照 | `subagentFactory` 不传 `RuntimeContext`；无 `beforeRelease` 钩子；`doPersistWorkspace` 不排除 `node_modules` | 采用 §2.2 方案 2：`build_and_preview_site` 工具 + `PublishService.stagePreview()` + `rm -rf node_modules` |
| OkHttp & Jackson | `minio:9.0.4` 用 OkHttp `5.5.1`（KMP stub）vs `dashscope` `4.12.0`；Boot 4 WebMVC 用 Jackson 3 vs AgentScope/MP 用 Jackson 2 | 导入 `okhttp-bom:5.5.1` + `okio-bom:3.18.1`；`ObjectStoragePort` 隔离；Jackson 2/3 严格隔离 |
| M5 AgentRun NAS | `WorkspaceSpec.getRoot()` 原样透传，不自动拼 `sessionId` | `SandboxSpecFactory` 显式传 `/mnt/nas/workspace/webapp-site-{siteId}` |
