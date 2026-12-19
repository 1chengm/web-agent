package com.mcc.webagent.model.param;

import com.mcc.webagent.model.dto.ChannelInboundAttachmentDTO;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * IM 渠道入站附件下载参数对象（与出站 {@link ChannelFileReplyParam} 对称），
 * 避免 {@code downloadInboundAttachment} 参数平铺。
 *
 * @author web-agent
 * @since 2026-12-20
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ChannelAttachmentDownloadParam {

    private String messageId;

    private ChannelInboundAttachmentDTO attachment;

    private long maxBytes;
}
