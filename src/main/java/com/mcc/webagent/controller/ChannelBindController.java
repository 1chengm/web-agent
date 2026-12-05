package com.mcc.webagent.controller;

import com.mcc.webagent.common.result.Result;
import com.mcc.webagent.common.util.UserContextUtils;
import com.mcc.webagent.model.vo.ChannelBindCodeVO;
import com.mcc.webagent.model.vo.ChannelBindingVO;
import com.mcc.webagent.service.ChannelBindService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 全渠道 IM 反向绑定码签发与已绑定渠道管理控制器（全部接口由 JWT 拦截器鉴权）。
 *
 * @author web-agent
 * @since 2026-12-05
 */
@RestController
@RequestMapping("/api/channels")
@RequiredArgsConstructor
public class ChannelBindController {

    private final ChannelBindService channelBindService;

    /**
     * 生成一次性 8 位去易混字符反向绑定码（TTL 默认 300s）。
     */
    @PostMapping("/bind-code")
    public Result<ChannelBindCodeVO> generateBindCode() {
        return Result.ok(channelBindService.generateBindCode(UserContextUtils.requireUserId()));
    }

    /**
     * 查询当前登录用户已绑定的 IM 渠道列表。
     */
    @GetMapping("/bindings")
    public Result<List<ChannelBindingVO>> listBindings() {
        return Result.ok(channelBindService.listUserBindings(UserContextUtils.requireUserId()));
    }

    /**
     * 解绑当前登录用户的指定 IM 渠道绑定记录。
     */
    @PostMapping("/bindings/{id}/unbind")
    public Result<Void> unbindChannel(@PathVariable Long id) {
        channelBindService.unbindChannel(UserContextUtils.requireUserId(), id);
        return Result.ok();
    }
}
