package com.ruoyi.aws.storage;

import com.fasterxml.jackson.databind.*;
import com.ruoyi.aws.domain.*;
import com.ruoyi.aws.service.StorageFailure;
import com.ruoyi.aws.storage.S3ObjectGateway.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.regions.PartitionMetadata;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.services.s3control.model.*;

@Component
public class S3BatchChecksum {
    private static final ObjectMapper JSON = new ObjectMapper();
    private final S3ClientFactory clients;
    private final String roleName;
    private final BatchChecksumReceipts receipts;

    public S3BatchChecksum(S3ClientFactory clients,@Value("${aws.upload.batch-role-name:AwsFileCenterBatchChecksum}") String roleName,
            BatchChecksumReceipts receipts) {
        this.clients=clients;
        if (!roleName.matches("[A-Za-z0-9_+=,.@/-]{1,512}"))
            throw new IllegalArgumentException("Invalid checksum roles");
        this.roleName=roleName; this.receipts=receipts;
    }

    private static String root(FileObject f) {
        return f.getObjectKey().substring(0,f.getObjectKey().lastIndexOf("/objects/"));
    }

    public String start(AwsStorageConfig c,FileObject f,Identity head,String nonce) {
        return submit(c,f,head,nonce,null);
    }

    private String submit(AwsStorageConfig c,FileObject f,Identity head,String nonce,String previous) {
        try (var control=clients.batch(c); var s3=clients.create(c)) {
            String servicePrincipal=clients.callerPrincipal(c);
            String owner=ReservedPrefixPolicy.requireBatch(s3,c,root(f),servicePrincipal,roleName);
            String account=c.getVerifiedAccountId(), prefix=root(f)+"/.checksums/"+nonce+"-sts/", key=prefix+"manifest.csv";
            String partition=PartitionMetadata.of(EndpointPolicy.region(c.getRegion())).id();
            String bucketArn="arn:"+partition+":s3:::"+c.getBucket(),role="arn:"+partition+":iam::"+account+":role/"+roleName;
            boolean versioned=S3ObjectGateway.immutableVersion(head.version());
            String keyField=software.amazon.awssdk.utils.http.SdkHttpUtils.urlEncodeIgnoreSlashes(f.getObjectKey());
            String row=c.getBucket()+","+keyField+(versioned?","+csvField(head.version()):"")+"\n";
            String tag,version;
            try {
                var written=s3.putObject(r->r.bucket(c.getBucket()).key(key).expectedBucketOwner(account).ifNoneMatch("*")
                        .serverSideEncryption(software.amazon.awssdk.services.s3.model.ServerSideEncryption.AES256)
                        .contentType("text/csv"),RequestBody.fromString(row));
                tag=written.eTag(); version=written.versionId();
            } catch (S3Exception e) {
                if (e.statusCode()!=412) throw e;
                var observed=s3.headObject(r->r.bucket(c.getBucket()).key(key).expectedBucketOwner(account));
                tag=observed.eTag(); version=observed.versionId();
            }
            // A single-part SSE-S3 input manifest has a content MD5 ETag.
            String manifestTag=digest("MD5",row.getBytes(StandardCharsets.UTF_8));
            if (tag==null || !manifestTag.equalsIgnoreCase(S3ObjectGateway.unquote(tag))) throw new UnprovenVersion();
            var fields=new ArrayList<>(List.of(JobManifestFieldName.BUCKET,JobManifestFieldName.KEY));
            if (versioned) fields.add(JobManifestFieldName.VERSION_ID);
            ReservedPrefixPolicy.requireOwner(s3,c,key,version,owner);
            String inputVersion=version;
            String job=control.createJob(r->r.accountId(account).clientRequestToken(nonce+"-sts").confirmationRequired(false).priority(10)
                    .roleArn(role).operation(o->o.s3ComputeObjectChecksum(op->op.checksumAlgorithm("SHA256").checksumType("FULL_OBJECT")))
                    .manifest(m->m.spec(s->s.format(JobManifestFormat.S3_BATCH_OPERATIONS_CSV_20180820).fields(fields))
                            .location(l->l.objectArn(bucketArn+"/"+key).objectVersionId(inputVersion).eTag(manifestTag)))
                    .report(rep->rep.enabled(true).bucket(bucketArn).expectedBucketOwner(account).prefix(prefix+"reports")
                            .format(JobReportFormat.REPORT_CSV_20180820).reportScope(JobReportScope.ALL_TASKS))).jobId();
            if (job==null || job.isBlank()) throw new UnprovenVersion();
            receipts.seal(f,c,nonce+"-sts","JOB",new BatchChecksumReceipts.Job(job,previous,c.getBucket(),account,role,bucketArn+"/"+key,inputVersion,manifestTag,prefix+"reports",servicePrincipal));
            return job;
        }
    }

