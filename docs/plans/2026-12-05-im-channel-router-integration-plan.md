# IM 多渠道接入（飞书长连接 + QQ 机器人）V1 实施计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 为 `web-agent`（Epsilon）同步接入 **飞书机器人（官方长连接 WebSocket）** 与 **QQ 开放平台机器人（WebSocket Gateway + OpenAPI v2）** 双 IM 渠道（并在枚举/策略层预留 `TELEGRAM` 扩展位），通过 **全渠道统一反向 8 位 `/bind` 绑定码（含试错频控）+ 固定指令与确定性状态机 + 独立系统群聊服务账号与长期记忆物理隔离**，实现高安全、低复杂度、高 ROI 的 V1 闭环：
- **私聊（DM）**：必须先 `/bind` 绑定，绑定后开放全部三种能力 —— `chat`（默认，共享个人 `MEMORY.md`）、`/ppt <主题>`（程序确定性展示真实大纲 → 确认/改大纲 → 直传 `.pptx` + HMAC 签名直链 + 工作台 `/c/{convId}` 精修链接）、`/web <需求>`（异步构建预览版 → 仅预览不自动发布 → 交付摘要 + 工作台 `/c/{convId}` 预览/编辑/发布链接）；私聊会话实时同步至用户本人 Web 左侧栏，Web 端继续编辑默认静默不打扰 IM。
- **群聊（Group）**：归属独立的**系统群聊服务账号**（不占用管理员个人侧栏与个人沙箱锁），`agent_user_key = "group:{channel}:{groupId}"` 且彻底关闭长期记忆与本地工作区上下文：
  - `chat`：**无需绑定**即可 `@Bot` 对话（受 `allowUnboundGroupChat` 开关与群级频控保护），通过 3 级降级 `speakerLabel`（已绑用户昵称 → 事件体昵称 → 稳定短匿名代号如 `群友#a3f9`）区分多发言人；
  - `/ppt <主题>`（及处于 `OUTLINE_DRAFT` 时的「确认 / 改大纲」）：**必须已 `/bind` 绑定**，群内已绑定成员可协同改大纲/确认，交付 `.pptx` 原文件 + HMAC 签名直链（不发 `/c/{convId}`）；
  - `/web`：群聊暂不开放直接构建，收到后礼貌引导去私聊使用 `/web` 或访问 Web 工作台。

**Architecture:** 严格延续 `v0.4.2` 单向分层规范：
- **入站传输入口（与 Controller 同级）**：`channel/gateway/`（`FeishuWsGateway`、`QqBotGatewayClient`，均实现 `SmartLifecycle` 走纯出站长连接，**零公网 Webhook 暴露**）；
- **确定性指令路由**：`channel/router/`（`ChannelCommandRouter`，0ms 零额外 LLM 延迟，V1 不引入 L2 LLM Router 与 `inPlacePromoteMode`，留待 V2 按需叠加）；
- **业务编排与事务层**：`service/impl/`（`ChannelBindServiceImpl`、`ChannelIngressServiceImpl`、`TurnServiceImpl`）；
- **数据聚合层**：`manager/`（`ChannelBindingManager`、`AgentStateManager`）；
- **薄策略与出站防腐层**：`strategy/channel/` → `rpc/http/`（`FeishuBotHttpClient`、`QqBotHttpClient`），绝不发生 `rpc/http → service` 反向依赖。

**Tech Stack:** Java 21 · Spring Boot 4.1.1（`@Qualifier("jackson2ObjectMapper")`、`@Qualifier("externalHttpClient")`、100% Lombok `@RequiredArgsConstructor`、零 `@Autowired`）· MyBatis-Plus 3.5.17 · PostgreSQL 15+（手工执行 `docs/schema.sql`，无 Flyway / 无启动期 DDL）· Redis（事件去重 / 按聊天窗口串行锁 / 6 位反向绑定码 / QQ AccessToken & `msg_seq` / 群频控）· 飞书官方 `oapi-sdk` 2.8.2（内置 shaded OkHttp，与项目 `okhttp 5.5.1` 零冲突）· OkHttp 5.5.1（QQ Bot WebSocket Gateway）· AgentScope 2.0.5（`HarnessAgent` / `SharedUserMemoryStore`）· Vue 3 + TypeScript + Pinia + Tailwind CSS v4 + Vitest

---

## 一、全局架构与核心流程图

### 1. 总体分层与双长连接拓扑（零 Webhook 暴露）

```mermaid
flowchart TD
    Feishu["飞书开放平台 (官方长连接 WS)"]
    QQ["QQ 开放平台机器人 (WebSocket Gateway + OpenAPI v2)"]
    WebUI["Web 工作台 (个人中心生成 /bind 码 · 侧栏渠道徽标 · 右侧 Canvas)"]

    Gw["入站长连接层 channel/gateway/<br/>FeishuWsGateway · QqBotGatewayClient (SmartLifecycle)"]
    BindCtrl["ChannelBindController (/api/channels/bind-code, /bindings)"]
    Ingress["ChannelIngressServiceImpl<br/>(事件去重 / 按聊天窗口串行锁 / 权限与频控 / 3级 speakerLabel / 异步回推)"]
    CmdRouter["ChannelCommandRouter (纯确定性 0ms)<br/>(/bind · /help · /new · /ppt · /web · PPT 大纲粘性确认)"]
    BindMgr["ChannelBindingManager<br/>(channel_user_identity / channel_conversation_binding)"]
    Turn["TurnServiceImpl (submitInternalTurn + TurnCompletionCallback)<br/>Web/IM 统一从 ConversationDTO 推导 agentUserKey"]
    Exec["HarnessAgentExecutor<br/>(双缓存: DM/Web 启用个人记忆 · Group 四禁物理隔离)"]
    Ppt["PptService + PptOutlineFormatter (确定性大纲输出 → .pptx)"]
    WebBuild["WebBuilderService (仅 DM /web 预览构建, 不自动发布)"]
    Strat["薄策略层 strategy/channel/<br/>ChannelAdapterExecutor · Feishu · QqBot (预留 Telegram)"]
    ACL["纯出站防腐层 rpc/http/<br/>FeishuBotHttpClient · QqBotHttpClient"]
    Art["ArtifactController (/api/artifacts/{id}/public-download/{filename} HMAC 验签)"]

    Feishu <-->|"出站长连接 (Protobuf WS)"| Gw
    QQ <-->|"出站长连接 (JSON WS)"| Gw
    Gw -->|"异步提交 channelExecutor"| Ingress
    WebUI <-->|"登录态 REST / SSE"| BindCtrl
    WebUI <-->|"REST / SSE"| Turn

    Ingress --> BindMgr
    Ingress --> CmdRouter --> Turn --> Exec
    Exec --> Ppt
    Exec --> WebBuild
    Turn -->|"TurnCompletionCallback (仅判定本轮 blocks)"| Ingress
    Ingress --> Strat --> ACL
    ACL -->|"被动回复 / .pptx 原文件"| Feishu
    ACL -->|"被动回复 / 签名 URL 富媒体"| QQ
    Art -.->|"短时效 HMAC 签名下载 .pptx"| Feishu
    Art -.->|"短时效 HMAC 签名下载 .pptx"| QQ
```

### 2. 全渠道统一反向 `/bind` 绑定与丝滑换绑时序图

```mermaid
sequenceDiagram
    participant User as 用户 (飞书 / QQ 私聊或群聊)
    participant Web as Web 个人中心 (账号安全 Tab)
    participant BindSvc as ChannelBindServiceImpl
    participant Bot as ChannelIngressServiceImpl
    participant Mgr as ChannelBindingManager

    User->>Bot: 私聊发消息 或 群聊发 /ppt (未绑定)
    Bot-->>User: 被动回复引导: 打开 Epsilon 个人中心获取 6 位绑定码, 回复 /bind 123456
    User->>Web: 登录常用 Epsilon 账号 → 点击「生成 6 位绑定码」
    Web->>BindSvc: POST /api/channels/bind-code
    BindSvc-->>Web: Redis 写入 channel:bind:code:482910 -> userId (TTL 300s)
    User->>Bot: 在飞书/QQ 私聊或群聊发送: /bind 482910
    Bot->>BindSvc: bindByCode(channel, appId, scope, extGroupId, extUserId, "482910")
    BindSvc->>BindSvc: Lua GET+DEL 原子消费绑定码 → 校验 targetUserId 正常
    BindSvc->>Mgr: @Transactional: ① 逻辑删冲突旧绑定 ② 物理删旧外部 ID 的 DM 指针 ③ 写入新绑定
    BindSvc-->>Bot: 返回绑定/换绑结果 (含 nickname 与 switched 标志)
    Bot-->>User: 当轮被动回复「已成功绑定/切换至账号 xxx」(无需主动推送, 100% 必达)
```

### 3. 权限矩阵、记忆双键解耦与交付策略

| 维度 | 私聊（DM） | 群聊（Group） |
| :--- | :--- | :--- |
| **绑定要求** | 全部能力均需先 `/bind` | `chat` **免绑定**（受 `allowUnboundGroupChat` 与群频控保护）；`/ppt` 及大纲确认/修改 **必须已 `/bind`** |
| **会话归属 (`chat_conversation.user_id`)** | 绑定用户本人 `boundUserId` | 独立配置的**系统群聊服务账号** `groupBotUserId`（不淹没管理员个人侧栏） |
| **记忆域 (`agent_user_key`)** | `"{boundUserId}"` | `"group:{channel}:{groupId}"` |
| **长期记忆与上下文开关** | `memoryEnabled = true`（共享个人 `MEMORY.md`） | `memoryEnabled = false` + `.disableMemoryHooks().disableMemoryTools().disableWorkspaceContext().disableTranscript()` + 无记忆系统提示词 |
| **发言人识别** | 用户本人 | 3 级降级 `speakerLabel`：① 已绑 `users.nickname` → ② 事件体昵称 → ③ 稳定匿名短哈希 `群友#a3f9`（防改名注入清洗） |
| **`chat`** | 开放 | 开放（可开关 + 群每小时限流） |
| **`/ppt`** | 开放：真实大纲确认 → `.pptx` 原文件 + HMAC 直链 + 工作台 `/c/{convId}` 精修链接 | 开放（需已绑定 + 群每小时限流）：真实大纲确认 → `.pptx` 原文件 + HMAC 直链（**不发 `/c/{convId}`**） |
| **`/web`** | 开放：异步构建预览版 → 仅预览不发布 → 摘要 + 工作台 `/c/{convId}` 链接 | 暂不开放：礼貌引导私聊发 `/web` 或前往 Web 工作台 |

---

## 二、编码红线与项目规约（执行 Agent 必读）

1. **依赖注入**：`src/main/java` 下严禁 `@Autowired` 与手写 DI 构造器，统一使用 Lombok `@RequiredArgsConstructor`（`lombok.config` 已配置自动拷贝 `@Qualifier`）。
2. **单向分层铁律**：
   - `channel/gateway/`（与 `controller/` 同级）→ `service/` → `manager/` → `mapper/`
   - `service/` → `strategy/channel/` → `rpc/http/`
   - **严禁** `manager` 反向依赖 `service`，**严禁** `rpc/http` 反向依赖 `service`。
3. **标准命名与审计**：Manager/Service 内部原子方法统一用 `find*` / `get*` / `list*` / `count*` / `insert*` / `update*` / `delete*`；PO/DTO/VO 转换用 `BeanCopyUtils.copy`；多于 2 个参数的 Service/Strategy/RPC 方法封装 `*Param`；逻辑删除使用 `LambdaUpdateWrapper` 显式更新 `deleteFlag` 与 `updatedAt`（参考 `OAuthServiceImpl`）。
4. **共享 HTTP 与 Jackson Bean**：外部 HTTP 复用 `@Qualifier("externalHttpClient")` 或 `externalOkHttpClient`；JSON 复用 `@Qualifier("jackson2ObjectMapper")`（Jackson 2），严禁混用 Boot 4 Jackson 3。
5. **SQL 运维约定**：所有建表与幂等增量 DDL 仅写入 `docs/schema.sql`，不引入 Flyway，不在 Java 启动期自动执行 DDL。
6. **回归测试命令**：
   - 后端单测（Windows）：`./mvnw.cmd test -Dtest=<TestClassName>`；全量：`./mvnw.cmd test`
   - 前端校验与单测：`cd frontend && pnpm run typecheck && pnpm test && pnpm run build`

---

## 三、文件结构变更总览

### 新增文件
- **枚举与工具**：
  - `src/main/java/com/mcc/webagent/common/enums/ChannelTypeEnum.java`（含 `WEB` / `FEISHU` / `QQ_BOT` / 预留 `TELEGRAM`）
  - `src/main/java/com/mcc/webagent/common/enums/ChannelChatScopeEnum.java`
  - `src/main/java/com/mcc/webagent/common/enums/ChannelIdentityScopeEnum.java`
  - `src/main/java/com/mcc/webagent/common/enums/ChannelCommandActionEnum.java`
  - `src/main/java/com/mcc/webagent/common/util/ArtifactDownloadSignUtils.java`
