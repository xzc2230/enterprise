package com.ruoyi.aws.dto;

import com.fasterxml.jackson.databind.JsonNode;
import com.ruoyi.aws.service.StorageFailure;

public record UploadInitiateRequest(long projectId, long folderId, String displayName, String contentType,
                                    long sizeBytes, String sha256, String md5,
                                    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) Long replaceFileId,
                                    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) Long retryFileId) {
    public UploadInitiateRequest(long projectId,long folderId,String displayName,String contentType,long sizeBytes,String sha256,String md5,Long replaceFileId) {
        this(projectId,folderId,displayName,contentType,sizeBytes,sha256,md5,replaceFileId,null);
    }
    public UploadInitiateRequest(long projectId,long folderId,String displayName,String contentType,long sizeBytes,String sha256,String md5) {
        this(projectId,folderId,displayName,contentType,sizeBytes,sha256,md5,null);
    }
    public static UploadInitiateRequest parse(JsonNode body) {
        return new UploadInitiateRequest(number(body,"projectId",1),number(body,"folderId",1),text(body,"displayName"),
                text(body,"contentType"),number(body,"sizeBytes",0),text(body,"sha256"),
                body.has("md5") ? text(body,"md5") : null,
                body.has("replaceFileId") ? number(body,"replaceFileId",1) : null,
                body.has("retryFileId") ? number(body,"retryFileId",1) : null);
    }

    static long number(JsonNode body,String key,long min) {
        JsonNode value = body == null ? null : body.get(key);
        if (value == null || !value.isIntegralNumber() || !value.canConvertToLong() || value.longValue()<min)
            throw StorageFailure.invalidMetadata();
        return value.longValue();
    }

    static String text(JsonNode body,String key) {
        JsonNode value = body == null ? null : body.get(key);
        if (value == null || !value.isTextual() || value.textValue().isBlank()) throw StorageFailure.invalidMetadata();
        return value.textValue();
    }
}
