package com.mcc.webagent.service;

import com.mcc.webagent.model.dto.VisualSelectionDTO;

import java.util.List;
import java.util.Map;

/**
 * 双画布可视化点选上下文编排服务：
 * 负责清洗点选目标、构造持久化 {@code selection} 消息块、以及聚合站点源码窗口与 PPT 块上下文供 Agent 精准编辑。
 *
 * @author web-agent
 * @since 2026-11-29
 */
public interface VisualSelectionService {

    /**
     * 清洗并限制最多 5 项合法的可视化点选目标。
     */
    List<VisualSelectionDTO> sanitize(List<VisualSelectionDTO> raw);

    /**
     * 构造持久化至 {@code chat_message.blocks} 的紧凑 {@code selection} 消息块。
     */
    Map<String, Object> toMessageBlock(List<VisualSelectionDTO> selections);

    /**
     * 从历史用户消息的 {@code blocks} 中无损还原 {@link VisualSelectionDTO} 列表。
     */
    List<VisualSelectionDTO> fromMessageBlocks(List<Map<String, Object>> blocks);

    /**
     * 为 WebApp 主 Agent 与 Builder Sub-Agent 构建带安全双层源码窗口的 {@code <selected_elements>} 上下文块。
     */
    String buildWebElementsContext(Long userId, Long activeSiteId, List<VisualSelectionDTO> selections);

    /**
     * 为 PPT 模式主 Agent 构建带当前块 JSON 摘录的 {@code <selected_ppt_blocks>} 上下文块。
     */
    String buildPptBlocksContext(Long userId, Long conversationId, List<VisualSelectionDTO> selections);
}