- **持久化层 & 模型**：
  - `src/main/java/com/mcc/webagent/model/po/ChannelUserIdentityPO.java`
  - `src/main/java/com/mcc/webagent/model/po/ChannelConversationBindingPO.java`
  - `src/main/java/com/mcc/webagent/mapper/ChannelUserIdentityMapper.java`
  - `src/main/java/com/mcc/webagent/mapper/ChannelConversationBindingMapper.java`
  - `src/main/java/com/mcc/webagent/model/dto/ChannelInboundMessageDTO.java`
  - `src/main/java/com/mcc/webagent/model/dto/ChannelOutboundReplyDTO.java`
  - `src/main/java/com/mcc/webagent/model/dto/ChannelBindConsumeResultDTO.java`
  - `src/main/java/com/mcc/webagent/model/param/ChannelIdentityQueryParam.java`
  - `src/main/java/com/mcc/webagent/model/param/ChannelBindUpsertParam.java`
  - `src/main/java/com/mcc/webagent/model/param/ChannelBindByCodeParam.java`
  - `src/main/java/com/mcc/webagent/model/param/ChannelChatBindingParam.java`
  - `src/main/java/com/mcc/webagent/model/param/FeishuSendMessageParam.java`
  - `src/main/java/com/mcc/webagent/model/param/FeishuUploadFileParam.java`
  - `src/main/java/com/mcc/webagent/model/param/QqSendMessageParam.java`
  - `src/main/java/com/mcc/webagent/model/param/QqUploadMediaParam.java`
  - `src/main/java/com/mcc/webagent/model/param/InternalSubmitTurnParam.java`
  - `src/main/java/com/mcc/webagent/model/vo/ChannelBindCodeVO.java`
  - `src/main/java/com/mcc/webagent/model/vo/ChannelBindingVO.java`
- **Manager / 出站 ACL / 策略 / 入站网关 / 确定性路由 / Service / Controller**：
  - `src/main/java/com/mcc/webagent/manager/ChannelBindingManager.java`
  - `src/main/java/com/mcc/webagent/rpc/http/FeishuBotHttpClient.java`
  - `src/main/java/com/mcc/webagent/rpc/http/QqBotHttpClient.java`
  - `src/main/java/com/mcc/webagent/strategy/channel/ChannelAdapterStrategy.java`
  - `src/main/java/com/mcc/webagent/strategy/channel/ChannelAdapterExecutor.java`
  - `src/main/java/com/mcc/webagent/strategy/channel/FeishuChannelStrategy.java`
  - `src/main/java/com/mcc/webagent/strategy/channel/QqBotChannelStrategy.java`
  - `src/main/java/com/mcc/webagent/channel/gateway/FeishuWsGateway.java`
  - `src/main/java/com/mcc/webagent/channel/gateway/QqBotGatewayClient.java`
  - `src/main/java/com/mcc/webagent/channel/router/ChannelCommandDecision.java`
  - `src/main/java/com/mcc/webagent/channel/router/ChannelCommandRouter.java`
  - `src/main/java/com/mcc/webagent/channel/util/GroupSpeakerLabelUtils.java`
  - `src/main/java/com/mcc/webagent/channel/util/PptOutlineFormatter.java`
  - `src/main/java/com/mcc/webagent/agent/event/TurnCompletionResult.java`
  - `src/main/java/com/mcc/webagent/agent/event/TurnCompletionCallback.java`
  - `src/main/java/com/mcc/webagent/service/ChannelBindService.java`
  - `src/main/java/com/mcc/webagent/service/impl/ChannelBindServiceImpl.java`
  - `src/main/java/com/mcc/webagent/service/ChannelIngressService.java`
  - `src/main/java/com/mcc/webagent/service/impl/ChannelIngressServiceImpl.java`
  - `src/main/java/com/mcc/webagent/controller/ChannelBindController.java`
- **前端（极致轻量化：无需新增独立路由页，无需改登录/注册页）**：
  - `frontend/src/types/channel.ts`
  - `frontend/src/api/channel.ts`

### 修改文件
- `pom.xml`、`docs/schema.sql`、`src/main/resources/application.yaml`、`deploy/.env.example`
- `src/main/java/com/mcc/webagent/config/WebAgentProperties.java`、`WebMvcConfig.java`、`AsyncConfig.java`、`ExternalHttpClientConfig.java`
- `src/main/java/com/mcc/webagent/common/constant/RedisKeyConstant.java`、`common/constant/AgentPromptConstant.java`、`common/enums/ErrorCodeEnum.java`
- `src/main/java/com/mcc/webagent/common/util/JwtUtils.java`（暴露包内/公共派生子密钥辅助或统一解析有效密钥）
- `src/main/java/com/mcc/webagent/model/po/ChatConversationPO.java`、`model/dto/ConversationDTO.java`、`model/vo/ConversationVO.java`
- `src/main/java/com/mcc/webagent/agent/context/TurnExecutionContext.java`、`agent/mode/AgentModeHandler.java`、`agent/mode/HarnessAgentExecutor.java`、`agent/mode/ChatModeHandler.java`、`agent/mode/WebAppModeHandler.java`、`agent/mode/PptModeHandler.java`、`agent/tool/PptAgentToolFactory.java`
- `src/main/java/com/mcc/webagent/manager/AgentStateManager.java`、`manager/TurnPersistenceManager.java`
- `src/main/java/com/mcc/webagent/service/ArtifactService.java`、`service/impl/ArtifactServiceImpl.java`、`controller/ArtifactController.java`
- `src/main/java/com/mcc/webagent/service/ConversationService.java`、`service/impl/ConversationServiceImpl.java`
- `src/main/java/com/mcc/webagent/service/TurnService.java`、`service/impl/TurnServiceImpl.java`
- `frontend/src/types/conversation.ts`、`frontend/src/components/Sidebar.vue`、`frontend/src/components/ProfileDialog.vue`、`frontend/src/views/WorkspaceView.vue`
- `docs/agent-architecture.md`、`docs/README.md`

---

## 四、分步可执行开发任务清单

### Task 1: 依赖、Schema DDL、渠道枚举、错误码、Redis Key 与配置项底座

**Files:**
- Modify: `pom.xml`
- Modify: `docs/schema.sql:198-222`（及末尾新增表与幂等增量 SQL）
- Create: `src/main/java/com/mcc/webagent/common/enums/ChannelTypeEnum.java`
- Create: `src/main/java/com/mcc/webagent/common/enums/ChannelChatScopeEnum.java`
- Create: `src/main/java/com/mcc/webagent/common/enums/ChannelIdentityScopeEnum.java`
- Create: `src/main/java/com/mcc/webagent/common/enums/ChannelCommandActionEnum.java`
- Modify: `src/main/java/com/mcc/webagent/common/enums/ErrorCodeEnum.java`
- Modify: `src/main/java/com/mcc/webagent/common/constant/RedisKeyConstant.java`
- Modify: `src/main/java/com/mcc/webagent/config/WebAgentProperties.java`
- Modify: `src/main/resources/application.yaml`
- Modify: `deploy/.env.example`
- Test: `src/test/java/com/mcc/webagent/common/enums/ChannelEnumsAndConfigTest.java`

- [ ] **Step 1: 编写失败的枚举、Redis Key 与配置默认值单测**

```java
// src/test/java/com/mcc/webagent/common/enums/ChannelEnumsAndConfigTest.java
package com.mcc.webagent.common.enums;

import com.mcc.webagent.common.constant.RedisKeyConstant;
import com.mcc.webagent.config.WebAgentProperties;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ChannelEnumsAndConfigTest {

    @Test
    void shouldParseChannelTypesAndBuildRedisKeys() {
        assertEquals(ChannelTypeEnum.FEISHU, ChannelTypeEnum.fromCode("feishu").orElseThrow());
        assertEquals(ChannelTypeEnum.QQ_BOT, ChannelTypeEnum.fromCode("QQ_BOT").orElseThrow());
        assertEquals(ChannelTypeEnum.TELEGRAM, ChannelTypeEnum.fromCode("telegram").orElseThrow());
        assertEquals(ChannelChatScopeEnum.GROUP, ChannelChatScopeEnum.fromCode("group").orElseThrow());
        assertEquals(ChannelIdentityScopeEnum.GROUP_MEMBER, ChannelIdentityScopeEnum.fromCode("group_member").orElseThrow());

        assertEquals("channel:bind:code:482910", RedisKeyConstant.buildChannelBindCodeKey("482910"));
        assertEquals("channel:dedup:feishu:ev1", RedisKeyConstant.buildChannelEventDedupKey("feishu", "ev1"));
        assertEquals("channel:chat:lock:qq_bot:app1:group:g1",
                RedisKeyConstant.buildChannelChatLockKey("qq_bot", "app1", "group", "g1"));
        assertEquals("channel:token:qq_bot:app1", RedisKeyConstant.buildChannelAccessTokenKey("qq_bot", "app1"));
        assertEquals("channel:qq:msgseq:m1", RedisKeyConstant.buildQqMsgSeqKey("m1"));
        assertEquals("channel:group:chat:2026120516:qq_bot:g1",
                RedisKeyConstant.buildChannelGroupChatLimitKey("2026120516", "qq_bot", "g1"));
        assertEquals("channel:group:ppt:2026120516:qq_bot:g1",
                RedisKeyConstant.buildChannelGroupPptLimitKey("2026120516", "qq_bot", "g1"));

        WebAgentProperties props = new WebAgentProperties();
        assertEquals(300, props.getChannel().getBindCodeTtlSeconds());
        assertTrue(props.getChannel().isAllowUnboundGroupChat());
        assertEquals(60, props.getChannel().getGroupHourlyChatLimit());
        assertEquals(5, props.getChannel().getGroupHourlyPptLimit());
    }
}
```

- [ ] **Step 2: 运行测试确认失败**

Run: `./mvnw.cmd test -Dtest=ChannelEnumsAndConfigTest`
Expected: FAIL

- [ ] **Step 3: 引入飞书 `oapi-sdk`、新增 4 个枚举并扩展 `ErrorCodeEnum` / `RedisKeyConstant`**

在 `pom.xml` 新增飞书官方 SDK 依赖（SDK 内置 shaded `com.lark.oapi.okhttp.*`，与项目 `okhttp-bom: 5.5.1` 隔离，引入后执行 `./mvnw.cmd dependency:tree -Dincludes=com.google.protobuf` 确认无外部 Protobuf 冲突）：
```xml
        <!-- Feishu Official SDK (WebSocket Long Connection + IM OpenAPI) -->
        <dependency>
            <groupId>com.larksuite.oapi</groupId>
            <artifactId>oapi-sdk</artifactId>
            <version>2.8.2</version>
        </dependency>
```

创建 4 个枚举：
- `ChannelTypeEnum`：`WEB("web")`、`FEISHU("feishu")`、`QQ_BOT("qq_bot")`、`TELEGRAM("telegram")`（预留扩展位）；
- `ChannelChatScopeEnum`：`DM("dm")`、`GROUP("group")`；
- `ChannelIdentityScopeEnum`：`UNIFIED("unified")`、`DM("dm")`、`GROUP_MEMBER("group_member")`；
- `ChannelCommandActionEnum`：`BIND`、`HELP`、`NEW_CHAT`、`START_PPT`、`START_WEB_APP`、`CONTINUE_PPT_OUTLINE`、`CONTINUE_CURRENT`。

在 `ErrorCodeEnum` 追加：
```java
    CHANNEL_UNSUPPORTED(20018, HttpStatus.BAD_REQUEST, "不支持或未启用的 IM 渠道"),
    CHANNEL_BIND_CODE_INVALID(20019, HttpStatus.BAD_REQUEST, "绑定码无效或已过期，请在 Epsilon 个人中心重新获取"),
    ARTIFACT_DOWNLOAD_SIGN_INVALID(40005, HttpStatus.FORBIDDEN, "下载链接签名无效或已过期");
```

在 `RedisKeyConstant` 追加：
```java
    public static final String CHANNEL_BIND_CODE_PREFIX = "channel:bind:code:";
    public static final String CHANNEL_BIND_FAIL_PREFIX = "channel:bind:fail:";
    public static final String CHANNEL_EVENT_DEDUP_PREFIX = "channel:dedup:";
    public static final String CHANNEL_CHAT_LOCK_PREFIX = "channel:chat:lock:";
    public static final String CHANNEL_ACCESS_TOKEN_PREFIX = "channel:token:";
    public static final String CHANNEL_QQ_MSGSEQ_PREFIX = "channel:qq:msgseq:";
    public static final String CHANNEL_GROUP_CHAT_LIMIT_PREFIX = "channel:group:chat:";
    public static final String CHANNEL_GROUP_PPT_LIMIT_PREFIX = "channel:group:ppt:";
```
并补齐对应 `build*Key(...)` 静态构造方法。

- [ ] **Step 4: 扩展 `WebAgentProperties`、`application.yaml`、`deploy/.env.example` 与 `docs/schema.sql`**

