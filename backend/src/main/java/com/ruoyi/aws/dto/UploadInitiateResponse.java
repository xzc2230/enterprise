package com.ruoyi.aws.dto;

public record UploadInitiateResponse(long fileId,String uploadId,long partSizeBytes) {}