    public String poll(AwsStorageConfig c,FileObject f,Identity head,String nonce,String job) {
        var submitted=receipts.read(f,c,nonce+"-sts","JOB",BatchChecksumReceipts.Job.class);
        if (submitted==null) {
            // A legacy job did not attest its output namespace at submission. Reissue under the protected prefix.
            submit(c,f,head,nonce,job);
            return null;
        }
        try (var control=clients.batch(c); var s3=clients.create(c)) {
            String servicePrincipal=clients.callerPrincipal(c);
            String owner=ReservedPrefixPolicy.requireBatch(s3,c,root(f),servicePrincipal,roleName);
            if ((!job.equals(submitted.id()) && !job.equals(submitted.previous())) || !submitted.bucket().equals(c.getBucket())
                    || !servicePrincipal.equals(submitted.servicePrincipal()) || !submitted.account().equals(c.getVerifiedAccountId())) throw new UnprovenVersion();
            var desc=control.describeJob(r->r.accountId(c.getVerifiedAccountId()).jobId(submitted.id())).job();
            verifyDescriptor(desc,submitted);
            if (desc.status()==JobStatus.FAILED || desc.status()==JobStatus.CANCELLED) throw new IntegrityFailure();
            if (desc.status()!=JobStatus.COMPLETE) return null;
            if (desc.progressSummary()==null || !Long.valueOf(1).equals(desc.progressSummary().totalNumberOfTasks())
                    || !Long.valueOf(1).equals(desc.progressSummary().numberOfTasksSucceeded())) throw new IntegrityFailure();
            String root=submitted.reports()+"/job-"+submitted.id()+"/";
            JsonNode manifest=JSON.readTree(artifact(s3,c,f,nonce+"-sts","MANIFEST",root+"manifest.json",desc,owner));
            if (manifest==null || !manifest.isObject()) throw new IntegrityFailure();
            JsonNode rows=manifest.path("Results"), row=rows.path(0);
            String key=row.path("Key").asText();
            if (rows.size()!=1 || !row.path("TaskExecutionStatus").asText().equals("succeeded")
                    || !c.getBucket().equals(row.path("Bucket").asText()) || !key.startsWith(root+"results/")
                    || !key.substring((root+"results/").length()).matches("[A-Za-z0-9_-]+\\.csv")) throw new IntegrityFailure();
            byte[] csv=artifact(s3,c,f,nonce+"-sts","CSV",key,desc,owner);
            if (!digest("MD5",csv).equalsIgnoreCase(row.path("MD5Checksum").asText())) throw new IntegrityFailure();
            return report(new String(csv,StandardCharsets.UTF_8),c.getBucket(),f.getObjectKey(),head.version(),head.etag());
        } catch (com.fasterxml.jackson.core.JsonProcessingException malformed) {
            throw new IntegrityFailure();
        } catch (IOException interrupted) {
            throw software.amazon.awssdk.core.exception.SdkClientException.create("Checksum report transport failed",interrupted);
        }
    }

