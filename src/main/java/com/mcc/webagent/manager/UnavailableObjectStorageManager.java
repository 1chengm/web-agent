package com.mcc.webagent.manager;

import com.mcc.webagent.common.enums.ErrorCodeEnum;
import com.mcc.webagent.common.exception.BusinessException;

import java.io.InputStream;

/**
 * 对象存储未配置时的 Null Object 兜底实现：
 * 统一在基础设施层拦截不可用访问并抛出 {@link ErrorCodeEnum#STORAGE_UNAVAILABLE}，
 * 消除业务层各处的 {@code ObjectProvider<ObjectStorageManager>} 与重复判空。
 *
 * @author mcc
 * @since 2026-12-06
 */
public class UnavailableObjectStorageManager implements ObjectStorageManager {

    @Override
    public boolean isAvailable() {
        return false;
    }

    @Override
    public void ensureBucket(String bucket) {
        throw BusinessException.of(ErrorCodeEnum.STORAGE_UNAVAILABLE);
    }

    @Override
    public void putObject(String bucket, String objectKey, InputStream data, long sizeBytes, String contentType) {
        throw BusinessException.of(ErrorCodeEnum.STORAGE_UNAVAILABLE);
    }

    @Override
    public InputStream getObject(String bucket, String objectKey) {
        throw BusinessException.of(ErrorCodeEnum.STORAGE_UNAVAILABLE);
    }

    @Override
    public boolean exists(String bucket, String objectKey) {
        throw BusinessException.of(ErrorCodeEnum.STORAGE_UNAVAILABLE);
    }

    @Override
    public void deleteObject(String bucket, String objectKey) {
        throw BusinessException.of(ErrorCodeEnum.STORAGE_UNAVAILABLE);
    }
}
