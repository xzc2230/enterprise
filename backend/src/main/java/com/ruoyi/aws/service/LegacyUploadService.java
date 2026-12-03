package com.ruoyi.aws.service;

import com.ruoyi.auth.security.LoginUser;
import com.ruoyi.aws.domain.AwsValues.FileStatus;
import com.ruoyi.aws.dto.*;
import com.ruoyi.aws.mapper.FileObjectMapper;
import java.io.*;
import java.security.*;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

/** Translates servlet multipart into the same signed-part journal and verification path as direct uploads. */
@Service
public class LegacyUploadService {
    public record Result(String objectKey,String url,long size,String md5,long fileId,long projectId,
                         FileStatus status,UploadProgress progress,String sha256) {}
    private final LegacyProjectResolver resolver;
    private final AwsMultipartUploadService uploads;
    private final FileObjectMapper files;
    private final AwsFileService details;
    private final LegacyUploadPartTransport transport;
    private final AwsDownloadTokenService tokens;
    private final org.springframework.jdbc.core.JdbcTemplate jdbc;
    public LegacyUploadService(LegacyProjectResolver resolver,AwsMultipartUploadService uploads,FileObjectMapper files,
                               AwsFileService details,LegacyUploadPartTransport transport,AwsDownloadTokenService tokens,org.springframework.jdbc.core.JdbcTemplate jdbc) {
        this.resolver=resolver;this.uploads=uploads;this.files=files;this.details=details;this.transport=transport;this.tokens=tokens;this.jdbc=jdbc;
    }
    /** Poll only a durable upload owned by this subject, including after asynchronous verification. */
    public Result status(long fileId) {
        if(fileId<1)throw StorageFailure.invalidMetadata();
        var user=LoginUser.required();
        var hint=files.selectById(fileId);
        if(hint==null)throw StorageFailure.metadataMissing();
        Integer owned=jdbc.queryForObject("""
                SELECT COUNT(*) FROM tb_file_operation_task
                WHERE task_type='UPLOAD_INIT' AND business_id=? AND project_id=? AND subject_id=?
                """,Integer.class,fileId,hint.getProjectId(),"user:"+user.userId());
        if(owned==null || owned<1)throw StorageFailure.metadataMissing();
        // The owner receipt alone never grants access after current project scope has been revoked.
        var detail=details.get(fileId);
        var file=detail.file();
        if(file.projectId()!=hint.getProjectId() || file.sizeBytes()==null
                || !Set.of(FileStatus.AVAILABLE,FileStatus.UPLOADING,FileStatus.FAILED).contains(file.status()))
            throw StorageFailure.metadataMissing();
        return result(file,detail,file.projectId(),file.sizeBytes(),new String[]{file.sha256(),file.md5()});
    }
    public Result upload(MultipartFile file,Long projectId,Long folderId,String merchantNo,Long retryFileId,Long replaceFileId,String key) {
        if(file==null || file.getSize()<0)throw StorageFailure.invalidMetadata();
        long project=resolver.project(projectId,merchantNo,true),folder=resolver.folder(project,folderId);
        String[] hashes=hashes(file);
        String contentType=file.getContentType()==null?"application/octet-stream":file.getContentType();
        var request=new UploadInitiateRequest(project,folder,file.getOriginalFilename(),contentType,file.getSize(),hashes[0],hashes[1],replaceFileId,retryFileId);
        String operation=key==null?UUID.randomUUID().toString():key;
        var user=LoginUser.required();
        var initiated=uploads.initiate(request,operation,user);
        long session=Long.parseLong(initiated.uploadId());
        var previous=details.get(initiated.fileId());
        if(previous!=null) {
            var snapshot=previous.file();
            if(snapshot.projectId()!=project)throw StorageFailure.metadataMissing();
            if(snapshot.status()==FileStatus.AVAILABLE)return result(snapshot,previous,project,file.getSize(),hashes);
            if(snapshot.status()!=FileStatus.UPLOADING)throw StorageFailure.metadataConflict();
            var progress=snapshot.uploadProgress();
            if(progress!=null && !"UPLOADING".equals(progress.phase()))
                return result(snapshot,previous,project,file.getSize(),hashes);
        }
        var observations=new ArrayList<UploadCompleteRequest.Observation>();
        var parts=new ArrayList<UploadCompleteRequest.Part>();
        try(InputStream source=file.getInputStream()) {
            for(int number=1;number<=UploadPolicy.count(file.getSize());number++) {
                // Maximum live file buffer is one policy-sized part (16 MiB), independent of total size.
                int length=Math.toIntExact(UploadPolicy.size(file.getSize(),number));
                byte[] part=source.readNBytes(length);
                if(part.length!=length)throw StorageFailure.invalidMetadata();
                var signed=uploads.sign(session,new UploadCompleteRequest.Sign(number,List.copyOf(observations)),user);
                String etag;
                try { etag=transport.put(signed.url(),part); }
                catch(RuntimeException failure) {
                    observations.add(new UploadCompleteRequest.Observation(signed.attemptId(),number,"FAILED"));throw failure;
                }
                observations.add(new UploadCompleteRequest.Observation(signed.attemptId(),number,"SUCCEEDED"));
                parts.add(new UploadCompleteRequest.Part(number,etag));
            }
            if(source.read()!=-1)throw StorageFailure.invalidMetadata();
        }catch(IOException failure) {
            abort(session,observations,user);throw StorageFailure.unavailable();
        }catch(RuntimeException failure) {
            abort(session,observations,user);throw failure;
        }
        // Once confirmation has started, its durable recovery worker owns cleanup and verification.
        var result=uploads.complete(session,new UploadCompleteRequest(hashes[0],List.copyOf(parts),List.copyOf(observations)),"legacy-complete-"+session,user);
        return result(result,details.get(result.id()),project,file.getSize(),hashes);
    }
    private Result result(FileView file,AwsFileService.Detail detail,long project,long size,String[] hashes) {
        var stored=files.selectById(file.id());
        if(stored==null || stored.getProjectId()!=project || file.projectId()!=project)throw StorageFailure.metadataMissing();
        var progress=detail==null?file.uploadProgress():detail.file().uploadProgress();
        String url=null;
        if(file.status()==FileStatus.AVAILABLE) {
            url=detail==null?null:detail.downloadUrl();
            // Legacy upload editors historically receive a download URL. Issue the same scoped grant,
            // only for this authenticated, verified upload, without changing generic file permissions.
            if(url==null)url=tokens.link(project,file.id(),null);
        }
        return new Result(stored.getObjectKey(),url,size,hashes[1],file.id(),project,file.status(),progress,hashes[0]);
    }
    private void abort(long session,List<UploadCompleteRequest.Observation> observations,LoginUser user) {
        try {uploads.abort(session,List.copyOf(observations),"legacy-abort-"+session,user);}
        catch(RuntimeException ignored) { /* The task's existing expiry/recovery retains ownership of cleanup. */ }
    }
    private static String[] hashes(MultipartFile file) {
        try(InputStream source=file.getInputStream()) {
            var sha=MessageDigest.getInstance("SHA-256");var md5=MessageDigest.getInstance("MD5");
            byte[] buffer=new byte[64*1024];long total=0;
            for(int count;(count=source.read(buffer))!=-1;) {
                total+=count;if(total>file.getSize())throw StorageFailure.invalidMetadata();
                sha.update(buffer,0,count);md5.update(buffer,0,count);
            }
            if(total!=file.getSize())throw StorageFailure.invalidMetadata();
            return new String[]{HexFormat.of().formatHex(sha.digest()),HexFormat.of().formatHex(md5.digest())};
        }catch(IOException e) {throw StorageFailure.unavailable();}
        catch(NoSuchAlgorithmException e) {throw new IllegalStateException(e);}
    }
}
