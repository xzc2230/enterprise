package com.ruoyi.version.controller.admin;

import com.ruoyi.common.annotation.Log;
import com.ruoyi.common.core.controller.BaseController;
import com.ruoyi.common.core.domain.AjaxResult;
import com.ruoyi.common.enums.BusinessType;
import com.ruoyi.framework.config.AwsS3Properties;
import com.ruoyi.version.domain.vo.UploadResultVo;
import com.ruoyi.version.service.AwsS3StorageService;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@Deprecated(since="1.3.0")
@RestController
@RequestMapping("/version/upload")
public class VersionUploadController extends BaseController {

    private final AwsS3StorageService storageService;
    private final AwsS3Properties awsS3Properties;

    public VersionUploadController(AwsS3StorageService storageService, AwsS3Properties awsS3Properties) {
        this.storageService = storageService;
        this.awsS3Properties = awsS3Properties;
    }

    @PreAuthorize("@ss.hasPermi('version:config:edit')")
    @Log(title = "版本文件上传", businessType = BusinessType.INSERT)
    @PostMapping("/package")
    public AjaxResult uploadPackage(@RequestParam("file") MultipartFile file) {
        UploadResultVo result = storageService.upload(file, awsS3Properties.getPackagePrefix());
        return success(result);
    }

    @PreAuthorize("@ss.hasPermi('version:config:edit')")
    @Log(title = "热更文件上传", businessType = BusinessType.INSERT)
    @PostMapping("/hot")
    public AjaxResult uploadHot(@RequestParam("file") MultipartFile file) {
        UploadResultVo result = storageService.upload(file, awsS3Properties.getHotPrefix());
        return success(result);
    }
}
