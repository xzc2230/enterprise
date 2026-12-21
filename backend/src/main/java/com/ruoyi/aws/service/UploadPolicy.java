package com.ruoyi.aws.service;

import com.ruoyi.aws.dto.UploadInitiateRequest;
import java.util.Locale;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
final class UploadPolicy {
    static final long PART_SIZE = 16L*1024*1024;
    static final long DIRECT_PUT_LIMIT = 8L*1024*1024;
    private final long maxSize;

    UploadPolicy(@Value("${aws.upload.max-bytes:10737418240}") long maxSize) {
        if (maxSize<0 || maxSize>PART_SIZE*10000) throw new IllegalArgumentException("Invalid upload size limit");
        this.maxSize = maxSize;
    }

    String validate(UploadInitiateRequest r) {
        String name = MetadataAccess.name(r.displayName());
        if (r.sizeBytes()<0 || r.sizeBytes()>maxSize)
            throw StorageFailure.invalidUpload("UPLOAD_SIZE_OUT_OF_RANGE", "文件大小超出允许范围（0 至 " + maxSize + " 字节）");
        if (r.sha256()==null || !r.sha256().matches("[0-9a-f]{64}"))
            throw StorageFailure.invalidUpload("UPLOAD_INVALID_SHA256", "SHA-256 必须为 64 位小写十六进制字符串");
        if (r.md5()!=null && !r.md5().matches("[0-9a-f]{32}"))
            throw StorageFailure.invalidUpload("UPLOAD_INVALID_MD5", "MD5 必须为 32 位小写十六进制字符串");
        int dot = name.lastIndexOf('.');
        if (dot<=0 || dot==name.length()-1) return null;
        String extension = name.substring(dot+1).toLowerCase(Locale.ROOT);
        return extension.codePointCount(0,extension.length())<=64 ? extension : null;
    }

    static int count(long size) { return (int)Math.max(1,(size+PART_SIZE-1)/PART_SIZE); }
    static long size(long total,int part) {
        if (part<1 || part>count(total)) throw StorageFailure.invalidMetadata();
        return Math.min(PART_SIZE,total-(part-1)*PART_SIZE);
    }
}
