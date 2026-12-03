package com.ruoyi.aws.service;

import com.ruoyi.aws.domain.AwsStorageConfig;
import com.ruoyi.aws.mapper.AwsStorageConfigMapper.ProbePrefix;
import com.ruoyi.aws.storage.S3ClientFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionException;
import java.util.List;
import java.util.concurrent.Semaphore;
import com.ruoyi.aws.dto.StorageDiagnosticStep;
import java.util.ArrayList;

@Component
class StorageConnectionCheck {
    record Outcome(String message, String accountId, List<StorageDiagnosticStep> steps) {
        Outcome(String message,String accountId){this(message,accountId,List.of());}
        boolean success() { return message.equals("REACHABLE_READ_ONLY") || message.equals("CAPABILITY_VERIFIED") || message.equals("CLEANUP_SUCCEEDED"); }
    }
    private final S3ClientFactory clients;
    private final StorageProbeVerifier probes;
    private final Semaphore slots = new Semaphore(16);

    StorageConnectionCheck(S3ClientFactory clients, StorageProbeVerifier probes) {
        this.clients = clients;
        this.probes = probes;
    }

    Outcome test(AwsStorageConfig row, StorageProbeVerifier.Deadline deadline) {
        if (!slots.tryAcquire()) throw StorageFailure.unavailable();
        var steps=new ArrayList<StorageDiagnosticStep>();
        String partition=row.getRegion()!=null && row.getRegion().startsWith("cn-")?"aws-cn":row.getRegion()!=null && row.getRegion().startsWith("us-gov-")?"aws-us-gov":"aws";
        String resource="arn:"+partition+":s3:::"+row.getBucket();
        long stageStarted=System.nanoTime();
        try (var s3 = clients.create(row)) {
            StorageProbeCalls.headBucket(s3,row,deadline);
            steps.add(diagnostic(0,resource,"PASSED",null,stageStarted));stageStarted=System.nanoTime();
            String account = clients.accountId(row,deadline.call());
            if (row.getVerifiedAccountId() != null && !row.getVerifiedAccountId().equals(account)) {
                steps.add(new StorageDiagnosticStep("AWS 身份核对","sts:GetCallerIdentity",List.of(),"当前访问凭证","FAILED","ACCOUNT_MISMATCH",null,"当前凭证所属账号与已绑定存储账号不一致，请使用原账号凭证。",elapsed(stageStarted)));
                skipped(steps,resource);return new Outcome("CONFIGURATION_ERROR",null,List.copyOf(steps));
            }
            steps.add(diagnostic(1,resource,"PASSED",null,stageStarted));stageStarted=System.nanoTime();
            probes.preflight(s3,row,account,deadline);
            steps.add(diagnostic(2,resource,"PASSED",null,stageStarted));
            return new Outcome("REACHABLE_READ_ONLY", account,List.copyOf(steps));
        } catch (DataAccessException | TransactionException outage) {
            throw outage;
        } catch (RuntimeException failure) {
            String code=StorageDependencyErrors.classify(failure);
            if(steps.size()<3)steps.add(diagnostic(steps.size(),resource,"FAILED",failure,stageStarted));
            skipped(steps,resource);
            return new Outcome(code,null,List.copyOf(steps));
        } finally {
            slots.release();
        }
    }

