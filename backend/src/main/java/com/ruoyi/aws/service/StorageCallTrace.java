package com.ruoyi.aws.service;

import com.ruoyi.aws.domain.AwsStorageConfig;
import com.ruoyi.aws.dto.StorageDiagnosticStep;
import java.lang.reflect.*;
import java.util.List;
import software.amazon.awssdk.awscore.exception.AwsServiceException;
import software.amazon.awssdk.services.s3.S3Client;

/** Observe failed SDK calls without changing the exception type used by probe recovery. */
final class StorageCallTrace {
    private final AwsStorageConfig row;
    private final String stage;
    private RuntimeException lastFailure;
    private StorageDiagnosticStep step;
    StorageCallTrace(AwsStorageConfig row,String stage){this.row=row;this.stage=stage;}
    S3Client wrap(S3Client delegate) {
        return (S3Client)Proxy.newProxyInstance(S3Client.class.getClassLoader(),new Class<?>[]{S3Client.class},(proxy,method,args)->{
            long start=System.nanoTime();
            try { return method.invoke(delegate,args); }
            catch(InvocationTargetException wrapped) {
                Throwable cause=wrapped.getCause();
                if(cause instanceof RuntimeException failure && args!=null && args.length==1
                        && args[0] instanceof software.amazon.awssdk.core.SdkRequest) {
                    lastFailure=failure;step=describe(method.getName(),args[0],failure,start);
                }
                throw cause;
            }
        });
    }
    List<StorageDiagnosticStep> failure(RuntimeException failure) {
        // A deliberately caught 404/403 must not be blamed for a later validation failure.
        for(Throwable cause=failure;cause!=null;cause=cause.getCause())
            if(cause==lastFailure && step!=null)return List.of(step);
        return List.of();
    }
    private StorageDiagnosticStep describe(String method,Object request,RuntimeException failure,long start) {
        String operation=Character.toUpperCase(method.charAt(0))+method.substring(1);
        boolean version=field(request,"versionId")!=null;
        String action=switch(method) {
            case "headBucket","listObjectsV2","listObjects" -> "ListBucket";
            case "listObjectVersions" -> "ListBucketVersions";
            case "listMultipartUploads" -> "ListBucketMultipartUploads";
            case "listParts" -> "ListMultipartUploadParts";
            case "putObject","createMultipartUpload","uploadPart","completeMultipartUpload" -> "PutObject";
            case "getObject","headObject" -> version?"GetObjectVersion":"GetObject";
            case "deleteObject" -> version?"DeleteObjectVersion":"DeleteObject";
            case "getObjectAcl" -> version?"GetObjectVersionAcl":"GetObjectAcl";
            default -> operation;
        };
        String partition=row.getRegion()!=null&&row.getRegion().startsWith("cn-")?"aws-cn":
                row.getRegion()!=null&&row.getRegion().startsWith("us-gov-")?"aws-us-gov":"aws";
        String key=field(request,"key");
        String resource="arn:"+partition+":s3:::"+row.getBucket()+(key==null?"":"/"+key);
        return new StorageDiagnosticStep(stage,"s3:"+operation,List.of("s3:"+action),resource,"FAILED",
                StorageDependencyErrors.classify(failure),failure instanceof AwsServiceException aws?aws.requestId():null,
                "这是实际失败的 AWS 操作。核对对应 Action 和资源，以及 IAM、桶策略显式 Deny、权限边界、SCP 和端点策略；403 不等同于已证实缺少某条 Allow。",
                java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-start));
    }
    private static String field(Object request,String field) {
        try{return (String)request.getClass().getMethod(field).invoke(request);}
        catch(ReflectiveOperationException ignored){return null;}
    }
}
