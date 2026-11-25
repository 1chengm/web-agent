package com.mcc.webagent.file;

import com.mcc.webagent.common.dto.FileUploadVO;
import org.springframework.web.multipart.MultipartFile;

/**
 * 通用文件存储服务接口：统一处理上传、删除与完整访问 URL 拼装，
 * 业务模块（头像、附件等）只依赖本接口即可。
 *
 * @author web-agent
 * @since 2026-11-24
 */
public interface FileStorageService {

    /**
     * 通用文件上传：按业务目录写入对象存储，并返回完整公网访问 URL。
     *
     * @param dir  业务目录前缀（如 {@code avatars}），只允许字母、数字与短横线
     * @param file 上传的文件
     * @return 上传结果视图对象（含 objectKey 与完整 URL）
     */
    FileUploadVO upload(String dir, MultipartFile file);

    /**
     * 删除对象存储中的文件，对象不存在时静默忽略。
     *
     * @param url 上传时返回的完整访问 URL
     */
    void deleteByUrl(String url);

    /**
     * 校验对象存储是否已配置且可用。
     *
     * @return 可用返回 {@code true}
     */
    boolean isAvailable();

    /**
     * 读取对象存储中的文件内容，用于对外提供图片访问。
     *
     * @param objectKey 对象键
     * @return 文件内容与媒体类型
     */
    StoredFile load(String objectKey);

    /**
     * 存储文件内容与媒体类型。
     *
     * @param content     文件字节
     * @param contentType MIME 类型
     */
    record StoredFile(byte[] content, String contentType) {
    }
}