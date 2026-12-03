package com.ruoyi.version.controller.admin;

import com.ruoyi.aws.controller.AwsStorageConfigController.ErrorBody;
import com.ruoyi.aws.domain.AwsValues.FileStatus;
import com.ruoyi.aws.service.AwsFileService;
import com.ruoyi.aws.service.AwsProjectService;
import com.ruoyi.aws.service.StorageFailure;
import com.ruoyi.common.core.domain.AjaxResult;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

/** Project-scoped selection data for the original version configuration page. */
@RestController
@RequestMapping("/version/config")
@PreAuthorize("@ss.hasPermi('version:config:list') or @ss.hasPermi('version:config:query') or @ss.hasPermi('aws:release:list')")
public class LegacyVersionWorkspaceController {
    private final AwsProjectService projects;
    private final AwsFileService files;

    public LegacyVersionWorkspaceController(AwsProjectService projects, AwsFileService files) {
        this.projects = projects;
        this.files = files;
    }

    @GetMapping("/projects")
    public AjaxResult projects(@RequestParam(defaultValue="1") int page,
                               @RequestParam(defaultValue="20") int pageSize) {
        return AjaxResult.success(projects.list(null,page,pageSize));
    }

    @GetMapping("/files")
    public AjaxResult files(@RequestParam long projectId, @RequestParam(required=false) Long folderId,
            @RequestParam(required=false) String search, @RequestParam(required=false) FileStatus status,
            @RequestParam(defaultValue="1") int page, @RequestParam(defaultValue="20") int pageSize) {
        return AjaxResult.success(files.list(projectId,folderId,search,status,page,pageSize));
    }

    @GetMapping("/files/{fileId}")
    public AjaxResult file(@PathVariable long fileId) {
        return AjaxResult.success(files.get(fileId));
    }

    @ExceptionHandler(StorageFailure.class)
    public ResponseEntity<ErrorBody> failure(StorageFailure failure, HttpServletRequest request) {
        return ResponseEntity.status(failure.status()).body(new ErrorBody(failure.code(),failure.getMessage(),
                (String)request.getAttribute("requestId"),failure.detail()));
    }
}