在 `WebAgentProperties` 新增属性段：
```java
    private Channel channel = new Channel();

    @Data
    public static class Channel {
        private String publicBaseUrl = "https://www.epsilon.beauty";
        private int bindCodeTtlSeconds = 300;
        private int bindMaxFailAttempts = 5;
        private int bindFailCooldownSeconds = 600;
        private int eventDedupTtlSeconds = 86400;
        private int chatLockTtlSeconds = 30;
        private long downloadSignTtlSeconds = 86400L;
        private String downloadSignSecret = "";
        private Long groupBotUserId;
        private boolean allowUnboundGroupChat = true;
        private int groupHourlyChatLimit = 60;
        private int groupHourlyPptLimit = 5;
        private Feishu feishu = new Feishu();
        private QqBot qqBot = new QqBot();

        @Data
        public static class Feishu {
            private boolean enabled = false;
            private String appId = "";
            private String appSecret = "";
            private String apiBaseUrl = "https://open.feishu.cn/open-apis";
        }

        @Data
        public static class QqBot {
            private boolean enabled = false;
            private String appId = "";
            private String clientSecret = "";
            private String tokenUrl = "https://bots.qq.com/app/getAppAccessToken";
            private String apiBaseUrl = "https://api.sgroup.qq.com";
            private boolean sandbox = false;
        }
    }
```

在 `docs/schema.sql` 中给 `chat_conversation` 增加 3 列，并在文件末尾新增 2 张精简表与幂等增量 SQL：
```sql
-- chat_conversation 新增列（同时补入 CREATE TABLE 与末尾幂等 ALTER TABLE）
alter table chat_conversation add column if not exists source_channel varchar(32) not null default 'web';
alter table chat_conversation add column if not exists source_scope varchar(16) not null default 'dm';
alter table chat_conversation add column if not exists agent_user_key varchar(128);

-- 3.6 channel_user_identity —— IM 渠道外部身份 ↔ users.id 映射表（1:N，支持飞书/QQ/预留 Telegram）
create table if not exists channel_user_identity (
    id                bigserial    primary key,
    user_id           bigint       not null references users (id),
    channel_type      varchar(32)  not null,                 -- feishu / qq_bot / telegram
    app_id            varchar(128) not null default '',
    identity_scope    varchar(32)  not null,                 -- unified / dm / group_member
    external_group_id varchar(128) not null default '',      -- 仅 group_member 时填群 ID
    external_user_id  varchar(128) not null,                 -- 飞书 open_id / QQ user_openid 或 member_openid
    union_id          varchar(128),
    external_nickname varchar(128),
    delete_flag       smallint     not null default 0,       -- 0=有效 1=已解绑
    last_active_at    timestamptz,
    created_at        timestamptz  not null default now(),
    updated_at        timestamptz  not null default now()
);

create unique index if not exists uk_channel_ext_uid
    on channel_user_identity (channel_type, app_id, identity_scope, external_group_id, external_user_id)
    where delete_flag = 0;

create unique index if not exists uk_channel_user_scope
    on channel_user_identity (user_id, channel_type, app_id, identity_scope, external_group_id)
    where delete_flag = 0;

create index if not exists idx_channel_identity_user
    on channel_user_identity (user_id)
    where delete_flag = 0;

-- 3.7 channel_conversation_binding —— IM 聊天窗口 ↔ 当前活跃 Web 会话指针表
create table if not exists channel_conversation_binding (
    id                     bigserial    primary key,
    channel_type           varchar(32)  not null,            -- feishu / qq_bot / telegram
    app_id                 varchar(128) not null default '',
    chat_scope             varchar(16)  not null,            -- dm / group
    external_chat_id       varchar(128) not null,            -- 私聊填 external_user_id，群聊填 external_group_id
    owner_user_id          bigint       not null references users (id),
    active_conversation_id bigint       references chat_conversation (id),
    created_at             timestamptz  not null default now(),
    updated_at             timestamptz  not null default now()
);

create unique index if not exists uk_channel_chat_binding
    on channel_conversation_binding (channel_type, app_id, chat_scope, external_chat_id);
```

同步在 `src/main/resources/application.yaml` 与 `deploy/.env.example` 补齐 `webagent.channel.*` 环境变量占位。

- [ ] **Step 5: 运行测试与依赖检查确认通过并提交**

Run: `./mvnw.cmd test -Dtest=ChannelEnumsAndConfigTest`
Expected: PASS

```bash
git add pom.xml docs/schema.sql src/main/resources/application.yaml deploy/.env.example src/main/java/com/mcc/webagent/common/ src/main/java/com/mcc/webagent/config/WebAgentProperties.java src/test/java/com/mcc/webagent/common/enums/ChannelEnumsAndConfigTest.java
git commit -m "feat(channel): add Feishu SDK, schema DDL, channel enums, redis keys and properties"
```

---

### Task 2: 渠道持久化 PO / Mapper 与 `ChannelBindingManager`

**Files:**
- Modify: `src/main/java/com/mcc/webagent/model/po/ChatConversationPO.java`
- Modify: `src/main/java/com/mcc/webagent/model/dto/ConversationDTO.java`
- Modify: `src/main/java/com/mcc/webagent/model/vo/ConversationVO.java`
- Create: `src/main/java/com/mcc/webagent/model/po/ChannelUserIdentityPO.java`
- Create: `src/main/java/com/mcc/webagent/model/po/ChannelConversationBindingPO.java`
- Create: `src/main/java/com/mcc/webagent/mapper/ChannelUserIdentityMapper.java`
- Create: `src/main/java/com/mcc/webagent/mapper/ChannelConversationBindingMapper.java`
- Create: `src/main/java/com/mcc/webagent/model/param/ChannelIdentityQueryParam.java`
- Create: `src/main/java/com/mcc/webagent/model/param/ChannelBindUpsertParam.java`
- Create: `src/main/java/com/mcc/webagent/model/param/ChannelChatBindingParam.java`
- Create: `src/main/java/com/mcc/webagent/model/vo/ChannelBindCodeVO.java`
- Create: `src/main/java/com/mcc/webagent/model/vo/ChannelBindingVO.java`
- Create: `src/main/java/com/mcc/webagent/manager/ChannelBindingManager.java`
- Test: `src/test/java/com/mcc/webagent/manager/ChannelBindingManagerTest.java`

- [ ] **Step 1: 编写 `ChannelBindingManagerTest` 覆盖 QQ 群身份回退匹配 `DM`、逻辑删除显式刷时间戳及物理删除 DM 指针**

```java
// src/test/java/com/mcc/webagent/manager/ChannelBindingManagerTest.java
package com.mcc.webagent.manager;

import com.mcc.webagent.common.enums.ChannelIdentityScopeEnum;
import com.mcc.webagent.common.enums.ChannelTypeEnum;
import com.mcc.webagent.mapper.ChannelConversationBindingMapper;
import com.mcc.webagent.mapper.ChannelUserIdentityMapper;
import com.mcc.webagent.model.param.ChannelIdentityQueryParam;
import com.mcc.webagent.model.po.ChannelUserIdentityPO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ChannelBindingManagerTest {

    @Mock
    private ChannelUserIdentityMapper identityMapper;
    @Mock
    private ChannelConversationBindingMapper chatBindingMapper;
    @InjectMocks
    private ChannelBindingManager manager;

    @Test
    void shouldResolveQqGroupIdentityFallingBackToDmScope() {
        ChannelUserIdentityPO dmIdentity = new ChannelUserIdentityPO();
        dmIdentity.setUserId(101L);
        dmIdentity.setChannelType(ChannelTypeEnum.QQ_BOT.getCode());
        dmIdentity.setIdentityScope(ChannelIdentityScopeEnum.DM.getCode());
        dmIdentity.setExternalUserId("openid-same");

        when(identityMapper.selectOne(any())).thenReturn(null, dmIdentity);

        ChannelUserIdentityPO found = manager.findActiveIdentityForGroup(
                ChannelIdentityQueryParam.builder()
                        .channelType(ChannelTypeEnum.QQ_BOT.getCode())
                        .appId("app1")
                        .externalGroupId("grp1")
                        .externalUserId("openid-same")
                        .build());

        assertNotNull(found);
        assertEquals(101L, found.getUserId());
        verify(identityMapper, times(2)).selectOne(any());
    }

    @Test
    void shouldDeleteDmChatBindingRowOnAccountSwitchOrUnbind() {
        manager.deleteDmChatBinding(ChannelTypeEnum.QQ_BOT.getCode(), "app1", "u_openid_1");
        verify(chatBindingMapper).delete(any());
    }
}
```

- [ ] **Step 2: 运行测试确认失败**

Run: `./mvnw.cmd test -Dtest=ChannelBindingManagerTest`
Expected: FAIL

- [ ] **Step 3: 实现 PO / DTO / VO / Mapper 与 `ChannelBindingManager`**

1. 在 `ChatConversationPO`、`ConversationDTO` 新增 `sourceChannel`、`sourceScope`、`agentUserKey`；在 `ConversationDTO` 增加单一事实来源辅助方法：
```java
    public String resolveAgentUserKey() {
        if (agentUserKey != null && !agentUserKey.isBlank()) {
            return agentUserKey.trim();
        }
        return userId != null ? String.valueOf(userId) : "";
    }

    public boolean isGroupScope() {
        return ChannelChatScopeEnum.GROUP.matches(sourceScope);
    }
```
在 `ConversationVO` 新增 `sourceChannel`、`sourceScope`。

2. 创建 `ChannelUserIdentityPO`（`@TableLogic(value = "0", delval = "1") private Short deleteFlag;` + `@TableField(fill = FieldFill.INSERT / INSERT_UPDATE)`）与 `ChannelConversationBindingPO`。

3. 创建 `ChannelBindingManager`（`@Component` + `@RequiredArgsConstructor`，严禁依赖 Service）：
   - `findActiveIdentity(ChannelIdentityQueryParam param)`：按 `(channelType, appId, identityScope, externalGroupId, externalUserId)` 精准查询；
   - `findActiveIdentityForGroup(ChannelIdentityQueryParam param)`：
     - `FEISHU`：直接查 `(UNIFIED, "", externalUserId)`；
     - `QQ_BOT`：优先查 `(GROUP_MEMBER, externalGroupId, externalUserId)`，未命中回退 `(DM, "", externalUserId)`；
   - `findActiveIdentityByUserAndScope(Long userId, ChannelIdentityQueryParam param)`、`listActiveIdentitiesByUserId(Long userId)`、`findActiveIdentityById(Long id, Long userId)`；
   - `insertIdentity(ChannelBindUpsertParam param)`、`updateIdentityMetadata(Long identityId, String nickname, String unionId)`；
   - `deleteIdentity(Long identityId)`：使用 `LambdaUpdateWrapper` 显式 `.set(ChannelUserIdentityPO::getDeleteFlag, ChatConstant.DELETE_FLAG_DELETED).set(ChannelUserIdentityPO::getUpdatedAt, OffsetDateTime.now())`（避免 `deleteById` 漏刷 `updatedAt`）；
   - `findChatBinding(ChannelChatBindingParam param)`、`upsertChatBinding(ChannelChatBindingParam param)`（更新时同步更新 `ownerUserId` 与 `activeConversationId`）、`clearActiveConversation(Long bindingId)`、`deleteDmChatBinding(String channelType, String appId, String externalUserId)`（直接物理删除 DM 指针行，杜绝换绑后残留旧 `owner_user_id`）。

- [ ] **Step 4: 运行测试确认通过并提交**

Run: `./mvnw.cmd test -Dtest=ChannelBindingManagerTest`
Expected: PASS

```bash
git add src/main/java/com/mcc/webagent/model/ src/main/java/com/mcc/webagent/mapper/Channel*.java src/main/java/com/mcc/webagent/manager/ChannelBindingManager.java src/test/java/com/mcc/webagent/manager/ChannelBindingManagerTest.java
git commit -m "feat(channel): add channel identity/chat-binding PO, mappers and manager"
```

---

### Task 3: 双键记忆隔离全路径贯通（含 Web 续聊）与无状态 HMAC `.pptx` 签名下载

**Files:**
- Modify: `src/main/java/com/mcc/webagent/common/constant/AgentPromptConstant.java`
- Modify: `src/main/java/com/mcc/webagent/common/util/JwtUtils.java`
- Create: `src/main/java/com/mcc/webagent/common/util/ArtifactDownloadSignUtils.java`
- Modify: `src/main/java/com/mcc/webagent/agent/context/TurnExecutionContext.java`
- Modify: `src/main/java/com/mcc/webagent/agent/mode/AgentModeHandler.java`
- Modify: `src/main/java/com/mcc/webagent/agent/mode/HarnessAgentExecutor.java`
- Modify: `src/main/java/com/mcc/webagent/agent/mode/ChatModeHandler.java`
- Modify: `src/main/java/com/mcc/webagent/agent/mode/WebAppModeHandler.java`
- Modify: `src/main/java/com/mcc/webagent/agent/mode/PptModeHandler.java`
- Modify: `src/main/java/com/mcc/webagent/manager/AgentStateManager.java`
- Modify: `src/main/java/com/mcc/webagent/service/ConversationService.java`
- Modify: `src/main/java/com/mcc/webagent/service/impl/ConversationServiceImpl.java`
- Modify: `src/main/java/com/mcc/webagent/service/impl/TurnServiceImpl.java`（统一 `agentUserKey` 推导）
- Modify: `src/main/java/com/mcc/webagent/service/ArtifactService.java`
- Modify: `src/main/java/com/mcc/webagent/service/impl/ArtifactServiceImpl.java`
- Modify: `src/main/java/com/mcc/webagent/controller/ArtifactController.java`
- Modify: `src/main/java/com/mcc/webagent/config/WebMvcConfig.java`
- Test: `src/test/java/com/mcc/webagent/common/util/ArtifactDownloadSignUtilsTest.java`
- Test: `src/test/java/com/mcc/webagent/agent/mode/HarnessAgentExecutorMemoryIsolationTest.java`