    private static void verifyDescriptor(JobDescriptor desc,BatchChecksumReceipts.Job submitted) {
        if (desc==null || !submitted.id().equals(desc.jobId()) || !submitted.role().equals(desc.roleArn())
                || desc.operation()==null || desc.operation().s3ComputeObjectChecksum()==null
                || !"SHA256".equals(desc.operation().s3ComputeObjectChecksum().checksumAlgorithmAsString())
                || !"FULL_OBJECT".equals(desc.operation().s3ComputeObjectChecksum().checksumTypeAsString())
                || desc.manifest()==null || desc.manifest().location()==null || !submitted.input().equals(desc.manifest().location().objectArn())
                || !Objects.equals(submitted.inputVersion(),desc.manifest().location().objectVersionId())
                || desc.manifest().location().eTag()==null || !submitted.inputTag().equals(S3ObjectGateway.unquote(desc.manifest().location().eTag()))
                || desc.report()==null || !Boolean.TRUE.equals(desc.report().enabled()) || !submitted.reports().equals(desc.report().prefix())
                || !submitted.account().equals(desc.report().expectedBucketOwner()) || desc.report().reportScope()!=JobReportScope.ALL_TASKS
                || !submitted.input().startsWith(desc.report().bucket()+"/")) throw new UnprovenVersion();
    }

    private byte[] artifact(S3Client s3,AwsStorageConfig c,FileObject f,String nonce,String slot,String key,JobDescriptor job,String owner) throws IOException {
        var pinned=receipts.read(f,c,nonce,slot,BatchChecksumReceipts.Artifact.class);
        if (pinned!=null && !key.equals(pinned.key())) throw new UnprovenVersion();
        try {
            var h=s3.headObject(r->r.bucket(c.getBucket()).key(key).expectedBucketOwner(c.getVerifiedAccountId())
                    .versionId(pinned==null?null:pinned.version()).ifMatch(pinned==null?null:pinned.etag()));
            if (h==null || h.eTag()==null || h.lastModified()==null || h.contentLength()==null || h.contentLength()<1 || h.contentLength()>65536
                    || h.serverSideEncryption()!=software.amazon.awssdk.services.s3.model.ServerSideEncryption.AES256
                    || job.creationTime()==null || job.terminationDate()==null || h.lastModified().isBefore(job.creationTime().truncatedTo(java.time.temporal.ChronoUnit.SECONDS))
                    // S3 publishes completion reports after recording the job's termination time.
                    // Keep the bounded publication window alongside role-only writes and sealed versions.
                    || h.lastModified().isAfter(job.terminationDate().plus(java.time.Duration.ofMinutes(15)))) throw new UnprovenVersion();
            ReservedPrefixPolicy.requireOwner(s3,c,key,h.versionId(),owner);
            if (pinned==null) {
                var inventory=s3.listObjectVersions(r->r.bucket(c.getBucket()).prefix(key).maxKeys(2).expectedBucketOwner(c.getVerifiedAccountId()));
                var versions=inventory.versions().stream().filter(v->key.equals(v.key())).toList();
                String expected=h.versionId()==null?"null":h.versionId();
                // Batch can publish an intermediate and final manifest. Pin the version observed
                // by HEAD instead of requiring the report key to have no historical versions.
                if (versions.stream().noneMatch(v->expected.equals(v.versionId()) && h.eTag().equals(v.eTag()))
                        || inventory.deleteMarkers().stream().anyMatch(v->key.equals(v.key()))) throw new UnprovenVersion();
            }
            try (var stream=s3.getObject(r->r.bucket(c.getBucket()).key(key).expectedBucketOwner(c.getVerifiedAccountId())
                    .ifMatch(h.eTag()).versionId(h.versionId()).range("bytes=0-65536"))) {
                byte[] bytes=stream.readNBytes(65537);
                if (bytes.length>65536) throw new IntegrityFailure();
                if (bytes.length!=h.contentLength() || !Objects.equals(stream.response().contentLength(),h.contentLength())) throw new EOFException("Incomplete checksum report");
                if (!h.eTag().equals(stream.response().eTag()) || !Objects.equals(h.versionId(),stream.response().versionId())) throw new UnprovenVersion();
                var evidence=new BatchChecksumReceipts.Artifact(key,h.versionId(),h.eTag(),h.contentLength(),h.lastModified().toEpochMilli(),digest("SHA-256",bytes));
                if (pinned!=null && !pinned.equals(evidence)) throw new UnprovenVersion();
                receipts.seal(f,c,nonce,slot,evidence);
                return bytes;
            }
        } catch (S3Exception response) {
            if (response.statusCode()==412 || (pinned!=null && response.statusCode()==404)) throw new UnprovenVersion();
            if (response.statusCode()==404) throw software.amazon.awssdk.core.exception.SdkClientException.create("Checksum report not available",response);
            throw response;
        }
    }

