package com.mcc.webagent.service;

import com.mcc.webagent.agent.context.TurnBuildContext;

/**
 * Runtime B 构建编排服务接口：在隔离 Docker 沙箱内完成代码生成、校验与预览落盘。
 *
 * @author mcc
 * @since 2026-11-24
 */
public interface WebBuilderService {

    /**
     * 执行单次站点构建并生成不可变预览版本。
     *
     * @param ctx         单轮构建上下文
     * @param instruction 完整构建或修改指令
     * @param title       可选站点标题
     * @return 结构化 JSON 结果字符串，供主对话 Agent 总结回复
     */
    String buildAndStage(TurnBuildContext ctx, String instruction, String title);
}
