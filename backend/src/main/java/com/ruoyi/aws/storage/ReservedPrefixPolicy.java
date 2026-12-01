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
        String partition=software.amazon.awssdk.regions.PartitionMetadata.of(EndpointPolicy.region(c.getRegion())).id();
        String bucket="arn:"+partition+":s3:::"+c.getBucket()+"/";
        try {
            var document=JSON.readTree(policy);
            var statements=document.path("Statement");
            for (var rule:statements.isArray()?statements:List.of(statements)) {
                if (!"Deny".equals(rule.path("Effect").asText()) || !"*".equals(rule.path("Principal").asText())) continue;
                var principals=exactPrincipals(document,rule);
                if (principals.size()!=1) continue;
                String principal=principals.iterator().next();
                if (!IamPrincipal.matches(principal,partition,verifiedAccount,"user")
                        && !IamPrincipal.matches(principal,partition,verifiedAccount,"role")) continue;
                var actions=strings(rule.path("Action"));
                var paths=strings(rule.path("Resource"));
                if (actions.containsAll(MUTATIONS) && (paths.contains(bucket+key.substring(0,boundary)+namespace+"*")
                        || paths.contains(bucket+"*"+namespace+"*"))) return true;
            }
        } catch (com.fasterxml.jackson.core.JsonProcessingException invalid) { return false; }
        return false;
    }

    static String requireBatch(S3Client s3,AwsStorageConfig c,String root,String servicePrincipal,String batchRole) {
        String owner=c.getVerifiedAccountId();
        if (owner==null || servicePrincipal==null) throw new S3ObjectGateway.UnprovenVersion();
        boolean bucketOwnsObjects=false;
        try {
            var controls=s3.getBucketOwnershipControls(r->r.bucket(c.getBucket()).expectedBucketOwner(owner));
            bucketOwnsObjects=controls!=null && controls.ownershipControls()!=null && controls.ownershipControls().rules().size()==1
                    && controls.ownershipControls().rules().getFirst().objectOwnership()==software.amazon.awssdk.services.s3.model.ObjectOwnership.BUCKET_OWNER_ENFORCED;
        } catch (S3Exception unavailable) {
            if (unavailable.statusCode()!=404 && unavailable.statusCode()!=403) throw unavailable;
        }
        var response=s3.getBucketPolicy(r->r.bucket(c.getBucket()).expectedBucketOwner(owner));
        if (response==null || response.policy()==null) throw new S3ObjectGateway.UnprovenVersion();
        String partition=software.amazon.awssdk.regions.PartitionMetadata.of(EndpointPolicy.region(c.getRegion())).id();
        String bucket="arn:"+partition+":s3:::"+c.getBucket()+"/";
        String principal="arn:"+partition+":iam::"+owner+":";
        String batchPrincipal=principal+"role/"+batchRole;
        if (!IamPrincipal.matches(servicePrincipal,partition,owner,"user")) throw new S3ObjectGateway.UnprovenVersion();
        boolean namespace=false,reports=false;
        try {
            var document=JSON.readTree(response.policy());
            var statements=document.path("Statement");
            for (var rule:statements.isArray()?statements:List.of(statements)) {
                if (!"Deny".equals(rule.path("Effect").asText()) || !"*".equals(rule.path("Principal").asText())
                        || !strings(rule.path("Action")).containsAll(MUTATIONS)) continue;
                var roles=exactPrincipals(document,rule);
                var paths=strings(rule.path("Resource"));
                namespace|=roles.equals(Set.of(servicePrincipal,batchPrincipal))
                        && covers(paths,bucket,root,"/.checksums/*");
                reports|=roles.equals(Set.of(batchPrincipal)) && covers(paths,bucket,root,"/.checksums/*/reports/*");
            }
        } catch (com.fasterxml.jackson.core.JsonProcessingException malformed) { throw new S3ObjectGateway.UnprovenVersion(); }
        if (!namespace || !reports) throw new S3ObjectGateway.UnprovenVersion();
        if (bucketOwnsObjects) return null;
        var acl=s3.getBucketAcl(r->r.bucket(c.getBucket()).expectedBucketOwner(owner));
        if (acl==null || acl.owner()==null || acl.owner().id()==null || acl.owner().id().isBlank()) throw new S3ObjectGateway.UnprovenVersion();
        return acl.owner().id();
    }

    static void requireOwner(S3Client s3,AwsStorageConfig c,String key,String version,String expectedCanonicalOwner) {
        if (expectedCanonicalOwner==null) return;
        var acl=s3.getObjectAcl(r->r.bucket(c.getBucket()).expectedBucketOwner(c.getVerifiedAccountId()).key(key).versionId(version));
        if (acl==null || acl.owner()==null || !expectedCanonicalOwner.equals(acl.owner().id())) throw new S3ObjectGateway.UnprovenVersion();
    }

    private static Set<String> exactPrincipals(JsonNode document,JsonNode rule) {
        var condition=rule.path("Condition");
        boolean arnOperator=condition.has("ArnNotEquals");
        var operator=condition.path(arnOperator ? "ArnNotEquals" : "StringNotEquals");
        if (condition.size()!=1 || operator.size()!=1) return Set.of();
        var values=operator.path("aws:PrincipalArn");
        var result=new HashSet<String>();
        for (var item:values.isArray() ? values : List.of(values)) {
            if (!item.isTextual()) return Set.of();
            String value=item.textValue();
            // ARN operators recognize wildcard patterns. StringNotEquals compares literal characters.
            if (arnOperator && (value.contains("*") || value.contains("?"))) return Set.of();
            if (value.contains("${")) {
                if (!"2012-10-17".equals(document.path("Version").asText())) return Set.of();
                value=decodePolicyLiterals(value);
                if (value==null) return Set.of();
            }
            result.add(value);
        }
        return result;
    }

    private static String decodePolicyLiterals(String value) {
        var decoded=new StringBuilder();
        int cursor=0;
        for (int start=value.indexOf("${"); start>=0; start=value.indexOf("${",cursor)) {
            if (start+3>=value.length() || value.charAt(start+3)!='}') return null;
            char literal=value.charAt(start+2);
            if (literal!='$' && literal!='*' && literal!='?') return null;
            decoded.append(value,cursor,start).append(literal);
            cursor=start+4;
        }
        return decoded.append(value,cursor,value.length()).toString();
    }

    private static boolean covers(Set<String> resources,String bucket,String root,String suffix) {
        return resources.contains(bucket+root+suffix) || resources.contains(bucket+"*"+suffix);
    }

    private static Set<String> strings(JsonNode node) {
        if (node.isTextual()) return Set.of(node.textValue());
        var values=new HashSet<String>();
        if (node.isArray()) for (var item:node) if (item.isTextual()) values.add(item.textValue());
        return values;
    }
}
