package com.ruoyi.version.controller.admin;

import com.ruoyi.common.annotation.Log;
import com.ruoyi.common.core.controller.BaseController;
import com.ruoyi.common.core.domain.AjaxResult;
import com.ruoyi.common.enums.BusinessType;
import com.ruoyi.aws.domain.AwsValues.FileStatus;
import com.ruoyi.aws.service.LegacyUploadService;
import com.ruoyi.aws.service.StorageFailure;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

/** Original multipart routes, backed by the scoped file-center upload journal. */
@RestController
@RequestMapping("/version/upload")
@PreAuthorize("@ss.hasPermi('version:config:edit') or @ss.hasPermi('aws:file:upload')")
public class VersionUploadController extends BaseController {
    private final LegacyUploadService uploads;
    public VersionUploadController(LegacyUploadService uploads) {this.uploads=uploads;}

    @Log(title = "版本文件上传", businessType = BusinessType.INSERT)
    @PostMapping({"/package","/hot"})
    public ResponseEntity<AjaxResult> upload(@RequestParam("file") MultipartFile file,
            @RequestParam(required=false) Long projectId,@RequestParam(required=false) Long folderId,
            @RequestParam(required=false) String merchantNo,@RequestParam(required=false) Long retryFileId,
            @RequestParam(required=false) Long replaceFileId,@RequestHeader(value="Idempotency-Key",required=false) String key) {
        var result=uploads.upload(file,projectId,folderId,merchantNo,retryFileId,replaceFileId,key);
        var body=success(result);
        if(result.status()==FileStatus.UPLOADING) return ResponseEntity.accepted().header("Retry-After","15").body(body);
        return ResponseEntity.ok(body);
    }

    @GetMapping("/files/{fileId}")
    public AjaxResult status(@PathVariable long fileId) {
        return success(uploads.status(fileId));
    }
    @ExceptionHandler(StorageFailure.class)
    public ResponseEntity<AjaxResult> error(StorageFailure failure,HttpServletRequest request) {
        var body=new AjaxResult(failure.status().value(),failure.getMessage(),null);
        body.put("errorCode",failure.code());
        if(failure.detail()!=null)body.put("detail",failure.detail());
        body.put("requestId",request.getAttribute("requestId"));
        return ResponseEntity.status(failure.status()).body(body);
    }
    @ExceptionHandler({org.springframework.web.method.annotation.MethodArgumentTypeMismatchException.class,
            org.springframework.web.bind.ServletRequestBindingException.class,
            org.springframework.web.multipart.support.MissingServletRequestPartException.class})
    public ResponseEntity<AjaxResult> invalid(HttpServletRequest request) {
        return error(StorageFailure.invalidMetadata(),request);
    }
}
