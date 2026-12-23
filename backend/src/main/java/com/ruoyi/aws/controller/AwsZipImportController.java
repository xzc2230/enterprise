package com.ruoyi.aws.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.ruoyi.aws.controller.AwsStorageConfigController.Data;
import com.ruoyi.aws.dto.UploadCompleteRequest;
import com.ruoyi.aws.service.AwsZipImportService;
import com.ruoyi.aws.storage.S3ObjectGateway;
import java.util.List;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/aws/zip-imports")
@PreAuthorize("@ss.hasPermi('aws:file:upload')")
public class AwsZipImportController extends MetadataControllerSupport {
    private final AwsZipImportService imports;

    public AwsZipImportController(AwsZipImportService imports) { this.imports = imports; }

    @GetMapping
    public Data<List<AwsZipImportService.View>> list(@RequestParam long projectId, @RequestParam long parentId) {
        return new Data<>(imports.list(requiredId(projectId), requiredId(parentId)));
    }

    @GetMapping("/{id}")
    public Data<AwsZipImportService.View> get(@PathVariable String id) {
        return new Data<>(imports.get(id));
    }

    @PostMapping
    public ResponseEntity<Data<AwsZipImportService.View>> start(@RequestBody AwsZipImportService.Start request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new Data<>(imports.start(request)));
    }

    @PostMapping("/{id}/parts/{part}")
    public ResponseEntity<Data<S3ObjectGateway.Signed>> sign(@PathVariable String id, @PathVariable int part) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new Data<>(imports.sign(id, part)));
    }

    @PostMapping("/{id}/complete")
    public Data<AwsZipImportService.View> complete(@PathVariable String id, @RequestBody JsonNode body) {
        return new Data<>(imports.complete(id, UploadCompleteRequest.parse(body)));
    }

    @PostMapping("/{id}/retry")
    public Data<AwsZipImportService.View> retry(@PathVariable String id) {
        return new Data<>(imports.retry(id));
    }
}
