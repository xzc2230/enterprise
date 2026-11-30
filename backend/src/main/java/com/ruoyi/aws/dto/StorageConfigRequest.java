package com.ruoyi.aws.dto;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.ruoyi.aws.domain.AwsValues.EnabledStatus;
import com.ruoyi.aws.domain.AwsValues.Provider;

/** Input only. Object identity supplies equals/hashCode/toString without inspecting credentials. */
public class StorageConfigRequest {
    public String name;
    public String region;
    public String bucket;
    public Provider provider;
    public String endpoint;
    public String kmsKeyId;
    public Boolean pathStyleAccess;
    public Boolean verifyCleanupAccess;
    public EnabledStatus status;
    @JsonProperty(access = JsonProperty.Access.WRITE_ONLY)
    public String accessKey;
    @JsonProperty(access = JsonProperty.Access.WRITE_ONLY)
    public String secretKey;
    private boolean unknownFields;

    public boolean hasUnknownFields() { return unknownFields; }

    @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
    public static StorageConfigRequest parse(ObjectNode input) {
        var request = new StorageConfigRequest();
        input.fields().forEachRemaining(field -> {
            JsonNode value = field.getValue();
            switch (field.getKey()) {
                case "name" -> request.name = string(value);
                case "region" -> request.region = string(value);
                case "bucket" -> request.bucket = string(value);
                case "endpoint" -> request.endpoint = string(value);
                case "kmsKeyId" -> request.kmsKeyId = string(value);
                case "accessKey" -> request.accessKey = string(value);
                case "secretKey" -> request.secretKey = string(value);
                case "provider" -> {
                    if (!"AWS_S3".equals(string(value))) throw invalid();
                    request.provider = Provider.AWS_S3;
                }
                case "status" -> request.status = switch (string(value)) {
                    case "ENABLED" -> EnabledStatus.ENABLED;
                    case "DISABLED" -> EnabledStatus.DISABLED;
                    default -> throw invalid();
                };
                case "verifyCleanupAccess" -> {
                    if (!value.isBoolean()) throw invalid();
                    request.verifyCleanupAccess = value.booleanValue();
                }
                case "pathStyleAccess" -> {
                    if (!value.isBoolean()) throw invalid();
                    request.pathStyleAccess = value.booleanValue();
                }
                default -> request.unknownFields = true;
            }
        });
        return request;
    }

    private static String string(JsonNode value) {
        if (!value.isTextual()) throw invalid();
        return value.textValue();
    }

    private static IllegalArgumentException invalid() { return new IllegalArgumentException("Invalid storage field"); }
}