- [ ] **Step 1: 编写失败的 HMAC 签名校验（含空密钥域分离兜底）与双键记忆隔离单测**

```java
// src/test/java/com/mcc/webagent/common/util/ArtifactDownloadSignUtilsTest.java
package com.mcc.webagent.common.util;

import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.*;

class ArtifactDownloadSignUtilsTest {

    private static final String SECRET = "test-secret-key-for-hmac-signing-32bytes!";

    @Test
    void shouldSignVerifyAndRejectTamperedOrExpiredDownloadLinks() {
        long now = Instant.now().getEpochSecond();
        long exp = now + 3600;
        String sig = ArtifactDownloadSignUtils.sign(42L, exp, SECRET);

        assertTrue(ArtifactDownloadSignUtils.verify(42L, exp, sig, SECRET, now));
        assertFalse(ArtifactDownloadSignUtils.verify(43L, exp, sig, SECRET, now));
        assertFalse(ArtifactDownloadSignUtils.verify(42L, exp + 1, sig, SECRET, now));
        assertFalse(ArtifactDownloadSignUtils.verify(42L, now - 1,
                ArtifactDownloadSignUtils.sign(42L, now - 1, SECRET), SECRET, now));
    }

    @Test
    void shouldDeriveDomainSeparatedSecretSafelyWhenCustomSecretBlank() {
        String derived = ArtifactDownloadSignUtils.resolveEffectiveSecret("", "base-jwt-secret");
        assertNotNull(derived);
        assertFalse(derived.isBlank());
        assertNotEquals("base-jwt-secret", derived);
    }
}
```

```java
// src/test/java/com/mcc/webagent/agent/mode/HarnessAgentExecutorMemoryIsolationTest.java
package com.mcc.webagent.agent.mode;

import com.mcc.webagent.agent.context.TurnExecutionContext;
import com.mcc.webagent.common.enums.AgentModeEnum;
import com.mcc.webagent.common.enums.ChannelChatScopeEnum;
import com.mcc.webagent.common.enums.ChannelTypeEnum;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

class HarnessAgentExecutorMemoryIsolationTest {

    @Test
    void shouldUseGroupScopedKeyAndDisableMemoryForGroupConversations() {
        TurnExecutionContext groupCtx = new TurnExecutionContext(
                900L, 99L, 1001L, "chat-99", AgentModeEnum.CHAT, null,
                "你好", Collections.emptyList(), Collections.emptyList(),
                true, false, null, new AtomicBoolean(false),
                "group:qq_bot:grp-88", ChannelTypeEnum.QQ_BOT, ChannelChatScopeEnum.GROUP, true,
                "[发言人: 群友#a3f9] ");

        assertEquals("group:qq_bot:grp-88", groupCtx.resolveAgentUserKey());
        assertTrue(groupCtx.disableLongTermMemory());
        assertEquals(
                new HarnessAgentExecutor.AgentCacheKey(AgentModeEnum.CHAT, false),
                HarnessAgentExecutor.AgentCacheKey.of(AgentModeEnum.CHAT, true));

        TurnExecutionContext dmCtx = new TurnExecutionContext(
                7L, 12L, 1002L, "chat-12", AgentModeEnum.CHAT, null,
                "你好", null, new AtomicBoolean(false));
        assertEquals("7", dmCtx.resolveAgentUserKey());
        assertFalse(dmCtx.disableLongTermMemory());
    }
}
```

- [ ] **Step 2: 运行测试确认失败**

Run: `./mvnw.cmd test -Dtest=ArtifactDownloadSignUtilsTest,HarnessAgentExecutorMemoryIsolationTest`
Expected: FAIL

- [ ] **Step 3: 实现全路径双键记忆隔离与无状态 HMAC `.pptx` 下载**

1. **`TurnExecutionContext`**：追加 5 个字段 `(String agentUserKey, ChannelTypeEnum sourceChannel, ChannelChatScopeEnum sourceScope, boolean disableLongTermMemory, String promptPrefix)`，保留所有既有构造器重载（默认 `WEB / DM / disableLongTermMemory = false / promptPrefix = null`），新增 `resolveAgentUserKey()` 与 `buildPrefixedUserContent()`（当 `promptPrefix` 非空时拼接在 `userContent` 前传给模型，不修改原始 `userContent`）。
2. **`HarnessAgentExecutor` 与 3 个 `ModeHandler`**：
   - 将 `cachedAgents` 键改为 `record AgentCacheKey(AgentModeEnum mode, boolean memoryEnabled)`；
   - `execute()` 中 `RuntimeContext.builder().userId(ctx.resolveAgentUserKey()).sessionId(ctx.sessionId()).build()`；
   - `buildAgent(HarnessRunSpec spec, boolean memoryEnabled)` 中：
     - `memoryEnabled == true`（Web / IM 私聊）：保留现有 `RemoteFilesystemSpec(sharedUserMemoryStore).isolationScope(IsolationScope.USER)` + `memory(memoryConfig)`；
     - `memoryEnabled == false`（IM 群聊）：**不校验也不挂载 `sharedUserMemoryStore`**，同时调用 **`.disableMemoryHooks().disableMemoryTools().disableWorkspaceContext().disableTranscript()`**，仅通过 `distributedStore` 持久化群聊短期会话级 `AgentState`；
   - 在 `AgentPromptConstant` 新增 `CHAT_GROUP_SYSTEM_PROMPT`（剥离 `memory_save / memory_search` 引导，避免模型幻觉调用已禁用的记忆工具）；`ChatModeHandler` 当 `ctx.disableLongTermMemory()` 为 true 时选用该提示词；
   - `ChatModeHandler`、`WebAppModeHandler`、`PptModeHandler` 在构建模型输入时均统一使用 `ctx.buildPrefixedUserContent()`；
   - `AgentModeHandler` 与 `HarnessAgentExecutor` 补齐 `evictStateCache(String agentUserKey, String sessionId)` 重载（同时驱逐 `memoryEnabled=true/false` 两个缓存位）。
3. **`AgentStateManager`、`ConversationServiceImpl` 与 `TurnServiceImpl` 全路径统一 `agentUserKey`**：
   - `AgentStateManager` 新增 `String agentUserKey` 重载（`getContextSize` / `cloneState` / `rewindStateBeforeLastTurn`），既有 `Long userId` 重载委托 `String.valueOf(userId)`；
   - **`TurnServiceImpl` 关键加固**：`launchTurn`、`runTurnAsync`、`finalizeTurn`、`editLastTurn` **统一从 `convDTO.resolveAgentUserKey()` 与 `convDTO.isGroupScope()` 推导 `agentUserKey` 与 `disableLongTermMemory`**（即使用户/管理员后续从 Web 端打开群聊会话续聊、编辑重答，也绝不会串读个人 `MEMORY.md` 或断链丢失群上下文！）；
   - **`ConversationServiceImpl`**：`insertConversationRecord` 显式写入 `sourceChannel = "web"`、`sourceScope = "dm"`；新增 `createChannelConversation(Long ownerUserId, AgentModeEnum mode, String title, ChannelTypeEnum sourceChannel, ChannelChatScopeEnum sourceScope, String agentUserKey)`；`cloneConversation` 改传 `source.resolveAgentUserKey()`。
4. **`ArtifactDownloadSignUtils` & 免登 HMAC 签名下载**：
   - 签名密钥解析顺序：`properties.getChannel().getDownloadSignSecret()` 非空优先；否则取 `jwtUtils.getEffectiveSecretRaw()` 经 `SHA-256("artifact-download:" + raw)` 做密码学域分离派生（彻底规避 dev 环境 `jwt.secret == ""` 导致 `SecretKeySpec` 抛 `Empty key`）；
   - `ArtifactDownloadSignUtils.sign(long artifactId, long expiresAtEpochSec, String secret)` 对 `"artifact:" + artifactId + ":" + expiresAtEpochSec` 计算 HMAC-SHA256 输出 Base64URL（无 padding），`verify(...)` 用 `MessageDigest.isEqual` 常量时间比对并校验未过期；
   - `ArtifactService.openPublicSignedDownload(Long artifactId)` 严格校验 `status == READY && kind == ppt_file`（严禁放行 `upload` / `site_src` / `site_dist`！）；
   - `ArtifactController` 新增 `GET /api/artifacts/{id}/public-download/{filename}?exp={exp}&sig={sig}`（URL 路径末段显式带 `.pptx` 文件名，如 `/api/artifacts/42/public-download/deck-42.pptx?exp=...&sig=...`，保障手机 QQ 媒体抓取器精准识别 `.pptx` 扩展名；底层仍严格以 `artifact` 真实 filename 输出 `Content-Disposition`）；
   - `WebMvcConfig` 的 `excludePathPatterns` **仅追加 `"/api/artifacts/*/public-download/**"`**（长连接模式下无需开放任何 `/api/channels/*/webhook`！）。

- [ ] **Step 4: 运行测试并回归既有单测**

Run: `./mvnw.cmd test -Dtest=ArtifactDownloadSignUtilsTest,HarnessAgentExecutorMemoryIsolationTest,ArtifactServiceImplTest,ConversationServiceImplTest,TurnServiceEditLastTest`
Expected: PASS

```bash
git add src/main/java/com/mcc/webagent/ src/test/java/com/mcc/webagent/
git commit -m "feat(channel): unify agentUserKey isolation across web/IM and add HMAC PPT download"
```

---

### Task 4: 全渠道统一反向 `/bind` 绑定码服务（`ChannelBindServiceImpl` + `ChannelBindController`）

**Files:**
- Create: `src/main/java/com/mcc/webagent/model/dto/ChannelBindConsumeResultDTO.java`
- Create: `src/main/java/com/mcc/webagent/model/param/ChannelBindByCodeParam.java`
- Create: `src/main/java/com/mcc/webagent/service/ChannelBindService.java`
- Create: `src/main/java/com/mcc/webagent/service/impl/ChannelBindServiceImpl.java`
- Create: `src/main/java/com/mcc/webagent/controller/ChannelBindController.java`
- Test: `src/test/java/com/mcc/webagent/service/impl/ChannelBindServiceImplTest.java`

- [ ] **Step 1: 编写失败单测覆盖生成 6 位码、原子消费首绑、丝滑换绑清双边旧 DM 指针、无效码拒收与解绑不触发 OAuth 防锁死**

```java
// src/test/java/com/mcc/webagent/service/impl/ChannelBindServiceImplTest.java
package com.mcc.webagent.service.impl;

import com.mcc.webagent.common.enums.ChannelIdentityScopeEnum;
import com.mcc.webagent.common.enums.ChannelTypeEnum;
import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.config.WebAgentProperties;
import com.mcc.webagent.manager.ChannelBindingManager;
import com.mcc.webagent.manager.UserAccountManager;
import com.mcc.webagent.model.dto.ChannelBindConsumeResultDTO;
import com.mcc.webagent.model.param.ChannelBindByCodeParam;
import com.mcc.webagent.model.po.ChannelUserIdentityPO;
import com.mcc.webagent.model.po.UserPO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.StringRedisTemplate;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ChannelBindServiceImplTest {

    @Mock private ChannelBindingManager channelBindingManager;
    @Mock private UserAccountManager userAccountManager;
    @Mock private ObjectProvider<StringRedisTemplate> redisTemplateProvider;
    @Mock private StringRedisTemplate redisTemplate;

    @Test
    void shouldAtomicallyConsumeBindCodeSwitchAccountAndClearOldDmPointers() {
        WebAgentProperties props = new WebAgentProperties();
        ChannelBindServiceImpl service = new ChannelBindServiceImpl(
                channelBindingManager, userAccountManager, props, redisTemplateProvider);

        when(redisTemplateProvider.getIfAvailable()).thenReturn(redisTemplate);
        when(redisTemplate.execute(any(), anyList())).thenReturn("202");

        UserPO targetUser = new UserPO();
        targetUser.setId(202L);
        targetUser.setNickname("小李");
        when(userAccountManager.findActiveUserById(202L)).thenReturn(targetUser);

        // 外部身份曾绑定旧账号 101
        ChannelUserIdentityPO prevByExt = new ChannelUserIdentityPO();
        prevByExt.setId(9L);
        prevByExt.setUserId(101L);
        prevByExt.setExternalUserId("ou_A");
        when(channelBindingManager.findActiveIdentity(any())).thenReturn(prevByExt);

        // 目标账号 202 同 scope 下也曾绑定旧外部身份 ou_OLD
        ChannelUserIdentityPO prevByUser = new ChannelUserIdentityPO();
        prevByUser.setId(11L);
        prevByUser.setUserId(202L);
        prevByUser.setExternalUserId("ou_OLD");
        when(channelBindingManager.findActiveIdentityByUserAndScope(eq(202L), any())).thenReturn(prevByUser);

        ChannelUserIdentityPO inserted = new ChannelUserIdentityPO();
        inserted.setId(12L);
        inserted.setUserId(202L);
        when(channelBindingManager.insertIdentity(any())).thenReturn(inserted);

        ChannelBindConsumeResultDTO result = service.bindByCode(ChannelBindByCodeParam.builder()
                .code("A7K9P2M4")
                .channelType(ChannelTypeEnum.FEISHU.getCode())
                .appId("cli_1")
                .identityScope(ChannelIdentityScopeEnum.UNIFIED.getCode())
                .externalGroupId("")
                .externalUserId("ou_A")
                .externalNickname("张三")
                .build());

        assertEquals(202L, result.userId());
        assertTrue(result.switchedFromPrevious());
        verify(channelBindingManager).deleteIdentity(9L);
        verify(channelBindingManager).deleteDmChatBinding("feishu", "cli_1", "ou_A");
        verify(channelBindingManager).deleteIdentity(11L);
        verify(channelBindingManager).deleteDmChatBinding("feishu", "cli_1", "ou_OLD");
        verify(channelBindingManager).insertIdentity(any());
    }

    @Test
    void shouldRejectInvalidOrExpiredBindCode() {
        WebAgentProperties props = new WebAgentProperties();
        ChannelBindServiceImpl service = new ChannelBindServiceImpl(
                channelBindingManager, userAccountManager, props, redisTemplateProvider);
        when(redisTemplateProvider.getIfAvailable()).thenReturn(redisTemplate);
        when(redisTemplate.execute(any(), anyList())).thenReturn(null);

        BusinessException ex = assertThrows(BusinessException.class, () -> service.bindByCode(
                ChannelBindByCodeParam.builder()
                        .code("B8M4N6Q2")
                        .channelType("qq_bot")
                        .appId("app1")
                        .identityScope("dm")
                        .externalGroupId("")
                        .externalUserId("u1")
                        .build()));
        assertEquals(ErrorCodeEnum.CHANNEL_BIND_CODE_INVALID.getCode(), ex.getCode());
    }
}
```

