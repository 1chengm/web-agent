package com.mcc.webagent.model.param;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 飞书入站消息资源下载参数对象（与 {@link FeishuSendMessageParam} / {@link FeishuUploadFileParam} 对齐，
 * 避免三连 {@code String} 传参顺序隐患并统一承载体积上限校验）。
 *
 * @author web-agent
 * @since 2026-12-20
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class FeishuDownloadResourceParam {

    private String messageId;

    private String fileKey;

    private String resourceType;

    private long maxBytes;
}
