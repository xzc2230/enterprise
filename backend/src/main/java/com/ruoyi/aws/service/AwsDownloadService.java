package com.ruoyi.aws.service;

import com.ruoyi.aws.domain.FileObject;
import com.ruoyi.aws.domain.AwsValues.FolderStatus;
import com.ruoyi.aws.mapper.AwsStorageConfigMapper;
import com.ruoyi.aws.mapper.FileObjectMapper;
import com.ruoyi.aws.storage.S3ObjectGateway;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import java.net.URI;
import java.time.*;
import java.util.*;
import static com.ruoyi.aws.domain.AwsValues.FileOrigin.S3;
import static com.ruoyi.aws.service.MetadataAccess.hash;

@Service
public class AwsDownloadService {
    private final AwsDownloadTokenService tokens;
    private final DownloadAccess access;
    private final FileObjectMapper files;
    private final AwsStorageConfigMapper configs;
    private final S3ObjectGateway s3;
    private final JdbcTemplate jdbc;
    private final DownloadClientAddress clientAddress;
    private final MetadataAccess metadata;
    private final TransactionTemplate tx;
    private final Set<String> trustedOrigins;
    private record Destination(URI uri,Instant expiresAt) {}
    public record FileLocation(String displayName,String bucket,String key,String versionId) {}
    public record DirectoryLocations(List<FileLocation> items,Long nextAfterId) {}

    AwsDownloadService(AwsDownloadTokenService tokens,DownloadAccess access,FileObjectMapper files,AwsStorageConfigMapper configs,
                       S3ObjectGateway s3,JdbcTemplate jdbc,DownloadClientAddress clientAddress,MetadataAccess metadata,
                       PlatformTransactionManager manager,
                       @Value("${aws.download.external-origins:}") String origins) {
        this.tokens=tokens;
        this.access=access;
        this.files=files;
        this.configs=configs;
        this.s3=s3;
        this.jdbc=jdbc;
        this.clientAddress=clientAddress;
        this.metadata=metadata;
        tx=new TransactionTemplate(manager);
        tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        var trusted=new HashSet<String>();
        if (!origins.isBlank()) for (String value:origins.split(",",-1)) {
            var uri=URI.create(value.trim());
            if (!validHttps(uri) || !uri.getRawPath().isEmpty() || uri.getRawQuery()!=null || uri.getRawFragment()!=null)
                throw new IllegalStateException("Configure HTTPS origins for historical download URLs");
            trusted.add(origin(uri));
        }
        trustedOrigins=Set.copyOf(trusted);
    }

    public DirectoryLocations directoryLocations(long project,long folder,long afterId,int limit) {
        MetadataAccess.id(project);
        MetadataAccess.id(folder);
        if (afterId!=0) MetadataAccess.id(afterId);
        if (limit<1 || limit>200) throw StorageFailure.invalidMetadata();
        var rows=directoryPage(project,folder,afterId,limit);
        var pending=rows.stream().limit(limit).filter(DownloadAccess.StoredLocation::needsPublication).toList();
        if (!pending.isEmpty()) {
            // Legacy files install a durable snapshot through the same path as an ordinary download.
            for (var location:pending) prepareLegacy(location.id(),project);
            rows=directoryPage(project,folder,afterId,limit);
        }
        Long next=rows.size()>limit ? rows.get(limit-1).id() : null;
        var items=rows.stream().limit(limit).map(row->{
            if (row.needsPublication()) throw StorageFailure.metadataConflict();
            return new FileLocation(row.displayName(),row.bucket(),row.key(),row.versionId());
        }).toList();
        return new DirectoryLocations(items,next);
    }

    private List<DownloadAccess.StoredLocation> directoryPage(long project,long folder,long afterId,int limit) {
        return tx.execute(status->{
            metadata.readable(project);
            access.lockProject(project);
            var directory=metadata.folders.selectById(folder);
            if (directory==null || directory.getProjectId()!=project || directory.getStatus()!=FolderStatus.ACTIVE)
                throw StorageFailure.metadataMissing();
            return access.directoryLocations(project,folder,afterId,limit+1);
        });
    }

    private void prepareLegacy(long fileId,long projectId) {
        var scope=access.scope(fileId,null,false);
        if (scope==null || scope.projectId()!=projectId) return;
        var file=files.selectById(fileId);
        if (needsPublication(file)) head(file);
    }

