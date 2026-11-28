package com.mcc.webagent.model.request;

import lombok.Data;

/**
 * 画布切换主题请求体。
 *
 * @author web-agent
 * @since 2026-11-28
 */
@Data
public class SwitchPptThemeRequest {

    private Integer revision;

    private String themeId;
}