- [ ] **Step 2: 运行测试确认失败**

Run: `./mvnw.cmd test -Dtest=ChannelBindServiceImplTest`
Expected: FAIL

- [ ] **Step 3: 实现 `ChannelBindServiceImpl` 与 `ChannelBindController`**

- `generateBindCode(Long currentUserId)`：校验用户正常 → 使用 `SecureRandom` 从去易混字符集 `ABCDEFGHJKLMNPQRSTUVWXYZ23456789`（32 字符）生成 **8 位随机绑定码**（冲突最多重试 5 次），通过 `setIfAbsent(channel:bind:code:{code}, String.valueOf(currentUserId), TTL)` 写入 Redis，返回 `ChannelBindCodeVO(code, ttlSeconds, "/bind " + code)`；
- `bindByCode(ChannelBindByCodeParam param)`（`@Transactional(rollbackFor = Exception.class)`）：
  1. 先查 `channel:bind:fail:{channel}:{externalUserId}` 试错冷却计数，超过 `bindMaxFailAttempts`（默认 5 次）直接抛 `TOO_MANY_REQUESTS`（冷却 10 分钟防群内爆破）；
  2. 标准化 `code.trim().toUpperCase(Locale.ROOT)` 校验 8 位白名单字符格式，不合法累加失败计数并抛 `CHANNEL_BIND_CODE_INVALID`；
  3. 通过 Lua `GET + DEL` 脚本原子消费 `channel:bind:code:{code}` 得到 `targetUserId`（为空累加失败计数并抛 `CHANNEL_BIND_CODE_INVALID`）；消费成功后清理失败计数键；
  3. 查 `userAccountManager.findActiveUserById(targetUserId)`；
  4. 查询 `prevByExt = findActiveIdentity(...)`：
     - 若 `prevByExt != null && Objects.equals(prevByExt.getUserId(), targetUserId)` → 幂等刷新昵称/`lastActiveAt` 返回 `switchedFromPrevious = false`；
     - 若 `prevByExt != null`（旧绑其他账号）→ 逻辑删 `prevByExt.getId()` + `deleteDmChatBinding(channel, appId, externalUserId)`，`switchedFromPrevious = true`；
  5. 查询 `prevByUser = findActiveIdentityByUserAndScope(targetUserId, ...)`：
     - 若 `prevByUser != null`（该用户同 scope 曾绑其他外部账号）→ 逻辑删 `prevByUser.getId()` + `deleteDmChatBinding(channel, appId, prevByUser.getExternalUserId())`；
  6. 插入新 `channel_user_identity` 记录（捕获 `DuplicateKeyException` 转友好异常），返回 `ChannelBindConsumeResultDTO(targetUserId, user.getNickname(), switchedFromPrevious)`；
- `listUserBindings(Long currentUserId)` / `unbindChannel(Long currentUserId, Long bindingId)`：校验归属 → 逻辑删 → 删除对应外部身份的 DM 会话指针（**绝不检查 `OAUTH_UNBIND_LOCKOUT`**）；
- `ChannelBindController`（`@RequestMapping("/api/channels")`，全接口走 JWT 拦截器）：
  - `POST /api/channels/bind-code`
  - `GET /api/channels/bindings`
  - `POST /api/channels/bindings/{id}/unbind`

- [ ] **Step 4: 运行测试确认通过并提交**

Run: `./mvnw.cmd test -Dtest=ChannelBindServiceImplTest`
Expected: PASS

```bash
git add src/main/java/com/mcc/webagent/model/ src/main/java/com/mcc/webagent/service/ChannelBindService.java src/main/java/com/mcc/webagent/service/impl/ChannelBindServiceImpl.java src/main/java/com/mcc/webagent/controller/ChannelBindController.java src/test/java/com/mcc/webagent/service/impl/ChannelBindServiceImplTest.java
git commit -m "feat(channel): implement unified reverse /bind code and unbind service"
```

---

### Task 5: 飞书官方长连接入站网关（`FeishuWsGateway`）与出站策略（`FeishuBotHttpClient` + `FeishuChannelStrategy`）

**Files:**
- Modify: `src/main/java/com/mcc/webagent/config/AsyncConfig.java`（新增有界 `channelExecutor` 与 `channelHeartbeatScheduler`）
- Create: `src/main/java/com/mcc/webagent/model/dto/ChannelInboundMessageDTO.java`
- Create: `src/main/java/com/mcc/webagent/model/dto/ChannelOutboundReplyDTO.java`
- Create: `src/main/java/com/mcc/webagent/model/param/FeishuSendMessageParam.java`
- Create: `src/main/java/com/mcc/webagent/model/param/FeishuUploadFileParam.java`
- Create: `src/main/java/com/mcc/webagent/rpc/http/FeishuBotHttpClient.java`
- Create: `src/main/java/com/mcc/webagent/strategy/channel/ChannelAdapterStrategy.java`
- Create: `src/main/java/com/mcc/webagent/strategy/channel/ChannelAdapterExecutor.java`
- Create: `src/main/java/com/mcc/webagent/strategy/channel/FeishuChannelStrategy.java`
- Create: `src/main/java/com/mcc/webagent/channel/gateway/FeishuWsGateway.java`
- Test: `src/test/java/com/mcc/webagent/channel/gateway/FeishuWsGatewayTest.java`

- [ ] **Step 1: 编写失败单测覆盖飞书私聊文本解析、群聊 `@` 精准清洗（移除机器人占位并保留 `@其他成员`）、非文本消息友好提示与机器人自回环过滤**

```java
// src/test/java/com/mcc/webagent/channel/gateway/FeishuWsGatewayTest.java
package com.mcc.webagent.channel.gateway;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mcc.webagent.common.enums.ChannelChatScopeEnum;
import com.mcc.webagent.common.enums.ChannelTypeEnum;
import com.mcc.webagent.model.dto.ChannelInboundMessageDTO;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

class FeishuWsGatewayTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void shouldCleanBotMentionAndPreserveOtherHumanMentionNames() {
        List<FeishuWsGateway.MentionMeta> mentions = List.of(
                new FeishuWsGateway.MentionMeta("@_user_1", "ou_bot", "Epsilon", true),
                new FeishuWsGateway.MentionMeta("@_user_2", "ou_alice", "Alice", false));
        String cleaned = FeishuWsGateway.cleanGroupText(
                "@_user_1 帮 @_user_2 总结这份会议纪要", mentions);
        assertEquals("帮 @Alice 总结这份会议纪要", cleaned);
    }

    @Test
    void shouldParseTextPayloadAndFlagUnsupportedNonTextMessage() {
        Optional<ChannelInboundMessageDTO> textMsg = FeishuWsGateway.buildInboundFromEventFields(
                objectMapper, "cli_abc", "evt_1", "user", "ou_123", "on_999",
                "om_888", "oc_grp1", "group", "text",
                "{\"text\":\"@_user_1 /ppt 季度复盘\"}",
                List.of(new FeishuWsGateway.MentionMeta("@_user_1", "ou_bot", "Epsilon", true)));

        assertTrue(textMsg.isPresent());
        assertEquals(ChannelTypeEnum.FEISHU, textMsg.get().getChannelType());
        assertEquals(ChannelChatScopeEnum.GROUP, textMsg.get().getChatScope());
        assertEquals("/ppt 季度复盘", textMsg.get().getTextContent());
        assertFalse(textMsg.get().isUnsupportedMessageType());

        // 过滤机器人自身发出的消息防回环
        Optional<ChannelInboundMessageDTO> botSelf = FeishuWsGateway.buildInboundFromEventFields(
                objectMapper, "cli_abc", "evt_2", "app", "ou_bot", null,
                "om_889", "oc_grp1", "group", "text", "{\"text\":\"hi\"}", List.of());
        assertTrue(botSelf.isEmpty());
    }
}
```

- [ ] **Step 2: 运行测试确认失败**

Run: `./mvnw.cmd test -Dtest=FeishuWsGatewayTest`
Expected: FAIL

- [ ] **Step 3: 实现 `FeishuBotHttpClient`、`ChannelAdapterStrategy`/`Executor`、`FeishuChannelStrategy` 与 `FeishuWsGateway`**

1. **`ChannelAdapterStrategy` 接口**（预留 `TELEGRAM` 扩展位，零侵入接入）：
   - `ChannelTypeEnum channelType()`
   - `boolean isEnabled()`
   - `String appId()`
   - `String sendTextReply(ChannelOutboundReplyDTO reply)`
   - `void sendFileReply(ChannelOutboundReplyDTO reply, String filename, byte[] fileBytes, String publicSignedUrl, String contentType)`（飞书使用 `fileBytes` 上传拿 `file_key` 发文件；QQ 优先使用 `publicSignedUrl` 发富媒体 `url`，本地非 HTTPS 降级 `fileBytes` Base64）
2. **`FeishuBotHttpClient`**（纯出站防腐层，位于 `rpc/http/`，封装官方 `com.lark.oapi.Client` 或 `externalHttpClient`）：
   - `sendReply(FeishuSendMessageParam)`：优先使用 `replyMessage` 挂在 `replyToMessageId` 下；无 `replyToMessageId` 时使用 `createMessage(receive_id_type=chat_id)`；
   - `uploadAndSendFile(FeishuUploadFileParam)`：调用飞书 `im/v1/files`（`file_type=stream`）拿到 `file_key` 后发 `msg_type=file`。
3. **`FeishuWsGateway`**（位于 `channel/gateway/`，实现 `SmartLifecycle`）：
   - 仅当 `properties.getChannel().getFeishu().isEnabled()` 且 `appId`/`appSecret` 非空时启动；
   - 在独立命名的单线程 `ExecutorService`（**daemon 线程**）中异步调用 `com.lark.oapi.ws.Client#start()`（避免阻塞 Spring Boot 启动主线程）；
   - `stop()` 置 `running = false`，调用 `wsClient.close()` 并 `shutdownNow()` 外层执行线程（同时在 `src/test/resources/application-test.yaml` 显式配置 `webagent.channel.feishu.enabled=false` 与 `qq-bot.enabled=false`，避免 SDK 2.8.x 内部非守护线程影响单测退出）；
   - 订阅 `onP2MessageReceiveV1`：
     - 过滤 `senderType != "user"`；
     - 启动时可选缓存一次机器人自身 `open_id`（调 `GET /bot/v3/info`），用于群聊精准判断 `mentions` 中是否包含机器人自身（单聊不校验 `mentions`）；
     - 剥离机器人占位 `@_user_k`，保留/还原其他成员 `@name`；
     - 若 `message_type != "text"`，设置 `unsupportedMessageType = true`，交由 `ChannelIngressServiceImpl` 礼貌回复「当前暂仅支持文字消息」；
     - 全部业务处理异步派发给 `channelExecutor`，不阻塞长连接收帧线程。

- [ ] **Step 4: 运行测试确认通过并提交**

Run: `./mvnw.cmd test -Dtest=FeishuWsGatewayTest`
Expected: PASS

```bash
git add src/main/java/com/mcc/webagent/config/AsyncConfig.java src/main/java/com/mcc/webagent/model/ src/main/java/com/mcc/webagent/rpc/http/FeishuBotHttpClient.java src/main/java/com/mcc/webagent/strategy/channel/ src/main/java/com/mcc/webagent/channel/gateway/FeishuWsGateway.java src/test/java/com/mcc/webagent/channel/gateway/FeishuWsGatewayTest.java
git commit -m "feat(channel): implement Feishu official WS long-connection gateway and outbound ACL"
```

---

### Task 6: QQ Bot 出站防腐层（`QqBotHttpClient`）+ WebSocket 入站网关（`QqBotGatewayClient`）+ 策略（`QqBotChannelStrategy`）