    public URI redirect(long fileId,String token,HttpServletRequest request) {
        var grant=tokens.verify(token,fileId);
        requireScope(grant,false);
        String addressHash=nullableHash(clientAddress.resolve(request));
        var hint=files.selectById(fileId);
        // A historical unversioned file first commits its durable copy plan in independent transactions.
        if (needsPublication(hint)) head(hint);
        return tx.execute(status->{
            access.lockProject(grant.projectId());
            var scope=requireScope(grant,true);
            var file=files.selectById(fileId);
            if (file==null || needsPublication(file)) throw StorageFailure.downloadForbidden();
            var destination=file.getOrigin()==S3?s3Location(file,grant.expiresAt())
                    :new Destination(external(file.getExternalUrl()),grant.expiresAt());
            if (!Instant.now().isBefore(destination.expiresAt())) throw StorageFailure.invalidGrant();
            record(request,grant,scope,file,addressHash);
            if (!Instant.now().isBefore(destination.expiresAt())) throw StorageFailure.invalidGrant();
            return destination.uri();
        });
    }

    private DownloadAccess.Scope requireScope(AwsDownloadTokenService.DownloadGrant grant,boolean lock) {
        var scope=access.scope(grant.fileId(),grant.releaseId(),lock);
        if (scope==null || scope.projectId()!=grant.projectId()) throw StorageFailure.downloadForbidden();
        return scope;
    }

    private static boolean needsPublication(FileObject file) {
        return file!=null && file.getOrigin()==S3 && file.getPublishedObjectKey()==null
                && !S3ObjectGateway.immutableVersion(file.getObjectVersionId());
    }

    private void head(FileObject file) {
        try {
            if (s3.headPublished(configs.selectById(file.getStorageConfigId()),file)==null) throw StorageFailure.metadataMissing();
        } catch (StorageFailure expected) { throw expected; }
        catch (RuntimeException failure) { throw StorageFailure.unavailable(); }
    }

    private Destination s3Location(FileObject file,Instant expires) {
        head(file);
        try {
            var signed=s3.signPublishedGet(configs.selectById(file.getStorageConfigId()),file,Duration.ofSeconds(60),expires);
            if (!signed.isBrowserExecutable()) throw StorageFailure.unavailable();
            return new Destination(URI.create(signed.url()),signed.expiresAt());
        } catch (StorageFailure expected) { throw expected; }
        catch (RuntimeException failure) { throw StorageFailure.unavailable(); }
    }

    private URI external(String stored) {
        URI uri;
        try { uri=URI.create(stored); }
        catch (IllegalArgumentException invalid) { throw StorageFailure.downloadForbidden(); }
        if (uri.getRawFragment()!=null || stored.startsWith("//") || stored.indexOf('\\')>=0)
            throw StorageFailure.downloadForbidden();
        if (!uri.isAbsolute() && stored.startsWith("/") && uri.getRawAuthority()==null) return uri;
        if (validHttps(uri) && trustedOrigins.contains(origin(uri))) return uri;
        throw StorageFailure.downloadForbidden();
    }

    private static boolean validHttps(URI uri) {
        return "https".equalsIgnoreCase(uri.getScheme()) && uri.getHost()!=null && uri.getRawUserInfo()==null;
    }

    private static String origin(URI uri) {
        return uri.getHost().toLowerCase(Locale.ROOT)+":"+(uri.getPort()<0?443:uri.getPort());
    }

    private void record(HttpServletRequest request,AwsDownloadTokenService.DownloadGrant grant,DownloadAccess.Scope scope,
                        FileObject file,String addressHash) {
        String requestId=(String)request.getAttribute("requestId");
        String tokenHash=hash(grant.jti().toString());
        jdbc.update("""
                INSERT INTO tb_download_record(request_id,token_id,merchant_no,project_id,release_id,file_id,size_bytes,
                    client_ip_hash,user_agent_hash,status,redirect_time,request_date,created_by,updated_by)
                VALUES (?,?,?,?,?,?,?, ?,?,'REDIRECTED',CURRENT_TIMESTAMP(6),UTC_DATE(),'service:download','service:download')
                ON DUPLICATE KEY UPDATE id=id
                """,requestId,tokenHash,scope.merchant(),scope.projectId(),grant.releaseId(),file.getId(),
                Objects.requireNonNullElse(file.getSizeBytes(),0L),addressHash,nullableHash(request.getHeader("User-Agent")));
        if (!tokenHash.equals(jdbc.queryForObject("SELECT token_id FROM tb_download_record WHERE request_id=?",String.class,requestId)))
            throw StorageFailure.downloadForbidden();
    }

    private static String nullableHash(String value) { return value==null?null:hash(value); }
}
