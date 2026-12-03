package com.ruoyi.aws.controller;

import com.ruoyi.aws.dto.ProjectRequest;
import com.ruoyi.aws.dto.ProjectResponse;
import com.ruoyi.aws.service.AwsProjectService;
import com.ruoyi.aws.service.StorageFailure;
import com.ruoyi.aws.controller.AwsStorageConfigController.Data;
import com.ruoyi.aws.controller.AwsStorageConfigController.ErrorBody;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestController
@RequestMapping("/api/aws/projects")
public class AwsProjectController {
    private final AwsProjectService projects;
    public AwsProjectController(AwsProjectService projects) { this.projects = projects; }

    @GetMapping
    @PreAuthorize("@ss.hasPermi('aws:project:list')")
    public Data<AwsProjectService.Page> list(@RequestParam(required=false) String merchantNo,
                                             @RequestParam(defaultValue="1") int page,
                                             @RequestParam(defaultValue="20") int pageSize) {
        return new Data<>(projects.list(merchantNo,page,pageSize));
    }

    @GetMapping("/{id}")
    @PreAuthorize("@ss.hasPermi('aws:project:list')")
    public Data<ProjectResponse> get(@PathVariable long id) { return new Data<>(projects.get(id)); }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("@ss.hasPermi('aws:project:add')")
    public Data<ProjectResponse> create(@RequestBody ProjectRequest request) {
        return new Data<>(projects.createProject(request));
    }

    @PutMapping("/{id}")
    @PreAuthorize("@ss.hasPermi('aws:project:edit')")
    public Data<ProjectResponse> update(@PathVariable long id, @RequestBody ProjectRequest request) {
        return new Data<>(projects.update(id,request));
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("@ss.hasPermi('aws:project:remove')")
    public void delete(@PathVariable long id) { projects.delete(id); }

    @ExceptionHandler(StorageFailure.class)
    public ResponseEntity<ErrorBody> error(StorageFailure failure, HttpServletRequest request) {
        return ResponseEntity.status(failure.status()).body(new ErrorBody(failure.code(),failure.getMessage(),
                (String)request.getAttribute("requestId"),failure.detail()));
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentTypeMismatchException.class})
    public ResponseEntity<ErrorBody> invalid(HttpServletRequest request) { return error(StorageFailure.invalidProject(),request); }
}