    private static long elapsed(long start){return java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-start);}
    private static void skipped(List<StorageDiagnosticStep> steps,String resource){while(steps.size()<3)steps.add(diagnostic(steps.size(),resource,"SKIPPED",null,0));}
    private static StorageDiagnosticStep diagnostic(int index,String resource,String status,RuntimeException failure,long started){
        String[] names={"连接与桶访问","AWS 身份核对","项目版本目录读取"};
        String[] operations={"s3:HeadBucket","sts:GetCallerIdentity","s3:ListObjectVersions"};
        List<String> actions=index==0?List.of("s3:ListBucket"):index==2?List.of("s3:ListBucketVersions"):List.of();
        String code=failure==null?null:StorageDependencyErrors.classify(failure),requestId=null;
        if(failure instanceof software.amazon.awssdk.awscore.exception.AwsServiceException aws)requestId=aws.requestId();
        String guidance="PASSED".equals(status)?"本项只读请求通过，不代表上传、删除或校验权限已通过。":"前序检查未通过，本项未执行。";
        if(failure!=null)guidance=switch(code){
            case "FORBIDDEN" -> index==1?"GetCallerIdentity 本身不要求额外 IAM 授权；请核对凭证和 STS 网络访问限制。":"请核对对应 Action 与桶 ARN，以及 IAM 策略、桶策略显式 Deny、权限边界、SCP 和 VPC 端点策略。403 不能单独证明某一项 IAM Allow 缺失。";
            case "INVALID_CREDENTIALS" -> "检查 Access Key/Secret Key 是否成对、是否已停用，以及系统时间；不要通过追加 S3 权限修复无效凭证。";
            case "TIMEOUT","DNS_ERROR","NETWORK_ERROR" -> "检查服务器到 S3/STS 区域端点的 DNS、代理、防火墙、TLS 和网络连接；这是连接异常，不是已证实的权限缺失。";
            case "NOT_FOUND" -> "确认 Bucket 名称、Region 和端点；部分 S3 接口会用通用错误隐藏桶是否存在。";
            default -> "检查 Region、端点、账号和服务端配置，并查看请求编号对应的服务端日志。";
        };
        return new StorageDiagnosticStep(names[index],operations[index],actions,index==1?"当前访问凭证":resource,status,code,requestId,guidance,started==0?0:elapsed(started));
    }

    Outcome verify(AwsStorageConfig previous, AwsStorageConfig candidate, String proof, String operation,
                   String proposedRoot, StorageProbeVerifier.Deadline deadline) {
        return verify(previous,candidate,proof,operation,proposedRoot,null,deadline);
    }

    Outcome verify(AwsStorageConfig previous, AwsStorageConfig candidate, String proof, String operation,
                   String proposedRoot, List<ProbePrefix> scope,
                   StorageProbeVerifier.Deadline deadline) {
        if (!slots.tryAcquire()) throw StorageFailure.unavailable();
        var trace=new StorageCallTrace(candidate,"项目存储能力校验");
        try (var s3 = trace.wrap(clients.create(candidate))) {
            StorageProbeCalls.headBucket(s3,candidate,deadline);
            var progress = probes.store.progress(previous,proof);
            String original = progress == null ? previous.getVerifiedAccountId() : progress.account();
            if (original == null) original = clients.accountId(previous,deadline.call());
            String account = clients.accountId(candidate,deadline.call());
            if (!account.equals(original)) return new Outcome("ACCOUNT_MISMATCH",null);
            var capabilityProgress = progress != null && progress.accountOnly() ? null : progress;
            probes.verify(s3,candidate,account,proof,operation,proposedRoot,scope,capabilityProgress,deadline);
            return new Outcome("CAPABILITY_VERIFIED",account);
        } catch (DataAccessException | TransactionException outage) {
            throw outage;
        } catch (RuntimeException failure) {
            return new Outcome(StorageDependencyErrors.classify(failure),null,trace.failure(failure));
        } finally {
            slots.release();
        }
    }

    Outcome recover(AwsStorageConfig observed, AwsStorageConfig candidate, String proof, StorageProbeVerifier.Deadline deadline) {
        if (!slots.tryAcquire()) throw StorageFailure.unavailable();
        var trace=new StorageCallTrace(observed,"历史探针清理");
        try {
            var lease = probes.store.claim(observed,proof,candidate != null);
            try {
                // Only credentials may come from the candidate. Always use the freshly fenced routing snapshot.
                var row = lease.row;
                if (candidate != null) {
                    row.setAccessKeyCiphertext(candidate.getAccessKeyCiphertext());
                    row.setSecretKeyCiphertext(candidate.getSecretKeyCiphertext());
                }
                String account = clients.accountId(row,deadline.call());
                if (!account.equals(lease.data.account)) throw StorageFailure.conflict();
                try (var s3 = trace.wrap(clients.create(row))) {
                    // An independently authorized replacement may clean the old key but cannot inherit its checks.
                    boolean restart = candidate != null && !java.util.Objects.equals(lease.data.proof,proof);
                    if (!probes.recover(s3,lease,restart,deadline)) return new Outcome("CLEANUP_TOMBSTONE",null);
                }
                return new Outcome("CLEANUP_SUCCEEDED",account);
            } catch (RuntimeException failed) {
                lease.release();
                throw failed;
            }
        } catch (DataAccessException | TransactionException outage) {
            throw outage;
        } catch (RuntimeException failure) {
            return new Outcome("CLEANUP_" + StorageDependencyErrors.classify(failure),null,trace.failure(failure));
        } finally {
            slots.release();
        }
    }

    boolean ready(AwsStorageConfig row,String proof) {
        var progress = probes.store.progress(row,proof);
        return progress != null && !progress.accountOnly() && progress.done();
    }

    void consume(AwsStorageConfig row,String proof) { probes.store.consume(row,proof); }
}
