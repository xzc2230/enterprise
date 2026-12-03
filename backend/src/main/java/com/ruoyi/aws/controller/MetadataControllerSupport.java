package com.ruoyi.aws.controller;

import com.ruoyi.aws.service.StorageFailure;
import com.ruoyi.aws.dto.MetadataId;
import com.ruoyi.aws.controller.AwsStorageConfigController.ErrorBody;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.ServletRequestBindingException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

abstract class MetadataControllerSupport {
    public record Target(@MetadataId Long targetFolderId) {}

    static long requiredId(Long id) {
        if (id == null || id < 1) throw StorageFailure.invalidMetadata();
        return id;
    }

    StorageFailure missingResource() { return StorageFailure.metadataMissing(); }

    @ExceptionHandler(StorageFailure.class)
    public ResponseEntity<ErrorBody> error(StorageFailure failure, HttpServletRequest request) {
        if (failure.status() == org.springframework.http.HttpStatus.NOT_FOUND) failure = missingResource();
        return ResponseEntity.status(failure.status()).body(new ErrorBody(failure.code(),failure.getMessage(),
                (String)request.getAttribute("requestId"),failure.detail()));
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentTypeMismatchException.class,
            ServletRequestBindingException.class})
    public ResponseEntity<ErrorBody> invalid(HttpServletRequest request) {
        return error(StorageFailure.invalidMetadata(),request);
    }

    @ExceptionHandler(DuplicateKeyException.class)
    public ResponseEntity<ErrorBody> collision(HttpServletRequest request) {
        return error(StorageFailure.metadataConflict(),request);
    }
}
