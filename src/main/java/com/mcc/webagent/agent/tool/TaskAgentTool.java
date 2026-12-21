package com.mcc.webagent.agent.tool;

import io.agentscope.core.tool.AgentTool;

/**
 * Task 工作模式工具标记接口：所有实现该接口的 Spring {@code @Component} 工具将由 {@code TaskModeHandler}
 * 自动收集注册，各自独立声明自身依赖，彻底消除工厂类依赖透传，新增工具遵循开闭原则零修改编排层。
 *
 * @author web-agent
 * @since 2026-12-22
 */
public interface TaskAgentTool extends AgentTool {
}