**Files:**
- Modify: `src/main/java/com/mcc/webagent/config/ExternalHttpClientConfig.java`（注册共享 `externalOkHttpClient` Bean 供 QQ WebSocket 使用）
- Create: `src/main/java/com/mcc/webagent/model/param/QqSendMessageParam.java`
- Create: `src/main/java/com/mcc/webagent/model/param/QqUploadMediaParam.java`
- Create: `src/main/java/com/mcc/webagent/rpc/http/QqBotHttpClient.java`
- Create: `src/main/java/com/mcc/webagent/channel/gateway/QqBotGatewayClient.java`
- Create: `src/main/java/com/mcc/webagent/strategy/channel/QqBotChannelStrategy.java`
- Test: `src/test/java/com/mcc/webagent/channel/gateway/QqBotGatewayClientTest.java`

- [ ] **Step 1: 编写失败单测覆盖 `OP 2 Identify`（`QQBot` 前缀与 `intents = 1 << 25`）、`C2C_MESSAGE_CREATE`（`user_openid`）与 `GROUP_AT_MESSAGE_CREATE`（`member_openid` + 可选 `member_nickname`/`username`）解析**

```java
// src/test/java/com/mcc/webagent/channel/gateway/QqBotGatewayClientTest.java
package com.mcc.webagent.channel.gateway;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mcc.webagent.common.enums.ChannelChatScopeEnum;
import com.mcc.webagent.common.enums.ChannelTypeEnum;
import com.mcc.webagent.model.dto.ChannelInboundMessageDTO;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

class QqBotGatewayClientTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void shouldBuildIdentifyPayloadWithQqBotPrefixAndGroupAndC2cIntent() throws Exception {
        String payload = QqBotGatewayClient.buildIdentifyJson(objectMapper, "tok-abc");
        JsonNode root = objectMapper.readTree(payload);
        assertEquals(2, root.path("op").asInt());
        assertEquals("QQBot tok-abc", root.path("d").path("token").asText());
        assertEquals(1 << 25, root.path("d").path("intents").asInt());
    }

    @Test
    void shouldParseC2cAndGroupAtPayloadsWithOptionalNickname() throws Exception {
        String c2cJson = """
                {
                  "op": 0, "s": 12, "t": "C2C_MESSAGE_CREATE",
                  "d": {
                    "id": "msg_c2c_1",
                    "content": " /web 做一个咖啡店官网 ",
                    "author": { "user_openid": "u_openid_1", "union_openid": "un_1" }
                  }
                }
                """;
        Optional<ChannelInboundMessageDTO> c2c = QqBotGatewayClient.parseDispatchEvent(objectMapper, "app_qq", c2cJson);
        assertTrue(c2c.isPresent());
        assertEquals(ChannelTypeEnum.QQ_BOT, c2c.get().getChannelType());
        assertEquals(ChannelChatScopeEnum.DM, c2c.get().getChatScope());
        assertEquals("u_openid_1", c2c.get().getExternalUserId());
        assertEquals("", c2c.get().getExternalGroupId());
        assertEquals("/web 做一个咖啡店官网", c2c.get().getTextContent());

        String groupJson = """
                {
                  "op": 0, "s": 13, "t": "GROUP_AT_MESSAGE_CREATE",
                  "d": {
                    "id": "msg_grp_1",
                    "group_openid": "grp_openid_9",
                    "content": " /ppt 季度复盘",
                    "author": { "member_openid": "m_openid_9", "member_nickname": "产品小王" }
                  }
                }
                """;
        Optional<ChannelInboundMessageDTO> grp = QqBotGatewayClient.parseDispatchEvent(objectMapper, "app_qq", groupJson);
        assertTrue(grp.isPresent());
        assertEquals(ChannelChatScopeEnum.GROUP, grp.get().getChatScope());
        assertEquals("m_openid_9", grp.get().getExternalUserId());
        assertEquals("grp_openid_9", grp.get().getExternalGroupId());
        assertEquals("产品小王", grp.get().getExternalNickname());
        assertEquals("/ppt 季度复盘", grp.get().getTextContent());
    }
}
```

- [ ] **Step 2: 运行测试确认失败**

Run: `./mvnw.cmd test -Dtest=QqBotGatewayClientTest`
Expected: FAIL

- [ ] **Step 3: 实现 `QqBotHttpClient`、`QqBotGatewayClient` 与 `QqBotChannelStrategy`**

1. **`QqBotHttpClient`**（纯出站防腐层，位于 `rpc/http/`，复用 `@Qualifier("externalHttpClient")` & `@Qualifier("jackson2ObjectMapper")`）：
   - `getAppAccessToken()`：查 Redis `channel:token:qq_bot:{appId}`，未命中则 `POST https://bots.qq.com/app/getAppAccessToken` 按 `(expires_in - 120)` 秒缓存；
   - `getGatewayUrl()`：`GET {apiBaseUrl}/gateway`，请求头**严格使用** `Authorization: QQBot <access_token>`；
   - `nextMsgSeq(String msgId)`：通过 Redis `INCR channel:qq:msgseq:{msgId}`（首次设 TTL 3600s；无 Redis 时降级本地原子计数）递增序号，防止同 `msg_id` 重复 `msg_seq=1` 被 QQ 去重吞掉（单 `msg_id` 被动回复上限单聊 4 次 / 群聊 5 次，尽量合并正文与链接到 1 条回复中，再附 1 条富媒体文件）；
   - `sendC2cMessage` / `sendGroupMessage`：`POST /v2/users/{openid}/messages` / `POST /v2/groups/{groupOpenid}/messages`；
   - `uploadAndSendFile(QqUploadMediaParam)`：`POST /v2/{users|groups}/{targetId}/files`（`file_type=4`、`file_name=filename`、`srv_send_msg=false`），**当 `publicSignedUrl` 为公网 `https://` 地址时优先传 `url`（路径带 `.pptx` 后缀，零 JVM 堆内存 Base64 膨胀）**，仅本地开发态降级 `file_data` Base64；拿到 `file_info` 后再发 `msg_type=7` 富媒体消息。
2. **`QqBotGatewayClient`**（位于 `channel/gateway/`，与 `FeishuWsGateway` 同级，实现 `SmartLifecycle`）：
   - `OP 10 Hello` → `channelHeartbeatScheduler` 定时 `OP 1 Heartbeat` + `OP 2 Identify` / `OP 6 Resume`；
   - `OP 0 Dispatch` → 保存 `lastSeq` 与 `sessionId`；`C2C_MESSAGE_CREATE` / `GROUP_AT_MESSAGE_CREATE` 解析（含提取可选 `author.member_nickname` / `author.username`）后异步提交至 `channelExecutor` 调用 `ChannelIngressService.handleInbound(msg)`；
   - `OP 7 Reconnect` / `OP 9 Invalid Session` / `onFailure` / `onClosed` → 清理心跳并指数退避（2s → 4s → 8s → 最大 30s）重连；`stop()` 优雅关闭。
3. **`QqBotChannelStrategy`**：薄策略按 `chatScope` 委托 `QqBotHttpClient`。

- [ ] **Step 4: 运行测试确认通过并提交**

Run: `./mvnw.cmd test -Dtest=QqBotGatewayClientTest`
Expected: PASS

```bash
git add src/main/java/com/mcc/webagent/config/ExternalHttpClientConfig.java src/main/java/com/mcc/webagent/model/param/Qq*.java src/main/java/com/mcc/webagent/rpc/http/QqBotHttpClient.java src/main/java/com/mcc/webagent/channel/gateway/QqBotGatewayClient.java src/main/java/com/mcc/webagent/strategy/channel/QqBotChannelStrategy.java src/test/java/com/mcc/webagent/channel/gateway/QqBotGatewayClientTest.java
git commit -m "feat(channel): implement QQ Bot OpenAPI v2 ACL, WS gateway and strategy"
```

---

### Task 7: 确定性指令路由（`ChannelCommandRouter`）、3 级 `speakerLabel` 解析与权威 PPT 大纲格式化

**Files:**
- Create: `src/main/java/com/mcc/webagent/channel/router/ChannelCommandDecision.java`
- Create: `src/main/java/com/mcc/webagent/channel/router/ChannelCommandRouter.java`
- Create: `src/main/java/com/mcc/webagent/channel/util/GroupSpeakerLabelUtils.java`
- Create: `src/main/java/com/mcc/webagent/channel/util/PptOutlineFormatter.java`
- Modify: `src/main/java/com/mcc/webagent/agent/tool/PptAgentToolFactory.java`（在 `generate_ppt_outline` 返回值中附带精简大纲每页标题与要点，杜绝多轮修改幻觉）
- Modify: `src/main/java/com/mcc/webagent/agent/mode/PptModeHandler.java`（非 Web 渠道注入简洁 `<im_channel_hint>`）
- Test: `src/test/java/com/mcc/webagent/channel/router/ChannelCommandRouterTest.java`
- Test: `src/test/java/com/mcc/webagent/channel/util/GroupSpeakerLabelAndOutlineFormatterTest.java`

- [ ] **Step 1: 编写失败单测覆盖固定指令解析、PPT `OUTLINE_DRAFT` 粘性确认、3 级 `speakerLabel` 降级与防注入清洗、权威大纲格式化**

```java
// src/test/java/com/mcc/webagent/channel/router/ChannelCommandRouterTest.java
package com.mcc.webagent.channel.router;

import com.mcc.webagent.common.enums.*;
import com.mcc.webagent.model.dto.ConversationDTO;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ChannelCommandRouterTest {

    private final ChannelCommandRouter router = new ChannelCommandRouter();

    @Test
    void shouldParseExplicitCommandsAndPptOutlineConfirmation() {
        var bind = router.route("/bind 482910", null, null, null);
        assertEquals(ChannelCommandActionEnum.BIND, bind.action());
        assertEquals("482910", bind.argument());

        var ppt = router.route("/ppt 2026 年度产品复盘", null, null, null);
        assertEquals(ChannelCommandActionEnum.START_PPT, ppt.action());
        assertEquals("2026 年度产品复盘", ppt.argument());

        var web = router.route("/web 做一个咖啡店官网", null, null, null);
        assertEquals(ChannelCommandActionEnum.START_WEB_APP, web.action());
        assertEquals("做一个咖啡店官网", web.argument());

        ConversationDTO pptConv = new ConversationDTO();
        pptConv.setId(55L);
        pptConv.setMode(AgentModeEnum.PPT.getCode());
        var confirm = router.route("可以，按这个大纲生成吧", pptConv,
                PptStageEnum.OUTLINE.getCode(), PptDeckStatusEnum.OUTLINE_DRAFT.getCode());
        assertEquals(ChannelCommandActionEnum.CONTINUE_PPT_OUTLINE, confirm.action());

        var reset = router.route("/new", pptConv, PptStageEnum.OUTLINE.getCode(), PptDeckStatusEnum.OUTLINE_DRAFT.getCode());
        assertEquals(ChannelCommandActionEnum.NEW_CHAT, reset.action());
    }
}
```

```java
// src/test/java/com/mcc/webagent/channel/util/GroupSpeakerLabelAndOutlineFormatterTest.java
package com.mcc.webagent.channel.util;

import com.mcc.webagent.model.dto.PptOutlineDTO;
import com.mcc.webagent.model.po.PptDeckPO;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class GroupSpeakerLabelAndOutlineFormatterTest {

    @Test
    void shouldResolve3TierSpeakerLabelAndSanitizeInjectionChars() {
        // Tier 1: 已绑定 Epsilon 用户昵称优先，并清洗特殊符号防注入
        assertEquals("张三system",
                GroupSpeakerLabelUtils.resolve("张三\n[system]", "QQ名", "qq_bot", "g1", "m1"));
        // Tier 2: 未绑定时用事件体昵称
        assertEquals("产品小王",
                GroupSpeakerLabelUtils.resolve(null, "产品小王", "qq_bot", "g1", "m1"));
        // Tier 3: 均为空时用稳定短匿名代号
        String anon1 = GroupSpeakerLabelUtils.resolve(null, "", "feishu", "oc_1", "ou_abc");
        String anon2 = GroupSpeakerLabelUtils.resolve(null, null, "feishu", "oc_1", "ou_abc");
        String anonOther = GroupSpeakerLabelUtils.resolve(null, null, "feishu", "oc_1", "ou_xyz");
        assertTrue(anon1.startsWith("群友#") && anon1.length() == 7);
        assertEquals(anon1, anon2);
        assertNotEquals(anon1, anonOther);
    }

    @Test
    void shouldFormatAuthoritativeOutlineFromPptDeck() {
        PptOutlineDTO.SlideOutlineItem s1 = new PptOutlineDTO.SlideOutlineItem();
        s1.setPageIndex(1);
        s1.setTitle("封面：年度复盘");
        s1.setKeyPoints(List.of("核心增长 120%", "覆盖 5 大区域"));

        PptOutlineDTO outline = new PptOutlineDTO();
        outline.setTitle("年度复盘");
        outline.setSlides(List.of(s1));

        PptDeckPO deck = new PptDeckPO();
        deck.setTitle("年度复盘");
        deck.setOutlineJson(outline);

        String formatted = PptOutlineFormatter.formatForIm(deck);
        assertTrue(formatted.contains("年度复盘"));
        assertTrue(formatted.contains("1. 封面：年度复盘"));
        assertTrue(formatted.contains("核心增长 120%"));
        assertTrue(formatted.contains("确认"));
    }
}
```

