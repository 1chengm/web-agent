package com.mcc.webagent.service;

import com.mcc.webagent.model.dto.PptThemeDTO;
import com.mcc.webagent.model.param.PptCanvasOutlineUpdateParam;
import com.mcc.webagent.model.param.PptCanvasSlideUpdateParam;
import com.mcc.webagent.model.param.PptCanvasThemeSwitchParam;
import com.mcc.webagent.model.vo.PptDeckVO;

import java.util.List;

/**
 * PPT 演示文稿查询与画布直改核心业务服务接口
 * （严禁暴露任何 {@code model.po.*}、{@code model.request.*} 或 {@code agent.*} 类型）。
 *
 * @author web-agent
 * @since 2026-11-28
 */
public interface PptService {

    /**
     * 获取全部可用视觉主题列表（后端唯一数据源）。
     */
    List<PptThemeDTO> listThemes();

    /**
     * 按会话 ID 查询归属当前用户的最新 PPT 演示文稿，不存在时返回 {@code null}。
     */
    PptDeckVO getDeckByConversation(Long userId, Long conversationId);

    /**
     * 按产物 ID 查询归属当前用户的 PPT 演示文稿（供 {@code GET /api/artifacts/{id}/content} 调用）。
     */
    PptDeckVO getDeckByArtifactId(Long userId, Long artifactId);

    /**
     * 画布手工编辑大纲：仅落库并递增 revision，不触发 POI 渲染。
     */
    PptDeckVO updateOutlineByCanvas(PptCanvasOutlineUpdateParam param);

    /**
     * 画布单页结构化微调：已有 slides 时同步重渲染 {@code .pptx} 并原地更新唯一 {@code artifact} 行。
     */
    PptDeckVO updateSlideByCanvas(PptCanvasSlideUpdateParam param);

    /**
     * 画布切换主题：已有 slides 时同步重渲染 {@code .pptx} 并原地更新唯一 {@code artifact} 行；大纲态仅改库。
     */
    PptDeckVO switchThemeByCanvas(PptCanvasThemeSwitchParam param);
}