    static String digest(String algorithm,byte[] bytes) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance(algorithm).digest(bytes)); }
        catch (NoSuchAlgorithmException unavailable) { throw new IllegalStateException(unavailable); }
    }

    private static String csvField(String value) {
        if (value.chars().noneMatch(c->c==',' || c=='"' || c=='\r' || c=='\n')) return value;
        return "\""+value.replace("\"","\"\"")+"\"";
    }

    private static List<String> fields(String raw) {
        String row=raw.replaceFirst("[\\r\\n]+$","");
        List<String> fields=new ArrayList<>();
        int i=0;
        do {
            StringBuilder value=new StringBuilder();
            if (i<row.length() && row.charAt(i)=='"') {
                i++;
                while (true) {
                    if (i==row.length()) throw new IntegrityFailure();
                    char ch=row.charAt(i++);
                    if (ch!='"') { value.append(ch); continue; }
                    if (i==row.length() || row.charAt(i)!='"') break;
                    i++; value.append('"');
                }
            } else {
                while (i<row.length() && row.charAt(i)!=',') {
                    char ch=row.charAt(i++);
                    if (ch=='"' || ch=='\r' || ch=='\n') throw new IntegrityFailure();
                    value.append(ch);
                }
            }
            fields.add(value.toString());
            if (i==row.length()) return fields;
            if (row.charAt(i++)!=',' || fields.size()>=7) throw new IntegrityFailure();
        } while (true);
    }

    static String report(String row,String bucket,String key,String version,String etag) {
        String[] cells=fields(row).toArray(String[]::new);
        try {
            if (cells.length!=7 || !bucket.equals(cells[0]) || !key.equals(URLDecoder.decode(cells[1],StandardCharsets.UTF_8))
                || !(Objects.equals(version,cells[2]) || ((version==null || version.equals("null")) && cells[2].isEmpty()))
                || !cells[3].equals("succeeded")) throw new IntegrityFailure();
            var result=JSON.readTree(cells[6]);
            if (result==null || !result.isObject()) throw new IntegrityFailure();
            String reportEtag=result.has("ETag") ? result.path("ETag").asText() : result.path("etag").asText();
            if (result.has("ETag") && result.has("etag") && !result.path("ETag").asText().equals(result.path("etag").asText())) throw new IntegrityFailure();
            if (!"SHA256".equals(result.path("checksumAlgorithm").asText()) || !"FULL_OBJECT".equals(result.path("checksumType").asText())
                    || !S3ObjectGateway.unquote(etag).equals(S3ObjectGateway.unquote(reportEtag))) throw new IntegrityFailure();
            var bytes=Base64.getDecoder().decode(result.path("checksum_base64").asText());
            if (bytes.length!=32) throw new IntegrityFailure();
            return HexFormat.of().formatHex(bytes);
        } catch (IOException | IllegalArgumentException e) { throw new IntegrityFailure(); }
    }
}