- [ ] **Step 2: 运行测试确认失败**

Run: `./mvnw.cmd test -Dtest=ChannelCommandRouterTest,GroupSpeakerLabelAndOutlineFormatterTest`
Expected: FAIL

- [ ] **Step 3: 实现确定性路由、3 级 `speakerLabel` 工具、大纲格式化器与 `PptAgentToolFactory` 增强**

1. **`ChannelCommandRouter`**（纯 Java 确定性，0ms 零额外 LLM 调用）：
   - `/bind <code...>` → `BIND`；
   - `/help` / `帮助` → `HELP`；
   - `/new` / `新对话` / `开启新话题` → `NEW_CHAT`；
   - `/ppt`（带或不带参数）→ `START_PPT`（无主题时提示示例 `/ppt 2026 年度工作总结`）；
   - `/web`（带或不带参数）→ `START_WEB_APP`（无需求时提示示例 `/web 做一个极简咖啡店官网`）；
   - 当前活跃会话为 `PPT` 且处于 `OUTLINE / OUTLINE_DRAFT` → 匹配确认词或改大纲词返回 `CONTINUE_PPT_OUTLINE`；
   - 其他 → `CONTINUE_CURRENT`。
2. **`GroupSpeakerLabelUtils`**：
   - Tier 1：`boundUserNickname` 非空 → 清洗返回；
   - Tier 2：`externalNickname` 非空 → 清洗返回；
   - Tier 3：`群友#` + `SHA-256(channel + ":" + groupId + ":" + externalUserId)` 前 4 位小写 hex；
   - 清洗规则：移除 `\r \n \t [ ] < >`，合并多余空白，截断 ≤ 20 字符。
3. **`PptAgentToolFactory` & `PptOutlineFormatter` & `PptModeHandler`**：
   - `PptAgentToolFactory.toCompactResultJson` 在 `action == generate_ppt_outline` 时把 `outline` 的精简页数组 `[{pageIndex, title, keyPoints}]` 一并写入返回 JSON（让模型在后续多轮修改大纲时看得见真实大纲）；
   - `PptOutlineFormatter.formatForIm(PptDeckPO deck)` 直接从权威 `ppt_deck.outline_json` 格式化可读大纲并附确认/修改引导文案（长度超限时优雅截断每页要点）；
   - `PptModeHandler` 当 `ctx.sourceChannel() != ChannelTypeEnum.WEB` 时前置注入 `<im_channel_hint>当前用户在 IM 聊天框交互：生成大纲后请简要总结即可（系统会自动展示完整大纲明细），未收到用户明确确认前不要自动调用 generate_ppt_deck。</im_channel_hint>`。

- [ ] **Step 4: 运行测试确认通过并提交**

Run: `./mvnw.cmd test -Dtest=ChannelCommandRouterTest,GroupSpeakerLabelAndOutlineFormatterTest`
Expected: PASS

```bash
git add src/main/java/com/mcc/webagent/channel/ src/main/java/com/mcc/webagent/agent/tool/PptAgentToolFactory.java src/main/java/com/mcc/webagent/agent/mode/PptModeHandler.java src/test/java/com/mcc/webagent/channel/
git commit -m "feat(channel): add deterministic command router, 3-tier group speaker label and authoritative PPT outline formatter"
```

---

### Task 8: `TurnServiceImpl` 内部异步回调（精确本轮产物判定）+ `ChannelIngressServiceImpl` 全链路编排

**Files:**
- Create: `src/main/java/com/mcc/webagent/agent/event/TurnCompletionResult.java`
- Create: `src/main/java/com/mcc/webagent/agent/event/TurnCompletionCallback.java`
- Create: `src/main/java/com/mcc/webagent/model/param/InternalSubmitTurnParam.java`
- Modify: `src/main/java/com/mcc/webagent/manager/TurnPersistenceManager.java`（支持可选 `sender` 元数据块与不污染自动标题）
- Modify: `src/main/java/com/mcc/webagent/service/TurnService.java`
- Modify: `src/main/java/com/mcc/webagent/service/impl/TurnServiceImpl.java`
- Create: `src/main/java/com/mcc/webagent/service/ChannelIngressService.java`
- Create: `src/main/java/com/mcc/webagent/service/impl/ChannelIngressServiceImpl.java`
- Test: `src/test/java/com/mcc/webagent/service/impl/ChannelIngressServiceImplTest.java`

- [ ] **Step 1: 编写失败单测覆盖 6 条核心端到端业务流**
  1. DM 未绑定用户发普通消息 → 引导去个人中心获取 6 位 `/bind` 码，不调 `turnService`；
  2. `/bind 482910` 指令（私聊/群聊）→ 调 `channelBindService.bindByCode` 并直接被动回复绑定/换绑成功；
  3. 群聊未绑定用户 `@Bot` 闲聊 → 使用 `groupBotUserId`、`agent_user_key = "group:qq_bot:grp9"`、`disableLongTermMemory = true`、注入 3 级 `speakerLabel` 前缀 `[发言人: 群友#xxxx] `；
  4. 群聊未绑定用户发 `/ppt` 或在 `OUTLINE_DRAFT` 喊「确认」→ 拦截提示先 `/bind`；已绑定用户发 `/ppt` → 使用 `groupBotUserId` 执行，大纲阶段由 `PptOutlineFormatter` 回推权威大纲，终态 `READY` 时直传 `.pptx` + HMAC 直链且**不发 `/c/{convId}`**；
  5. 群聊发 `/web` → 礼貌拒绝并引导去私聊或 Web 工作台；DM 已绑定用户发 `/web` → 异步构建后仅回推摘要 + `/c/{convId}`（**不调用 `publishService.publish`**）；
  6. Web 端已软删活跃会话（`findOwnedConversation` 抛 404）→ 自动清理悬挂指针并重建新会话，不卡死。

- [ ] **Step 2: 运行测试确认失败**

Run: `./mvnw.cmd test -Dtest=ChannelIngressServiceImplTest`
Expected: FAIL

- [ ] **Step 3: 实现 `TurnServiceImpl.submitInternalTurn` 与 `ChannelIngressServiceImpl`**

1. **`TurnServiceImpl`**：
   - 新增 `submitInternalTurn(InternalSubmitTurnParam param)`，共用 `launchTurn`（校验 `uk_turn_active`，写 `chat_turn` 与 `chat_message`，推 Redis Stream，Web 端访问同源可见；`agentUserKey` 与 `disableLongTermMemory` 全部由 `convDTO` 自动推导，仅额外透传 `promptPrefix` 与 `completionCallback`）；
   - 在 `finalizeTurn(...)` 终态落库后，**仅扫描本轮 `blocks`** 提取：
     - `assistantText`（所有 `type == text` 块拼接）；
     - `builtSiteIdInTurn` / `builtSiteVersionInTurn`（仅当本轮 `blocks` 含 `type == artifact && kind == web_app && status == ready`）；
     - `pptArtifactIdInTurn` / `pptStageInTurn`（仅当本轮 `blocks` 含 `type == artifact && kind == ppt`，严格区分 `stage == outline` 与 `status == ready`，确保后续纯文字追问不会重复发送 `.pptx`！）；
   - 安全调用 `completionCallback.onComplete(result)`（吞掉并记录回调异常，不影响 Turn 终态）。

2. **`ChannelIngressServiceImpl`**：
   - **Step A 幂等去重**：`SETNX channel:dedup:{channel}:{eventId} 1 EX 86400`，重复事件直接丢弃；
   - **Step B 非文本降级**：若 `inbound.isUnsupportedMessageType()` 直接回复「当前暂仅支持文字消息，请直接发送文字或指令（回复 `/help` 查看帮助）」；
   - **Step C 按聊天窗口短粒度串行锁**：抢占 `channel:chat:lock:{channel}:{appId}:{scope}:{chatId}`（TTL 30s，Lua 原子释放），锁保护「解析指令 → 查/建/自愈会话 → `submitInternalTurn` → 更新指针」全临界区（不包含异步 Turn 执行本身），杜绝同窗口并发连发竞态；
   - **Step D 优先处理 `/bind` 与 `/help`**：
     - `/bind <code>` → 调 `channelBindService.bindByCode(...)`，成功直接被动回复绑定/换绑结果；失败（无效/过期）直接回复友好引导；
     - `/help` → 返回当前场景（DM 或 Group）可用指令清单；
   - **Step E 身份解析与权限/频控门禁**：
     - DM：未绑定直接引导 `/bind`；已绑定 `ownerUserId = boundUserId`、`agentUserKey = String.valueOf(boundUserId)`；
     - Group：校验 `properties.getChannel().getGroupBotUserId() != null` 且通过 `userAccountManager.findActiveUserById(groupBotUserId)` 确认系统群服务号有效（未配或失效记 error 日志并友好降级，避免外键 SQL 异常）；
       - 若指令为 `START_WEB_APP` → 回复「群聊暂不支持直接构建网页应用，请私聊我发送 `/web <需求>` 或访问 `{publicBaseUrl}` 使用完整可视化工作台」；
       - 解析发送者绑定态 `boundIdentity = channelBindingManager.findActiveIdentityForGroup(...)`；
       - **【P1 强制按目标会话模式判权】**：不仅 `START_PPT` / `CONTINUE_PPT_OUTLINE` 需校验 `boundIdentity != null`，当活跃会话 `activeConv != null && activeConv.mode == PPT` 时：
         - 若 `boundIdentity == null` 且处于 `OUTLINE_DRAFT` → 拦截提示「当前群正处于 PPT 大纲确认中，请先 `/bind` 参与协作，或由已绑定成员发 `/new` 切回普通对话」；
         - 若 `boundIdentity == null` 且已 `READY`（普通闲聊）→ 禁止落入 `PPT` 会话（杜绝未绑定成员驱动 `edit_ppt_slide`/`switch_ppt_theme`），在校验 `allowUnboundGroupChat` 与群小时聊天频控后自动新建群 `chat` 会话回复并更新指针；
         - 若 `boundIdentity != null` 且落入 `PPT` 会话 → 校验群小时 PPT 频控 `channel:group:ppt:{yyyyMMddHH}:{channel}:{groupId} <= groupHourlyPptLimit`；
       - 若为普通 `chat` → 若 `boundIdentity == null && !properties.getChannel().isAllowUnboundGroupChat()` 则拦截引导 `/bind`；校验群小时聊天频控 `channel:group:chat:{yyyyMMddHH}:{channel}:{groupId} <= groupHourlyChatLimit`；
       - 用 `GroupSpeakerLabelUtils.resolve(...)` 构造 `promptPrefix = "[发言人: " + speakerLabel + "] "`；
   - **Step F 活跃会话加载与 404 自愈 + 重任务即时占位 ACK**：
     - 读取 `channel_conversation_binding` 的 `active_conversation_id`；若 `conversationService.findOwnedConversation` 抛 `NOT_FOUND`（用户在 Web 删了会话），自动调用 `clearActiveConversation` 并按无活跃会话新建；
     - `/new` 直接清空活跃指针并回复「已开启新对话，请直接发送你的问题，或发送 `/ppt <主题>`」；
     - `/ppt <主题>` 新建 `PPT` 模式会话并更新活跃指针；`/web <需求>`（仅 DM）新建 `WEB_APP` 模式会话并更新活跃指针；
     - 当 `submitInternalTurn` 成功受理重任务（`WEB_APP` 构建或 `PPT` 大纲/整份生成）后，**立即通过 `adapterStrategy.sendTextReply` 秒回一条占位提示**（「已收到，正在为你处理中，完成后第一时间发给你…」占 `msg_seq=1`），避免长耗时静默导致用户连发撞上 `TURN_ACTIVE_CONFLICT`；
   - **Step G 异步回调交付**：
     - `ERROR` / `STOPPED` → 回复简洁错误或已停止提示；
     - `CHAT` → 回推 `assistantText`；
     - `WEB_APP`（仅 DM）→ 若 `builtSiteVersionInTurn != null`，回推摘要 + `工作台预览与发布：{publicBaseUrl}/c/{convId}`；否则仅回推 `assistantText`；
     - `PPT`：
       - 若 `pptStageInTurn == "outline"` → 查 `pptDeckManager.findByConversationId(convId)`，用 `PptOutlineFormatter.formatForIm(deck)` 确定性回推真实大纲（零幻觉）；
       - 若 `pptStageInTurn == "ready" && pptArtifactIdInTurn != null` → 生成带 `.pptx` 路径后缀的 HMAC 签名链接 `{publicBaseUrl}/api/artifacts/{id}/public-download/deck-{id}.pptx?exp=...&sig=...`；按渠道调用 `sendFileReply`（QQ 优先传签名 `url` + `file_name`，飞书读取流字节直传原文件并释放流），并附文本消息（DM 附签名直链 + `{publicBaseUrl}/c/{convId}`；Group **仅附签名直链，不发 `/c/{convId}`**）；
       - 若本轮未触发大纲或渲染 → 仅回推 `assistantText`；
     - 捕获 `TURN_ACTIVE_CONFLICT` 礼貌回复「当前任务仍在处理中，请稍候片刻」；若 QQ 被动回复因极长耗时超出平台 `msg_id` 窗口，捕获外部异常记 warn 日志不抛出。

