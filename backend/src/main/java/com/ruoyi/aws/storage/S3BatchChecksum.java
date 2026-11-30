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
    public S3BatchChecksum(S3ClientFactory clients,@Value("${aws.upload.batch-role-name:AwsFileCenterBatchChecksum}") String roleName) {
        this.clients=clients;
        if (!roleName.matches("[A-Za-z0-9_+=,.@/-]{1,512}")) throw new IllegalArgumentException("Invalid checksum role");
        this.roleName=roleName;
    }

    private static String prefix(FileObject f,String nonce) {
        return f.getObjectKey().substring(0,f.getObjectKey().lastIndexOf("/objects/"))+"/.checksums/"+nonce+"/";
    }

    /** Stable manifest ETag and request token make an ambiguous CreateJob response retriable. */
    public String start(AwsStorageConfig c,FileObject f,Identity head,String nonce) {
        try (var control=clients.batch(c); var s3=clients.create(c)) {
            String account=c.getVerifiedAccountId(), prefix=prefix(f,nonce), key=prefix+"manifest.csv";
            String partition=PartitionMetadata.of(EndpointPolicy.region(c.getRegion())).id();
            String bucketArn="arn:"+partition+":s3:::"+c.getBucket();
            boolean versioned=head.version()!=null && !head.version().equals("null");
            String row=c.getBucket()+","+f.getObjectKey()+(versioned?","+head.version():"")+"\n";
            String tag;
            try {
                tag=s3.putObject(r->r.bucket(c.getBucket()).key(key).expectedBucketOwner(account).ifNoneMatch("*")
                        .contentType("text/csv"),RequestBody.fromString(row)).eTag();
            } catch (S3Exception e) {
                if (e.statusCode()!=412) throw e;
                tag=s3.headObject(r->r.bucket(c.getBucket()).key(key).expectedBucketOwner(account)).eTag();
            }
            var fields=new ArrayList<>(List.of(JobManifestFieldName.BUCKET,JobManifestFieldName.KEY));
            if (versioned) fields.add(JobManifestFieldName.VERSION_ID);
            String manifestTag=S3ObjectGateway.unquote(tag);
            return control.createJob(r->r.accountId(account).clientRequestToken(nonce).confirmationRequired(false).priority(10)
                    .roleArn("arn:"+partition+":iam::"+account+":role/"+roleName)
                    .operation(o->o.s3ComputeObjectChecksum(op->op.checksumAlgorithm("SHA256").checksumType("FULL_OBJECT")))
                    .manifest(m->m.spec(s->s.format(JobManifestFormat.S3_BATCH_OPERATIONS_CSV_20180820).fields(fields))
                            .location(l->l.objectArn(bucketArn+"/"+key).eTag(manifestTag)))
                    .report(rep->rep.enabled(true).bucket(bucketArn).expectedBucketOwner(account).prefix(prefix+"reports")
                            .format(JobReportFormat.REPORT_CSV_20180820).reportScope(JobReportScope.ALL_TASKS))).jobId();
        }
    }
    public String poll(AwsStorageConfig c,FileObject f,Identity head,String nonce,String job) {
        try (var control=clients.batch(c); var s3=clients.create(c)) {
            var desc=control.describeJob(r->r.accountId(c.getVerifiedAccountId()).jobId(job)).job();
            if (desc.status()==JobStatus.FAILED || desc.status()==JobStatus.CANCELLED) throw new IntegrityFailure();
            if (desc.status()!=JobStatus.COMPLETE) return null;
            String root=prefix(f,nonce)+"reports/job-"+job+"/";
            JsonNode manifest=JSON.readTree(metadata(s3,c,root+"manifest.json"));
            JsonNode rows=manifest.path("Results"), row=rows.path(0);
            String key=row.path("Key").asText();
            if (rows.size()!=1 || !row.path("TaskExecutionStatus").asText().equals("succeeded")
                    || !c.getBucket().equals(row.path("Bucket").asText()) || !key.startsWith(root+"results/")
                    || !key.substring((root+"results/").length()).matches("[A-Za-z0-9_-]+\\.csv")) throw new IntegrityFailure();
            byte[] csv=metadata(s3,c,key);
            if (!HexFormat.of().formatHex(MessageDigest.getInstance("MD5").digest(csv))
                    .equalsIgnoreCase(row.path("MD5Checksum").asText())) throw new IntegrityFailure();
            return report(new String(csv,StandardCharsets.UTF_8),c.getBucket(),f.getObjectKey(),head.version(),head.etag());
        } catch (IOException | NoSuchAlgorithmException e) { throw new IntegrityFailure(); }
    }

    // Reads only bounded job-control artifacts in the reserved checksum prefix.
    private static byte[] metadata(S3Client s3,AwsStorageConfig c,String key) throws IOException {
        try (var stream=s3.getObject(r->r.bucket(c.getBucket()).key(key).expectedBucketOwner(c.getVerifiedAccountId())
                .range("bytes=0-65536"))) {
            byte[] bytes=stream.readNBytes(65537);
            if (bytes.length>65536) throw new IntegrityFailure();
            return bytes;
        }
    }

    static String report(String row,String bucket,String key,String version,String etag) {
        String[] cells=row.stripTrailing().split(",",7);
        if (cells.length!=7 || !bucket.equals(cells[0]) || !key.equals(URLDecoder.decode(cells[1],StandardCharsets.UTF_8))
                || !(Objects.equals(version,cells[2]) || ((version==null || version.equals("null")) && cells[2].isEmpty()))
                || !cells[3].equals("succeeded") || row.stripTrailing().contains("\n")) throw new IntegrityFailure();
        String msg=cells[6];
        if (!msg.startsWith("\"") || !msg.endsWith("\"")) throw new IntegrityFailure();
        try {
            var result=JSON.readTree(msg.substring(1,msg.length()-1).replace("\"\"","\""));
            if (!"SHA256".equals(result.path("checksumAlgorithm").asText()) || !"FULL_OBJECT".equals(result.path("checksumType").asText())
                    || !S3ObjectGateway.unquote(etag).equals(S3ObjectGateway.unquote(result.path("etag").asText()))) throw new IntegrityFailure();
            var bytes=Base64.getDecoder().decode(result.path("checksum_base64").asText());
            if (bytes.length!=32) throw new IntegrityFailure();
            return HexFormat.of().formatHex(bytes);
        } catch (IOException | IllegalArgumentException e) { throw new IntegrityFailure(); }
    }
}
