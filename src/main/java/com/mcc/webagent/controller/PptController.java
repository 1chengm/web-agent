package com.mcc.webagent.controller;

import com.mcc.webagent.common.result.Result;
import com.mcc.webagent.common.util.UserContextUtils;
import com.mcc.webagent.model.dto.PptThemeDTO;
import com.mcc.webagent.model.param.PptCanvasOutlineUpdateParam;
import com.mcc.webagent.model.param.PptCanvasSlideUpdateParam;
import com.mcc.webagent.model.param.PptCanvasThemeSwitchParam;
import com.mcc.webagent.model.request.SwitchPptThemeRequest;
import com.mcc.webagent.model.request.UpdatePptOutlineRequest;
import com.mcc.webagent.model.request.UpdatePptSlideRequest;
import com.mcc.webagent.model.vo.PptDeckVO;
import com.mcc.webagent.service.PptService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * PPT 工作台画布 REST 控制器（复数资源 {@code /api/ppt-decks}，严格遵循 {@code GET} / {@code POST} 与 {@link Result} 响应规范）。
 *
 * @author web-agent
 * @since 2026-11-28
 */
@RestController
@RequestMapping("/api/ppt-decks")
@RequiredArgsConstructor
public class PptController {

    private final PptService pptService;

    /**
     * 获取全部内置视觉主题配置（唯一数据源）。
     */
    @GetMapping("/themes")
    public Result<List<PptThemeDTO>> listThemes() {
        return Result.ok(pptService.listThemes());
    }

    /**
     * 按会话 ID 查询当前用户的最新 PPT 演示文稿。
     */
    @GetMapping
    public Result<PptDeckVO> getByConversation(@RequestParam("conversationId") Long conversationId) {
        Long userId = UserContextUtils.requireUserId();
        return Result.ok(pptService.getDeckByConversation(userId, conversationId));
    }

    /**
     * 画布手工编辑大纲（仅更新数据库与 revision，不触发渲染）。
     */
    @PostMapping("/{id}/outline/update")
    public Result<PptDeckVO> updateOutline(
            @PathVariable Long id,
            @RequestBody UpdatePptOutlineRequest request) {
        Long userId = UserContextUtils.requireUserId();
        PptCanvasOutlineUpdateParam param = PptCanvasOutlineUpdateParam.builder()
                .userId(userId)
                .deckId(id)
                .revision(request != null ? request.getRevision() : null)
                .title(request != null ? request.getTitle() : null)
                .themeId(request != null ? request.getThemeId() : null)
                .outline(request != null ? request.getOutline() : null)
                .build();
        return Result.ok(pptService.updateOutlineByCanvas(param));
    }

    /**
     * 画布单页结构化微调（已有 slides 时同步重渲染 .pptx 并原地更新唯一 artifact 行）。
     */
    @PostMapping("/{id}/slides/update")
    public Result<PptDeckVO> updateSlide(
            @PathVariable Long id,
            @RequestBody UpdatePptSlideRequest request) {
        Long userId = UserContextUtils.requireUserId();
        PptCanvasSlideUpdateParam param = PptCanvasSlideUpdateParam.builder()
                .userId(userId)
                .deckId(id)
                .revision(request != null ? request.getRevision() : null)
                .pageIndex(request != null ? request.getPageIndex() : null)
                .slide(request != null ? request.getSlide() : null)
                .build();
        return Result.ok(pptService.updateSlideByCanvas(param));
    }

    /**
     * 画布切换视觉主题（已有 slides 时同步重渲染 .pptx 并原地更新唯一 artifact 行；大纲态仅改库）。
     */
    @PostMapping("/{id}/theme/update")
    public Result<PptDeckVO> switchTheme(
            @PathVariable Long id,
            @RequestBody SwitchPptThemeRequest request) {
        Long userId = UserContextUtils.requireUserId();
        PptCanvasThemeSwitchParam param = PptCanvasThemeSwitchParam.builder()
                .userId(userId)
                .deckId(id)
                .revision(request != null ? request.getRevision() : null)
                .themeId(request != null ? request.getThemeId() : null)
                .build();
        return Result.ok(pptService.switchThemeByCanvas(param));
    }
}
