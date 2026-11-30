package com.ruoyi.aws.dto;

import com.fasterxml.jackson.databind.JsonNode;
import com.ruoyi.aws.service.StorageFailure;
import java.util.*;
import static com.ruoyi.aws.dto.UploadInitiateRequest.*;

public record UploadCompleteRequest(String sha256,List<Part> parts,List<Observation> results) {
    public record Part(int partNumber,String etag) {}
    public record Observation(String attemptId,int partNumber,String outcome) {}
    public record Sign(int partNumber,List<Observation> results) {
        public static Sign parse(JsonNode body) { return new Sign(part(body),observations(body)); }
    }

    public static List<Observation> observations(JsonNode body) {
        if (body == null || !body.has("results")) return List.of();
        var results = new ArrayList<Observation>();
        for (var value : array(body,"results")) {
            String attempt = text(value,"attemptId"), outcome = text(value,"outcome");
            if (!attempt.matches("[0-9a-f-]{36}") || !Set.of("SUCCEEDED","FAILED").contains(outcome))
                throw StorageFailure.invalidMetadata();
            results.add(new Observation(attempt,part(value),outcome));
        }
        return List.copyOf(results);
    }

    public static UploadCompleteRequest parse(JsonNode body) {
        var parts = new ArrayList<Part>();
        for (var value : array(body,"parts")) {
            String tag = text(value,"etag");
            String opaque = tag.startsWith("\"") && tag.endsWith("\"") && tag.length()>=2
                    ? tag.substring(1,tag.length()-1) : tag;
            if (tag.length()>256 || opaque.isEmpty() || !opaque.chars().allMatch(c->c>=0x21 && c<=0x7e && c!='"')) throw StorageFailure.invalidMetadata();
            parts.add(new Part(part(value),tag));
        }
        if (parts.isEmpty()) throw StorageFailure.invalidMetadata();
        return new UploadCompleteRequest(text(body,"sha256"),List.copyOf(parts),observations(body));
    }

    private static int part(JsonNode value) {
        long n = number(value,"partNumber",1);
        if (n>10000) throw StorageFailure.invalidMetadata();
        return (int)n;
    }
    private static JsonNode array(JsonNode body,String key) {
        var node = body == null ? null : body.get(key);
        if (node == null || !node.isArray() || node.size()>10000) throw StorageFailure.invalidMetadata();
        return node;
    }
}