- [ ] **Step 4: 运行测试并回归 `TurnService` 单测**

Run: `./mvnw.cmd test -Dtest=ChannelIngressServiceImplTest,TurnServiceCursorAndSandboxTest,TurnServiceEditLastTest`
Expected: PASS

```bash
git add src/main/java/com/mcc/webagent/agent/ src/main/java/com/mcc/webagent/manager/TurnPersistenceManager.java src/main/java/com/mcc/webagent/model/param/InternalSubmitTurnParam.java src/main/java/com/mcc/webagent/service/ src/test/java/com/mcc/webagent/service/impl/ChannelIngressServiceImplTest.java
git commit -m "feat(channel): orchestrate IM ingress, serial chat lock, 3-tier speaker label and PPT/WebApp delivery"
```

---

### Task 9: 前端轻量化闭环（个人中心 `/bind` 码生成与解绑 + 侧栏渠道徽标 + 切屏节流同步）与全量回归上线清单

**Files:**
- Create: `frontend/src/types/channel.ts`
- Create: `frontend/src/api/channel.ts`
- Modify: `frontend/src/components/ProfileDialog.vue`
- Modify: `frontend/src/types/conversation.ts`
- Modify: `frontend/src/components/Sidebar.vue`
- Modify: `frontend/src/views/WorkspaceView.vue`
- Modify: `docs/agent-architecture.md`
- Modify: `docs/README.md`
- Test: `frontend/src/components/__tests__/ProfileDialogChannelBind.spec.ts`

- [ ] **Step 1: 编写失败的 `ProfileDialogChannelBind.spec.ts` 单测（覆盖个人中心生成 6 位 `/bind` 码、一键复制与渠道解绑）**

```ts
// frontend/src/components/__tests__/ProfileDialogChannelBind.spec.ts
import { flushPromises, mount } from '@vue/test-utils';
import { createPinia, setActivePinia } from 'pinia';
import { describe, expect, it, vi } from 'vitest';
import * as channelApi from '@/api/channel';
import ProfileDialog from '@/components/ProfileDialog.vue';
import { useAuthStore } from '@/stores/auth';

vi.mock('@/api/channel', () => ({
  generateChannelBindCode: vi.fn(),
  listChannelBindings: vi.fn(),
  unbindChannel: vi.fn(),
}));

describe('ProfileDialog IM channel bindings', () => {
  it('generates 6-digit reverse bind code and lists/unbinds IM channels in security tab', async () => {
    setActivePinia(createPinia());
    const authStore = useAuthStore();
    authStore.setUser({
      id: 1,
      email: 'alice@example.com',
      emailVerified: true,
      nickname: 'Alice',
      hasPassword: true,
      roles: ['USER'],
      oauthBindings: [],
    });

    vi.mocked(channelApi.listChannelBindings).mockResolvedValue([
      {
        id: 10,
        channelType: 'feishu',
        identityScope: 'unified',
        externalNickname: 'Alice(飞书)',
        createdAt: '2026-12-05T16:00:00Z',
      },
    ]);
    vi.mocked(channelApi.generateChannelBindCode).mockResolvedValue({
      code: '482910',
      expiresInSeconds: 300,
      commandHint: '/bind 482910',
    });

    const wrapper = mount(ProfileDialog, {
      props: { open: true, initialTab: 'security' },
      global: { stubs: { Teleport: true } },
    });
    await flushPromises();

    expect(wrapper.text()).toContain('Alice(飞书)');
    await wrapper.find('[data-testid="generate-channel-bind-code-btn"]').trigger('click');
    await flushPromises();

    expect(channelApi.generateChannelBindCode).toHaveBeenCalledTimes(1);
    expect(wrapper.text()).toContain('/bind 482910');
  });
});
```

- [ ] **Step 2: 运行前端单测确认失败**

Run: `cd frontend && pnpm test src/components/__tests__/ProfileDialogChannelBind.spec.ts`
Expected: FAIL

- [ ] **Step 3: 实现前端 API、个人中心绑定码卡片、侧栏渠道徽标与切屏节流同步**

1. **`frontend/src/types/channel.ts` & `frontend/src/api/channel.ts`**：封装 `generateChannelBindCode()`、`listChannelBindings()`、`unbindChannel(bindingId)`；
2. **`frontend/src/components/ProfileDialog.vue`**：在「账号安全」Tab 底部新增 Section 4「IM 机器人绑定（飞书 / QQ）」：
   - 切入 `security` Tab 时拉取 `listChannelBindings()`；
   - 提供「生成 8 位绑定码」按钮（展示大号等宽 `/bind A7K9P2M4`、5 分钟倒计时、一键复制按钮，并提示“在飞书或 QQ 私聊/群聊发送该指令即可绑定或无缝换绑，无需重复注册”）；
   - 展示已绑定的飞书 / QQ 渠道列表（按 `identityScope` 明确区分展示「飞书」「QQ 私聊」「QQ 群聊」标签防困惑）与「解绑」确认按钮（独立于 OAuth 登录方式）。
3. **`frontend/src/types/conversation.ts` & `frontend/src/components/Sidebar.vue`**：扩展 `sourceChannel?: 'web' | 'feishu' | 'qq_bot' | 'telegram'`、`sourceScope?: 'dm' | 'group'`；对非 `web` 会话在标题旁展示紧凑小徽标（飞书 / QQ）。
4. **`frontend/src/views/WorkspaceView.vue`**：在 `handleVisibilityResume()`（`visibilitychange` 可见时，增加 15 秒节流冷却，**不绑定高频 `window.focus`** 防 iframe 重载抖动）：
   - 静默调用 `conversationStore.loadConversations()` 以同步手机端新建的 IM 会话；
   - 仅当当前打开会话的 `sourceChannel !== 'web'`、未在跑 SSE 且最新列表里该会话的 `lastMessageAt` 或 `messageCount` 发生变化时，才刷新 `conversationStore.selectConversation(activeId)`。

- [ ] **Step 4: 更新文档并执行全栈回归验证**

更新 `docs/agent-architecture.md` 与 `docs/README.md`，同步登记：
- 新增 2 表（`channel_user_identity`、`channel_conversation_binding`）及 `chat_conversation` 3 列；
- 新增配置段 `webagent.channel.*`（含 `group-bot-user-id`、`allow-unbound-group-chat`、`feishu.*`、`qq-bot.*`）；
- 新增接口：`/api/channels/bind-code`、`/api/channels/bindings`、`/api/channels/bindings/{id}/unbind`、`/api/artifacts/{id}/public-download`；
- **生产上线前手工清单**：
  1. 在 PostgreSQL 手工执行 `docs/schema.sql` 增量 SQL；
  2. 注册或预置一个专用的**系统群聊服务账号**（如 `group-bot@epsilon.beauty`），记下其 `users.id` 填入 `.env` 的 `WEBAGENT_CHANNEL_GROUP_BOT_USER_ID`；
  3. 在飞书开发者后台启用「使用长连接接收事件」，订阅 `im.message.receive_v1`，开通权限：`im:message`、`im:message:send_as_bot`、`im:message.p2p_msg:readonly`、`im:message.group_at_msg:readonly`、`im:resource`（**无需配置公网 Webhook URL，无需通讯录权限**）；
  4. 在 QQ 开放平台 `q.qq.com/qqbot/openclaw` 获取 `AppID` / `AppSecret`，配置服务器公网出口 IP 白名单与内测体验白名单；
  5. 注意当前两个出站长连接客户端依赖单实例部署（与现有 `docker-compose.prod.yml` 一致），未来多副本扩容前需为长连接增加单活选主锁。

Run: `./mvnw.cmd test`
Expected: 后端全量单测 PASS（0 failures / 0 errors）

Run: `cd frontend && pnpm run typecheck && pnpm test && pnpm run build`
Expected: 前端类型检查、单测与生产构建全部 PASS

```bash
git add frontend/src/ docs/agent-architecture.md docs/README.md
git commit -m "feat(channel): add profile reverse bind-code UI, sidebar badges and V1 channel docs"
```

---

## 五、架构自检与已闭环风险清单

- [x] **零 P0 安全漏洞**：群聊绝不下发个人绑定链接，全渠道统一反向 `/bind` 6 位码；飞书走官方长连接零公网 Webhook 暴露；HMAC 签名下载仅放行 `ppt_file && READY` 并使用域分离密钥。
- [x] **记忆隔离全路径无击穿**：`agentUserKey` 与 `disableLongTermMemory` 由 `ConversationDTO` 单一事实来源统一推导，覆盖 IM 与 Web 全部入口（`submitTurn` / `submitInternalTurn` / `editLastTurn` / `cloneConversation`）；群聊 `HarnessAgent` 同时禁用 `MemoryHooks` + `MemoryTools` + `WorkspaceContext` + `Transcript`。
- [x] **零并发竞态与沙箱冲突**：按 `external_chat_id` 加短粒度 Redis 串行锁；群聊使用独立系统服务账号且不开放群建站，不争抢管理员个人沙箱锁与侧栏。
- [x] **PPT 大纲零幻觉与精确产物交付**：`PptAgentToolFactory` 返回精简大纲明细 + `PptOutlineFormatter` 直读权威 `outline_json`；`TurnCompletionResult` 仅按本轮 `blocks` 判定是否触发大纲推送 / `.pptx` 直传 / WebApp 预览链接；群聊绝不向普通成员推送会 403 的 `/c/{convId}`。
- [x] **分层规约 100% 对齐**：`FeishuWsGateway` 与 `QqBotGatewayClient` 归入 `channel/gateway/` 入站层，杜绝 `rpc/http → service` 反向依赖；预留 `TELEGRAM` 扩展位。

---

## 六、开发参考链接与本地查阅索引

### 6.1 飞书开放平台（Task 5 & Task 8）

| 类别 | 名称与入口 | 查阅重点 |
| :--- | :--- | :--- |
| **控制台** | [飞书开发者后台](https://open.feishu.cn/app) | 开启机器人能力、事件订阅选择「**使用长连接接收事件**」、订阅 `im.message.receive_v1`、开通 `im:message` / `im:message:send_as_bot` / `im:message.p2p_msg:readonly` / `im:message.group_at_msg:readonly` / `im:resource` |
| **Java SDK** | [larksuite/oapi-sdk-java](https://github.com/larksuite/oapi-sdk-java) | 查阅 `com.lark.oapi.ws.Client` 长连接订阅 `onP2MessageReceiveV1`、`im/v1/messages/:id/reply` 与 `im/v1/files` 文件上传（注意 `wsClient.start()` 需放独立后台线程） |

### 6.2 QQ 开放平台机器人（Task 6 & Task 8）

| 类别 | 名称与入口 | 查阅重点 |
| :--- | :--- | :--- |
| **创建入口** | [QQ 开放平台 OpenClaw 入口](https://q.qq.com/qqbot/openclaw/login.html) / [QQ 开放平台控制台](https://q.qq.com/) | 获取 `AppID` / `AppSecret`、配置服务器公网出口 IP 白名单 |
| **官方 API v2 文档** | [QQ 机器人官方 API v2 文档](https://bot.q.qq.com/wiki/develop/api-v2/) | `getAppAccessToken`、`GET /gateway`（`Authorization: QQBot <token>`）、`intents = 1 << 25`、`C2C_MESSAGE_CREATE` / `GROUP_AT_MESSAGE_CREATE`、递增 `msg_seq`、富媒体 `file_type=4`（优先公网 `url`） |
| **官方参考实现** | [tencent-connect/qqbot-agent-sdk](https://github.com/tencent-connect/qqbot-agent-sdk) · [tencent-connect/openclaw-qqbot](https://github.com/tencent-connect/openclaw-qqbot) | 对照 WebSocket 心跳/Resume 重连与富媒体文件发送 |

### 6.3 本地项目代码样板索引

| 涉及任务 | 本地路径 | 查阅目的 |
| :--- | :--- | :--- |
| **规范与持久化** | `docs/agent-architecture.md` · `docs/schema.sql` · `model/po/UserOAuthIdentityPO.java` · `manager/UserAccountManager.java` | 分层红线、`@TableLogic` + 显式 `updatedAt` 更新写法 |
| **双键隔离与签名下载** | `agent/mode/HarnessAgentExecutor.java` · `service/impl/WebBuilderServiceImpl.java` · `manager/AgentStateManager.java` · `controller/ArtifactController.java` · `common/util/JwtUtils.java` | 参考 `disableMemoryHooks/Tools/WorkspaceContext/Transcript` 用法与二进制下载响应头 |
| **原子消费码** | `service/impl/OAuthServiceImpl.java` | 复用 `GET_AND_DELETE_STATE_SCRIPT` Lua 原子脚本 |
| **PPT 与 Turn 编排** | `agent/tool/PptAgentToolFactory.java` · `agent/mode/PptModeHandler.java` · `service/impl/TurnServiceImpl.java` · `manager/PptDeckManager.java` | 核对 `toCompactResultJson`、`finalizeTurn` 与 `ppt_deck.outline_json` 结构 |
| **前端接入** | `frontend/src/components/ProfileDialog.vue` · `frontend/src/components/Sidebar.vue` · `frontend/src/views/WorkspaceView.vue` | 参考「账号安全」Tab 卡片样式、侧栏徽标与 `visibilitychange` 恢复逻辑 |
