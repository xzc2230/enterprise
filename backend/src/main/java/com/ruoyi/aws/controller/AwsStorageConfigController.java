package com.ruoyi.aws.controller;

import com.ruoyi.aws.dto.*;
import com.ruoyi.aws.service.AwsStorageConfigService;
import com.ruoyi.aws.service.StorageConfigDataPurge;
import com.ruoyi.aws.service.StorageFailure;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestController
@RequestMapping("/api/aws/storage-configs")
public class AwsStorageConfigController {
    private final AwsStorageConfigService service;
    public AwsStorageConfigController(AwsStorageConfigService service) { this.service = service; }
    @org.springframework.beans.factory.annotation.Autowired
    private com.ruoyi.aws.service.StorageIdentityService identities;

    public record Data<T>(T data) {}
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    public record ErrorBody(String code, String message, String requestId, StorageFailure.Detail detail) {
        public ErrorBody(String code,String message,String requestId){this(code,message,requestId,null);}
    }

    @GetMapping
    @PreAuthorize("@ss.hasPermi('aws:storage:list')")
    public Data<AwsStorageConfigService.Page> list(@RequestParam(defaultValue="1") int page,
                                                   @RequestParam(defaultValue="20") int pageSize) {
        return new Data<>(service.list(page,pageSize));
    }

    @GetMapping("/{id}")
    @PreAuthorize("@ss.hasPermi('aws:storage:list')")
    public Data<StorageConfigResponse> get(@PathVariable long id) { return new Data<>(service.get(id)); }

    @GetMapping("/{id}/identity")
    @PreAuthorize("@ss.hasPermi('aws:storage:test')")
    public Data<StorageIdentityResult> identity(@PathVariable long id) { return new Data<>(identities.identify(id)); }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("@ss.hasPermi('aws:storage:add')")
    public Data<StorageConfigResponse> create(@RequestBody StorageConfigRequest body) {
        return new Data<>(service.create(body));
    }

    @PutMapping("/{id}")
    @PreAuthorize("@ss.hasPermi('aws:storage:edit')")
    public Data<StorageConfigResponse> update(@PathVariable long id, @RequestBody StorageConfigRequest body) {
        return new Data<>(service.update(id,body));
    }

    @GetMapping("/{id}/deletion-impact")
    @PreAuthorize("@ss.hasPermi('aws:storage:remove')")
    public Data<StorageConfigDataPurge.Impact> deletionImpact(@PathVariable long id) {
        return new Data<>(service.deletionImpact(id));
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("@ss.hasPermi('aws:storage:remove')")
    public void delete(@PathVariable long id) { service.delete(id); }

    @PostMapping("/{id}/test")
    @PreAuthorize("@ss.hasPermi('aws:storage:test')")
    public Data<StorageConnectionResult> test(@PathVariable long id) { return new Data<>(service.testConnection(id)); }

    @PostMapping("/{id}/diagnostics")
    @PreAuthorize("@ss.hasPermi('aws:storage:test')")
    public Data<StorageDiagnosticsResult> diagnose(@PathVariable long id) { return new Data<>(service.diagnoseConnection(id)); }

    @PostMapping("/{id}/cleanup")
    @PreAuthorize("@ss.hasPermi('aws:storage:test')")
    public Data<StorageConnectionResult> cleanup(@PathVariable long id) { return new Data<>(service.cleanupProbe(id)); }

    @ExceptionHandler(StorageFailure.class)
    public ResponseEntity<ErrorBody> error(StorageFailure failure, HttpServletRequest req) {
        return ResponseEntity.status(failure.status()).body(new ErrorBody(failure.code(),failure.getMessage(),
                (String) req.getAttribute("requestId"),failure.detail()));
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentTypeMismatchException.class})
    public ResponseEntity<ErrorBody> invalid(HttpServletRequest req) { return error(StorageFailure.invalid(),req); }

}
