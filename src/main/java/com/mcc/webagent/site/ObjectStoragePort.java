package com.mcc.webagent.site;

import java.io.ByteArrayInputStream;
import java.io.InputStream;

public interface ObjectStoragePort {

    void ensureBucket(String bucket);

    void putObject(String bucket, String objectKey, InputStream data, long sizeBytes, String contentType);

    default void putBytes(String bucket, String objectKey, byte[] data, String contentType) {
        putObject(bucket, objectKey, new ByteArrayInputStream(data), data.length, contentType);
    }

    InputStream getObject(String bucket, String objectKey);

    boolean exists(String bucket, String objectKey);

    void deleteObject(String bucket, String objectKey);
}
