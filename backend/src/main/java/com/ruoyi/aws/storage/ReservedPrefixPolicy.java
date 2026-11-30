package com.ruoyi.aws.storage;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ruoyi.aws.domain.AwsStorageConfig;
import java.util.*;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.S3Exception;

/** Recognizes the exclusive-writer Deny deployed on the application's object namespaces. */
public final class ReservedPrefixPolicy {
    private static final ObjectMapper JSON=new ObjectMapper();
    private static final Set<String> MUTATIONS=Set.of("s3:PutObject","s3:DeleteObject","s3:DeleteObjectVersion",
            "s3:ReplicateObject","s3:ReplicateDelete","s3:RestoreObject");
    private ReservedPrefixPolicy() {}

    static void require(S3Client s3,AwsStorageConfig config,String key) {
        try {
            String policy=s3.getBucketPolicy(r->r.bucket(config.getBucket()).expectedBucketOwner(config.getVerifiedAccountId())).policy();
            if (!protects(policy,config,key)) throw new S3ObjectGateway.UnprovenVersion();
        } catch (S3Exception response) {
            if (response.statusCode()==403 || response.statusCode()==404) {
                var denied=new S3ObjectGateway.UnprovenVersion();
                denied.initCause(response);
                throw denied;
            }
            throw response;
        }
    }

    static boolean protects(String policy,AwsStorageConfig c,String key) {
        return protects(policy,c,key,c.getVerifiedAccountId());
    }

    public static boolean protects(String policy,AwsStorageConfig c,String key,String verifiedAccount) {
        if (policy==null || verifiedAccount==null) return false;
        String namespace=key.contains("/.file-center/published/") ? "/.file-center/published/" : "/objects/";
        int boundary=key.lastIndexOf(namespace);
        if (boundary<0) return false;
        String partition=c.getRegion().startsWith("cn-")?"aws-cn":c.getRegion().startsWith("us-gov-")?"aws-us-gov":"aws";
        String bucket="arn:"+partition+":s3:::"+c.getBucket()+"/";
        String account="arn:"+partition+":iam::"+verifiedAccount+":";
        try {
            var statements=JSON.readTree(policy).path("Statement");
            for (var rule:statements.isArray()?statements:List.of(statements)) {
                if (!"Deny".equals(rule.path("Effect").asText()) || !"*".equals(rule.path("Principal").asText())) continue;
                var condition=rule.path("Condition");
                var except=condition.path("ArnNotEquals");
                String principal=except.path("aws:PrincipalArn").asText();
                if (condition.size()!=1 || except.size()!=1 || !principal.startsWith(account) || principal.contains("*")
                        || principal.contains("?") || principal.contains("${")
                        || !(principal.substring(account.length()).matches("(role|user)/[A-Za-z0-9_+=,.@/-]+"))) continue;
                var actions=strings(rule.path("Action"));
                var paths=strings(rule.path("Resource"));
                if (actions.containsAll(MUTATIONS) && (paths.contains(bucket+key.substring(0,boundary)+namespace+"*")
                        || paths.contains(bucket+"*"+namespace+"*"))) return true;
            }
        } catch (com.fasterxml.jackson.core.JsonProcessingException invalid) { return false; }
        return false;
    }

    private static Set<String> strings(JsonNode node) {
        if (node.isTextual()) return Set.of(node.textValue());
        var values=new HashSet<String>();
        if (node.isArray()) for (var item:node) if (item.isTextual()) values.add(item.textValue());
        return values;
    }
}
