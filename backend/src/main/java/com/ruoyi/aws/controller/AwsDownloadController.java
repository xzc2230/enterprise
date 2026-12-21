package com.ruoyi.aws.controller;

import com.ruoyi.aws.controller.AwsStorageConfigController.Data;
import com.ruoyi.aws.service.AwsDownloadService;
import com.ruoyi.aws.service.StorageFailure;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/aws/files")
public class AwsDownloadController extends MetadataControllerSupport {
    private final AwsDownloadService downloads;

    AwsDownloadController(AwsDownloadService downloads) { this.downloads=downloads; }

    @GetMapping("/download-locations")
    @PreAuthorize("@ss.hasPermi('aws:file:list') && @ss.hasPermi('aws:file:download')")
    public Data<AwsDownloadService.DirectoryLocations> directoryLocations(@RequestParam long projectId,
            @RequestParam long folderId, @RequestParam(defaultValue="0") long afterId,
            @RequestParam(defaultValue="100") int limit) {
        return new Data<>(downloads.directoryLocations(projectId,folderId,afterId,limit));
    }

    @GetMapping("/{fileId}/download")
    public ResponseEntity<Void> download(@PathVariable long fileId,HttpServletRequest request) {
        if (!"GET".equals(request.getMethod())) return ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED).allow(HttpMethod.GET).build();
        String[] values=request.getParameterValues("token");
        if (values==null || values.length!=1) throw StorageFailure.invalidGrant();
        return ResponseEntity.status(HttpStatus.FOUND).cacheControl(CacheControl.noStore())
                .header("Referrer-Policy","no-referrer").location(downloads.redirect(fileId,values[0],request)).build();
    }
}
