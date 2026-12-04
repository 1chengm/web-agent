package com.mcc.webagent.service;

import com.mcc.webagent.model.vo.FileUploadVO;
import org.springframework.web.multipart.MultipartFile;

import java.io.InputStream;
import java.util.List;

/**
 * 通用文件存储服务接口：与具体业务表完全解耦，统一处理单文件上传、批量上传、流式读取与删除。
 *
 * @author web-agent
 * @since 2026-11-24
 */
public interface FileStorageService {

    /**
     * 通用单文件上传：按场景或目录策略校验并写入对象存储，返回完整公网访问 URL。
     *
     * @param dirOrScene 上传场景名（如 {@code AVATAR}、{@code ATTACHMENT}）或安全目录前缀（如 {@code avatars}）
     * @param file       上传的文件
     * @return 上传结果视图对象（含 objectKey、完整 URL 与原始文件名）
     */
    FileUploadVO upload(String dirOrScene, MultipartFile file);

    /**
     * 通用批量文件上传：校验全部文件后顺序写入对象存储。
     *
     * @param dirOrScene 上传场景名或安全目录前缀
     * @param files      上传的文件列表
     * @return 上传结果视图对象列表
     */
    List<FileUploadVO> uploadBatch(String dirOrScene, List<MultipartFile> files);

    /**
     * 基于内存字节数组上传文件至对象存储（供 OAuth 头像镜像转存等服务端直传场景使用）。
     *
     * @param dirOrScene       上传场景名或安全目录前缀（如 {@code AVATAR}）
     * @param data             文件字节内容
     * @param contentType      MIME 类型（可选，为空时按扩展名推导）
     * @param extension        文件扩展名（不含点号，可选，为空时按 MIME 类型推导）
     * @param originalFilename 原始文件名（可选）
     * @return 上传结果视图对象
     */
    FileUploadVO uploadBytes(
            String dirOrScene,
            byte[] data,
            String contentType,
            String extension,
            String originalFilename);

    /**
     * 删除对象存储中的文件，对象不存在或非本服务 URL 时静默忽略。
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
     * 流式读取对象存储中的文件内容，调用方负责关闭返回流。
     *
     * @param objectKey 对象键
     * @return 流式文件句柄与展示策略元数据
     */
    StoredFile load(String objectKey);

    /**
     * 流式存储文件句柄与安全响应头元数据。
     *
     * @param stream        对象内容输入流
     * @param contentType   MIME 类型
     * @param inlinePreview 是否允许浏览器内联预览（仅安全图片为 {@code true}）
     * @param filename      建议文件名（用于 Content-Disposition）
     */
    record StoredFile(InputStream stream, String contentType, boolean inlinePreview, String filename) {
    }
}
