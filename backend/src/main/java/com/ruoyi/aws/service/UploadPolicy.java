package com.ruoyi.aws.service;

import com.ruoyi.aws.dto.UploadInitiateRequest;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
final class UploadPolicy {
    static final long PART_SIZE = 16L*1024*1024;
    private final long maxSize;
    private final Map<String,Set<String>> types = new HashMap<>();

    UploadPolicy(@Value("${aws.upload.max-bytes:10737418240}") long maxSize,
                 @Value("${aws.upload.allowed-types:apk=application/vnd.android.package-archive,apk=application/octet-stream,zip=application/zip,zip=application/x-zip-compressed,zip=application/octet-stream,json=application/json,bin=application/octet-stream,ipa=application/octet-stream,manifest=application/json,png=image/png,jpg=image/jpeg,jpeg=image/jpeg,gif=image/gif,webp=image/webp}") String allowed) {
        if (maxSize<0 || maxSize>PART_SIZE*10000) throw new IllegalArgumentException("Invalid upload size limit");
        this.maxSize = maxSize;
        for (String entry : allowed.split(",")) {
            String[] pair = entry.strip().split("=",2);
            if (pair.length!=2 || pair[0].isBlank() || pair[1].isBlank()) throw new IllegalArgumentException("Invalid upload type policy");
            types.computeIfAbsent(pair[0],k->new HashSet<>()).add(pair[1]);
        }
    }

    String validate(UploadInitiateRequest r) {
        String name = MetadataAccess.name(r.displayName());
        int dot = name.lastIndexOf('.');
        String ext = dot<=0 ? "" : name.substring(dot+1).toLowerCase(Locale.ROOT);
        if (!types.getOrDefault(ext,Set.of()).contains(r.contentType()))
            throw StorageFailure.invalidUpload("UPLOAD_TYPE_NOT_ALLOWED", "文件类型与扩展名不匹配，或不在允许上传的类型中");
        if (r.sizeBytes()<0 || r.sizeBytes()>maxSize)
            throw StorageFailure.invalidUpload("UPLOAD_SIZE_OUT_OF_RANGE", "文件大小超出允许范围（0 至 " + maxSize + " 字节）");
        if (r.sha256()==null || !r.sha256().matches("[0-9a-f]{64}"))
            throw StorageFailure.invalidUpload("UPLOAD_INVALID_SHA256", "SHA-256 必须为 64 位小写十六进制字符串");
        if (r.md5()!=null && !r.md5().matches("[0-9a-f]{32}"))
            throw StorageFailure.invalidUpload("UPLOAD_INVALID_MD5", "MD5 必须为 32 位小写十六进制字符串");
        return ext;
    }

    static int count(long size) { return (int)Math.max(1,(size+PART_SIZE-1)/PART_SIZE); }
    static long size(long total,int part) {
        if (part<1 || part>count(total)) throw StorageFailure.invalidMetadata();
        return Math.min(PART_SIZE,total-(part-1)*PART_SIZE);
    }
}
