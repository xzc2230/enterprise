package com.ruoyi.version.domain.vo;

/**
 * AWS 上传结果
 */
public class UploadResultVo {

    private String objectKey;
    private String url;
    private Long size;
    private String md5;

    public UploadResultVo() {
    }

    public UploadResultVo(String objectKey, String url, Long size, String md5) {
        this.objectKey = objectKey;
        this.url = url;
        this.size = size;
        this.md5 = md5;
    }

    public String getObjectKey() {
        return objectKey;
    }

    public void setObjectKey(String objectKey) {
        this.objectKey = objectKey;
    }

    public String getUrl() {
        return url;
    }

    public void setUrl(String url) {
        this.url = url;
    }

    public Long getSize() {
        return size;
    }

    public void setSize(Long size) {
        this.size = size;
    }

    public String getMd5() {
        return md5;
    }

    public void setMd5(String md5) {
        this.md5 = md5;
    }
}
