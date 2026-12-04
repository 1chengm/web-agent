package com.mcc.webagent.model.param;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 内存字节数组写入对象存储参数对象。
 *
 * @author web-agent
 * @since 2026-12-04
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class UploadBytesParam {

    private String dirOrScene;

    private byte[] data;

    private String contentType;

    private String extension;

    private String originalFilename;
}
