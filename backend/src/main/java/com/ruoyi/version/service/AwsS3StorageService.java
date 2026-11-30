package com.ruoyi.version.service;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.framework.config.AwsS3Properties;
import com.ruoyi.version.domain.vo.UploadResultVo;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.multipart.MultipartFile;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;

import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.util.HexFormat;
import java.util.Locale;
import java.util.UUID;

@Service
public class AwsS3StorageService {

    private final AwsS3Properties properties;
    private final S3Client s3Client;

    public AwsS3StorageService(AwsS3Properties properties,
                               @org.springframework.beans.factory.annotation.Autowired(required = false) S3Client s3Client) {
        this.properties = properties;
        this.s3Client = s3Client;
    }

    public UploadResultVo upload(MultipartFile file, String folder) {
        if (!properties.isEnabled()) {
            throw new ServiceException("AWS S3 未启用，请在配置中设置 aws.s3.enabled=true 并填写密钥");
        }
        if (s3Client == null) {
            throw new ServiceException("S3 客户端未初始化，请检查 AWS 配置");
        }
        if (file == null || file.isEmpty()) {
            throw new ServiceException("上传文件不能为空");
        }

        String originalName = StringUtils.cleanPath(file.getOriginalFilename() != null ? file.getOriginalFilename() : "file");
        String datePath = LocalDate.now().toString().replace("-", "/");
        String prefix = normalizePrefix(folder);
        String objectKey = prefix + datePath + "/" + UUID.randomUUID() + "_" + originalName;

        byte[] bytes;
        try {
            bytes = file.getBytes();
        } catch (IOException e) {
            throw new ServiceException("读取上传文件失败");
        }

        PutObjectRequest request = PutObjectRequest.builder()
                .bucket(properties.getBucket())
                .key(objectKey)
                .contentType(file.getContentType())
                .contentLength((long) bytes.length)
                .build();
        s3Client.putObject(request, RequestBody.fromBytes(bytes));

        return new UploadResultVo(objectKey, buildPublicUrl(objectKey), file.getSize(), md5Hex(bytes));
    }

    private String buildPublicUrl(String objectKey) {
        if (StringUtils.hasText(properties.getCdnBaseUrl())) {
            String base = properties.getCdnBaseUrl().endsWith("/")
                    ? properties.getCdnBaseUrl().substring(0, properties.getCdnBaseUrl().length() - 1)
                    : properties.getCdnBaseUrl();
            return base + "/" + objectKey;
        }
        if (StringUtils.hasText(properties.getEndpoint())) {
            return properties.getEndpoint().replaceAll("/$", "") + "/" + properties.getBucket() + "/" + objectKey;
        }
        return String.format(Locale.ROOT, "https://%s.s3.%s.amazonaws.com/%s",
                properties.getBucket(), properties.getRegion(), objectKey);
    }

    private String normalizePrefix(String folder) {
        if (!StringUtils.hasText(folder)) {
            return "";
        }
        return folder.endsWith("/") ? folder : folder + "/";
    }

    private String md5Hex(byte[] bytes) {
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            return HexFormat.of().formatHex(md.digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            return null;
        }
    }
}
