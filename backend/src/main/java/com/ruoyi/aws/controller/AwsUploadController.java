package com.ruoyi.aws.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.ruoyi.auth.security.LoginUser;
import com.ruoyi.aws.domain.AwsValues.FileStatus;
import com.ruoyi.aws.dto.*;
import com.ruoyi.aws.service.*;
import com.ruoyi.aws.controller.AwsStorageConfigController.Data;
import org.springframework.http.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping({"/api/aws/uploads", "/version/upload"})
@PreAuthorize("@ss.hasPermi('aws:file:upload') or @ss.hasPermi('version:config:edit')")
public class AwsUploadController extends MetadataControllerSupport {
    private final AwsMultipartUploadService uploads;
    public AwsUploadController(AwsMultipartUploadService uploads) { this.uploads=uploads; }

    @PostMapping("/initiate")
    @ResponseStatus(HttpStatus.CREATED)
    public Data<UploadInitiateResponse> initiate(@RequestBody JsonNode body,@RequestHeader("Idempotency-Key") String key) {
        return new Data<>(uploads.initiate(UploadInitiateRequest.parse(body),key,LoginUser.required()));
    }
    @PostMapping("/{id}/parts/sign")
    public Data<AwsMultipartUploadService.PartUrl> sign(@PathVariable long id,@RequestBody JsonNode body) {
        return new Data<>(uploads.sign(requiredId(id),UploadCompleteRequest.Sign.parse(body),LoginUser.required()));
    }
    @PostMapping("/{id}/complete")
    public ResponseEntity<Data<FileView>> complete(@PathVariable long id,@RequestBody JsonNode body,@RequestHeader("Idempotency-Key") String key) {
        var file=uploads.complete(requiredId(id),UploadCompleteRequest.parse(body),key,LoginUser.required());
        var response=new Data<>(file);
        if (file.status()==FileStatus.UPLOADING) return ResponseEntity.accepted().header("Retry-After","15").body(response);
        return ResponseEntity.ok(response);
    }
    @PostMapping("/{id}/abort")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void abort(@PathVariable long id,@RequestBody(required=false) JsonNode body,@RequestHeader("Idempotency-Key") String key) {
        if (body!=null && !body.isObject()) throw StorageFailure.invalidMetadata();
        uploads.abort(requiredId(id),UploadCompleteRequest.observations(body),key,LoginUser.required());
    }

    @PostMapping("/files/{fileId}/abort")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void abortFile(@PathVariable long fileId,@RequestHeader("Idempotency-Key") String key) {
        uploads.abortFile(requiredId(fileId),key,LoginUser.required());
    }
}
