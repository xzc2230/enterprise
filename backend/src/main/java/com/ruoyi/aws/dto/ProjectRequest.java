package com.ruoyi.aws.dto;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.ruoyi.aws.domain.AwsValues.EnabledStatus;
import java.time.LocalDate;

/** Shared fields are validated against the create or edit contract by the service. */
public record ProjectRequest(String merchantNo, String projectCode, String projectName, Long storageConfigId,
                             String currency, EnabledStatus status, LocalDate currencyEffectiveFrom) {
    @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
    public static ProjectRequest parse(ObjectNode body) {
        var fields = java.util.Set.of("merchantNo","projectCode","projectName","storageConfigId","currency",
                "status","currencyEffectiveFrom");
        body.fields().forEachRemaining(field -> {
            if (!fields.contains(field.getKey())) throw new IllegalArgumentException("Unknown project field");
            JsonNode value = field.getValue();
            if ("storageConfigId".equals(field.getKey()) ? !value.isIntegralNumber() || !value.canConvertToLong()
                    : !value.isTextual()) throw new IllegalArgumentException("Invalid project field");
        });
        return new ProjectRequest(string(body,"merchantNo"),string(body,"projectCode"),string(body,"projectName"),
                body.has("storageConfigId") ? body.get("storageConfigId").longValue() : null, string(body,"currency"),
                body.has("status") ? EnabledStatus.valueOf(string(body,"status")) : null,
                body.has("currencyEffectiveFrom") ? LocalDate.parse(string(body,"currencyEffectiveFrom")) : null);
    }
    private static String string(ObjectNode body, String name) { return body.path(name).textValue(); }
}
