package com.ruoyi.aws.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.Map;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record UploadInitiateResponse(long fileId,String uploadId,long partSizeBytes,String mode,Put put) {
    public record Put(String url,Map<String,String> headers) {}

    public UploadInitiateResponse(long fileId,String uploadId,long partSizeBytes) {
        this(fileId,uploadId,partSizeBytes,null,null);
    }
}
