package com.ruoyi.aws.domain;

import com.ruoyi.aws.domain.AwsValues.TaskStatus;
import java.time.Instant;
import java.time.LocalDate;

public class FileOperationTask extends AuditedRow {
    private Long id;
    private String merchantNo;
    private Long projectId;
    private String taskType;
    private String operation;
    private String subjectId;
    private Long businessId;
    private String keyHash;
    private String payloadHash;
    private String payload;
    private TaskStatus status;
    private Integer attempts;
    private Long claimVersion;
    private Instant nextRetryAt;
    private Instant leaseUntil;
    private String errorSummary;
    private String result;
    private Instant occurredAt;
    private LocalDate effectiveMonth;
    private String currency;
    private String uploadSessionHash;
    private Integer partNumber;
    private String attemptId;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getMerchantNo() {
        return merchantNo;
    }

    public void setMerchantNo(String merchantNo) {
        this.merchantNo = merchantNo;
    }

    public Long getProjectId() {
        return projectId;
    }

    public void setProjectId(Long projectId) {
        this.projectId = projectId;
    }

    public String getTaskType() {
        return taskType;
    }

    public void setTaskType(String taskType) {
        this.taskType = taskType;
    }

    public String getOperation() {
        return operation;
    }

    public void setOperation(String operation) {
        this.operation = operation;
    }

    public String getSubjectId() {
        return subjectId;
    }

    public void setSubjectId(String subjectId) {
        this.subjectId = subjectId;
    }

    public Long getBusinessId() {
        return businessId;
    }

    public void setBusinessId(Long businessId) {
        this.businessId = businessId;
    }

    public String getKeyHash() {
        return keyHash;
    }

    public void setKeyHash(String keyHash) {
        this.keyHash = keyHash;
    }

    public String getPayloadHash() {
        return payloadHash;
    }

    public void setPayloadHash(String payloadHash) {
        this.payloadHash = payloadHash;
    }

    public String getPayload() {
        return payload;
    }

    public void setPayload(String payload) {
        this.payload = payload;
    }

    public TaskStatus getStatus() {
        return status;
    }

    public void setStatus(TaskStatus status) {
        this.status = status;
    }

    public Integer getAttempts() {
        return attempts;
    }

    public void setAttempts(Integer attempts) {
        this.attempts = attempts;
    }

    public Long getClaimVersion() {
        return claimVersion;
    }

    public void setClaimVersion(Long claimVersion) {
        this.claimVersion = claimVersion;
    }

    public Instant getNextRetryAt() {
        return nextRetryAt;
    }

    public void setNextRetryAt(Instant nextRetryAt) {
        this.nextRetryAt = nextRetryAt;
    }

    public Instant getLeaseUntil() {
        return leaseUntil;
    }

    public void setLeaseUntil(Instant leaseUntil) {
        this.leaseUntil = leaseUntil;
    }

    public String getErrorSummary() {
        return errorSummary;
    }

    public void setErrorSummary(String errorSummary) {
        this.errorSummary = errorSummary;
    }

    public String getResult() {
        return result;
    }

    public void setResult(String result) {
        this.result = result;
    }

    public Instant getOccurredAt() {
        return occurredAt;
    }

    public void setOccurredAt(Instant occurredAt) {
        this.occurredAt = occurredAt;
    }

    public LocalDate getEffectiveMonth() {
        return effectiveMonth;
    }

    public void setEffectiveMonth(LocalDate effectiveMonth) {
        this.effectiveMonth = effectiveMonth;
    }

    public String getCurrency() {
        return currency;
    }

    public void setCurrency(String currency) {
        this.currency = currency;
    }

    public String getUploadSessionHash() {
        return uploadSessionHash;
    }

    public void setUploadSessionHash(String uploadSessionHash) {
        this.uploadSessionHash = uploadSessionHash;
    }

    public Integer getPartNumber() {
        return partNumber;
    }

    public void setPartNumber(Integer partNumber) {
        this.partNumber = partNumber;
    }

    public String getAttemptId() {
        return attemptId;
    }

    public void setAttemptId(String attemptId) {
        this.attemptId = attemptId;
    }
}
