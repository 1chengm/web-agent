# Epsilon（web-agent）文档索引

> 当前代码版本：**`v0.10.6`**（2026-12-26）  
> 线上地址：`https://www.epsilon.beauty` · 沙箱域：`https://sandbox.epsilon.beauty` · 仓库：`https://cnb.cool/1chengm/web-agent`

---

## 一、现行有效文档

| 文档 | 内容说明 |
| :--- | :--- |
| [agent-architecture.md](agent-architecture.md) | **系统总架构文档（v5.0）**：三大模式（`chat` / `task` / `ppt`）、双引擎原生沙箱（Docker / 阿里云 AgentRun）与阿里云 OSS 统一存储/快照、平台 Skill 仓库、IM 多渠道 SuperAgent Router 与主干-分支连续上下文、运行时拓扑、后端分层与编码规约、全量 18 表与 REST API 索引、技术栈版本矩阵与目录结构 |
| [技术调研文档/2026-12-26-chat-interactive-ui-research.md](技术调研文档/2026-12-26-chat-interactive-ui-research.md) | **Chat 模式交互式 UI 技术调研与路线 B 选型落地报告（v0.10.6）**：AG-UI / MCP Apps / A2UI / `json-render` / OpenUI / Claude / Vercel v0 / MiniMax 横向对比、路线 A vs B 选型分析、路线 B 最佳实践映射及权威参考链接索引 |
| [性能优化/2026-12-26-sandbox-isolation-security-and-interactive-ui.md](性能优化/2026-12-26-sandbox-isolation-security-and-interactive-ui.md) | **前端沙箱安全防护、跨源隔离与架构减法复盘（v0.10.6）**：XSS / CSRF / CSP / Cookie Tossing / SSRF / Clickjacking 攻防全景、同源 vs 同站不同源 vs 完全跨站剖析、5 项高 ROI 架构减法记录及零代码迁独立根域指南 |
| [性能优化/2026-12-26-ptc-kvcache-sandbox-tuning.md](性能优化/2026-12-26-ptc-kvcache-sandbox-tuning.md) | **Task Agent 性能优化、PTC 架构与 KV-Cache 调优复盘（v0.10.5）**：生产日志/数据库定量复盘、踩坑清单、DeepSeek Harness / Anthropic / Manus 官方最佳实践参考、PTC `run_code` + `html2pdf` + Append-Only 预算守卫权衡与后续 AI 调优红线 |
| [auth-rbac-oauth.md](auth-rbac-oauth.md) | **认证、RBAC、邮件与 OAuth 2.0 专题**：6 表 RBAC/OAuth 数据模型、无状态 JJWT、邮箱验证码 Redis Lua 风控、Epsilon 品牌化邮件模板、GitHub & QQ 互联接入明细、新渠道 4 步扩展规范及生产 `.env` 排错手册 |
| [schema.sql](schema.sql) | **PostgreSQL 15+ 完整建表脚本**：6 张认证/RBAC/OAuth 表 + 8 张核心业务表 + 3 张 IM 渠道映射/窗口指针/任务账本表 + 幂等增量 SQL 与角色种子数据 |
| [deploy/cicd.md](deploy/cicd.md) | **CNB CI/CD 与生产运维指南**：三镜像构建（`backend` / `frontend` / `builder`）、HTTPS 1Panel 证书自动启用、`v*` Tag 自动发布与回滚命令 |

---

## 二、历史设计与专项调研归档（只读留档）

以下文档记录早期里程碑的调研结论、缺陷复盘与模块设计方案，保留作历史上下文参考（如与现行代码有出入，一律以「现行有效文档」和当前源码为准）：

| 文档 | 归档说明 |
| :--- | :--- |
| [m0-agentscope-research.md](m0-agentscope-research.md) | M0 阶段 AgentScope Java 2.0.5 源码级调研报告 |
| [builder-sandbox-edit-file-defect.md](builder-sandbox-edit-file-defect.md) | 构建沙箱文件编辑缺陷复盘与修复记录 |
| [plans/2026-11-28-ppt-generation-module-plan.md](plans/2026-11-28-ppt-generation-module-plan.md) | PPT 生成模块初始设计方案（已落地） |
| [plans/2026-11-28-visual-element-editing-plan.md](plans/2026-11-28-visual-element-editing-plan.md) | WebApp 画布可视化元素点选编辑设计方案（已落地） |
| [plans/2026-12-05-im-channel-router-integration-plan.md](plans/2026-12-05-im-channel-router-integration-plan.md) | IM 多渠道（飞书官方长连接 + QQ 开放平台机器人）V1 接入实施计划（已落地） |
| [plans/2026-12-05-im-superagent-router-trunk-plan.md](plans/2026-12-05-im-superagent-router-trunk-plan.md) | IM 多渠道 SuperAgent Fast/Slow 意图路由与主干-分支连续上下文（v0.6.0）实施计划（已落地） |
| [plans/2026-12-19-task-mode-sandbox-skill-integration-plan.md](plans/2026-12-19-task-mode-sandbox-skill-integration-plan.md) | 通用 Task 工作模式、单层沙箱合并与 PostgreSQL Skill 体系（v0.7.0）技术实施方案（已落地，v0.8.x 进一步演进为双引擎原生托管 + 阿里云 OSS） |
