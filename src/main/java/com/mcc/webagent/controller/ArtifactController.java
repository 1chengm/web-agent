package com.mcc.webagent.controller;

import com.mcc.webagent.common.exception.BusinessException;
import com.mcc.webagent.common.result.Result;
import com.mcc.webagent.common.util.UserContextUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 后期 M4 通用非站点产物（PPT / DeepResearch）鉴权预览与下载预留控制器。
 * MVP 阶段已认证请求统一返回 501 Not Implemented。
 *
 * @author mcc
 * @since 2026-11-24
 */
@RestController
@RequestMapping("/api/artifacts")
public class ArtifactController {

    @GetMapping("/{id}/content")
    public Result<Void> getContent(@PathVariable Long id) {
        UserContextUtils.requireUserId();
        throw BusinessException.notImplemented("通用产物在线预览预留至 M4 阶段实现");
    }

    @GetMapping("/{id}/download")
    public Result<Void> download(@PathVariable Long id) {
        UserContextUtils.requireUserId();
        throw BusinessException.notImplemented("通用产物下载接口预留至 M4 阶段实现");
    }
}
