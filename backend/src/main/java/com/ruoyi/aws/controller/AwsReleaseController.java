package com.ruoyi.aws.controller;

import com.ruoyi.aws.controller.AwsStorageConfigController.Data;
import com.ruoyi.aws.dto.ReleaseRequest;
import com.ruoyi.aws.service.AwsReleaseService;
import com.ruoyi.aws.service.AwsReleaseService.View;
import com.ruoyi.aws.service.StorageFailure;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.ServletRequestBindingException;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestController
@RequestMapping("/api/aws/releases")
public class AwsReleaseController {
    private final AwsReleaseService releases;
    public AwsReleaseController(AwsReleaseService releases) { this.releases=releases; }

    @GetMapping
    @PreAuthorize("@ss.hasPermi('aws:release:list')")
    public Data<AwsReleaseService.Page> list(@RequestParam long projectId,@RequestParam(required=false) String platform,
            @RequestParam(required=false) String channel,@RequestParam(defaultValue="1") int page,
            @RequestParam(defaultValue="20") int pageSize) {
        return new Data<>(releases.list(projectId,platform,channel,page,pageSize));
    }

    @GetMapping("/{id}")
    @PreAuthorize("@ss.hasPermi('aws:release:list')")
    public Data<View> get(@PathVariable long id) { return new Data<>(releases.get(id)); }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("@ss.hasPermi('aws:release:add')")
    public Data<View> create(@RequestBody ReleaseRequest request) { return new Data<>(releases.create(request)); }

    @PutMapping("/{id}")
    @PreAuthorize("@ss.hasPermi('aws:release:edit')")
    public Data<View> edit(@PathVariable long id,@RequestBody ReleaseRequest request) { return new Data<>(releases.edit(id,request)); }

    @PostMapping("/{id}/publish")
    @PreAuthorize("@ss.hasPermi('aws:release:publish')")
    public Data<View> publish(@PathVariable long id) { return new Data<>(releases.publish(id)); }

    @PostMapping("/{id}/offline")
    @PreAuthorize("@ss.hasPermi('aws:release:offline')")
    public Data<View> offline(@PathVariable long id) { return new Data<>(releases.offline(id)); }

    @PostMapping("/{id}/copy")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("@ss.hasPermi('aws:release:add')")
    public Data<View> copy(@PathVariable long id) { return new Data<>(releases.copy(id)); }

    @ExceptionHandler(StorageFailure.class)
    public ResponseEntity<AwsStorageConfigController.ErrorBody> error(StorageFailure failure,HttpServletRequest req) {
        String message=failure.status()==HttpStatus.NOT_FOUND?"Release or project not found":failure.getMessage();
        return ResponseEntity.status(failure.status()).body(new AwsStorageConfigController.ErrorBody(
                failure.code(),message,(String)req.getAttribute("requestId")));
    }

    @ExceptionHandler({HttpMessageNotReadableException.class,MethodArgumentTypeMismatchException.class,ServletRequestBindingException.class})
    public ResponseEntity<AwsStorageConfigController.ErrorBody> invalid(HttpServletRequest req) {
        return error(StorageFailure.invalidRelease(),req);
    }
}
