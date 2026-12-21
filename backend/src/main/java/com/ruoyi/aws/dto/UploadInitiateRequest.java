package com.ruoyi.aws.dto;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.ruoyi.aws.service.StorageFailure;
import org.springframework.http.InvalidMediaTypeException;
import org.springframework.http.MediaType;

public record UploadInitiateRequest(long projectId, long folderId, String displayName, String contentType,
                                    long sizeBytes, String sha256, String md5,
                                    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) Long replaceFileId,
                                    @JsonInclude(JsonInclude.Include.NON_NULL) Long retryFileId,
                                    @JsonInclude(JsonInclude.Include.NON_NULL) Boolean directoryUpload) {
    public UploadInitiateRequest {
        contentType = storedContentType(contentType);
    }

    public UploadInitiateRequest(long projectId,long folderId,String displayName,String contentType,long sizeBytes,String sha256,String md5,Long replaceFileId,Long retryFileId) {
        this(projectId,folderId,displayName,contentType,sizeBytes,sha256,md5,replaceFileId,retryFileId,null);
    }

    public UploadInitiateRequest(long projectId,long folderId,String displayName,String contentType,long sizeBytes,String sha256,String md5,Long replaceFileId) {
        this(projectId,folderId,displayName,contentType,sizeBytes,sha256,md5,replaceFileId,null);
    }
    public UploadInitiateRequest(long projectId,long folderId,String displayName,String contentType,long sizeBytes,String sha256,String md5) {
        this(projectId,folderId,displayName,contentType,sizeBytes,sha256,md5,null);
    }
    public static UploadInitiateRequest parse(JsonNode body) {
        JsonNode type = body == null ? null : body.get("contentType");
        if (type != null && !type.isNull() && !type.isTextual()) throw StorageFailure.invalidMetadata();
        JsonNode directory = body == null ? null : body.get("directoryUpload");
        if (directory != null && !directory.isBoolean()) throw StorageFailure.invalidMetadata();
        return new UploadInitiateRequest(number(body,"projectId",1),number(body,"folderId",1),text(body,"displayName"),
                type == null ? null : type.textValue(),number(body,"sizeBytes",0),text(body,"sha256"),
                body.has("md5") ? text(body,"md5") : null,
                body.has("replaceFileId") ? number(body,"replaceFileId",1) : null,
                body.has("retryFileId") ? number(body,"retryFileId",1) : null,
                directory != null && directory.booleanValue() ? Boolean.TRUE : null);
    }

    private static String storedContentType(String declared) {
        if (declared == null) return MediaType.APPLICATION_OCTET_STREAM_VALUE;
        String type = declared.strip();
        if (type.isEmpty() || type.length()>255 || type.chars().anyMatch(c->c<32 || c>=127))
            return MediaType.APPLICATION_OCTET_STREAM_VALUE;
        try {
            MediaType.parseMediaType(type);
            return type;
        } catch (InvalidMediaTypeException invalid) {
            return MediaType.APPLICATION_OCTET_STREAM_VALUE;
        }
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
