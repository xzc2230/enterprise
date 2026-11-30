package com.ruoyi.aws.service;

import com.ruoyi.aws.domain.*;
import com.ruoyi.aws.mapper.*;
import com.ruoyi.aws.storage.S3ObjectGateway;
import com.ruoyi.aws.storage.S3ObjectGateway.Publication;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import static com.ruoyi.aws.domain.AwsValues.*;

/** Commits a discoverable object address before any server-side copy. */
@Service
public class PublicationLocations {
    enum Purpose { LEGACY, UPLOAD, MIGRATION, INSTALLED }
    public record Plan(long file,long config,String operation,String physicalKey,String physicalVersion,String physicalEtag,String readKey) {}
    private final FileObjectMapper files;
    private final StorageProjectMapper projects;
    private final AwsProjectAccessService access;
    private final AwsStorageConfigMapper configs;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;

    public PublicationLocations(FileObjectMapper files,StorageProjectMapper projects,AwsProjectAccessService access,
            AwsStorageConfigMapper configs,JdbcTemplate jdbc,PlatformTransactionManager manager) {
        this.files=files; this.projects=projects; this.access=access; this.configs=configs; this.jdbc=jdbc;
        tx=new TransactionTemplate(manager);
        tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    /** Caller owns the matching upload/migration claim or the locked file. */
    @org.springframework.transaction.annotation.Transactional(propagation=org.springframework.transaction.annotation.Propagation.MANDATORY)
    Plan plan(FileObject file,long config,Purpose purpose,Long owner,Long generation,String physical,String version,String etag,String requestedReadKey) {
        if (etag==null || physical==null) throw StorageFailure.metadataConflict();
        String identity=MetadataAccess.hash(purpose+"\n"+owner+"\n"+generation+"\n"+physical+"\n"+version+"\n"+etag+"\n"+requestedReadKey);
        String read=requestedReadKey!=null ? requestedReadKey : S3ObjectGateway.attemptKey(file,identity);
        var p=new Plan(file.getId(),config,identity,physical,version,etag,read);
        jdbc.update("""
                INSERT INTO tb_file_publication_location(file_id,storage_config_id,operation_hash,physical_key,
                    physical_version,physical_etag,read_key,purpose,owner_task_id,owner_generation) VALUES (?,?,?,?,?,?,?,?,?,?)
                ON DUPLICATE KEY UPDATE operation_hash=VALUES(operation_hash)
                """,p.file,p.config,p.operation,p.physicalKey,p.physicalVersion,p.physicalEtag,p.readKey,purpose.name(),owner,generation);
        return p;
    }

    @org.springframework.transaction.annotation.Transactional(propagation=org.springframework.transaction.annotation.Propagation.MANDATORY)
    void ready(Plan p,Publication published) {
        if (!p.readKey.equals(published.key())) throw StorageFailure.metadataConflict();
        int count=jdbc.update("""
                UPDATE tb_file_publication_location SET status='READY',read_version=?,read_etag=?
                WHERE file_id=? AND storage_config_id=? AND operation_hash=? AND status IN ('PLANNED','READY','REVIEW')
                """,published.version(),published.etag(),p.file,p.config,p.operation);
        if (count==0 && !Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM tb_file_publication_location WHERE file_id=? AND storage_config_id=? AND operation_hash=?
                    AND status='READY' AND BINARY read_key=BINARY ? AND BINARY read_etag=BINARY ? AND (BINARY read_version <=> BINARY ?))
                """,Boolean.class,p.file,p.config,p.operation,p.readKey,published.etag(),published.version()))) throw StorageFailure.metadataConflict();
    }

    void rememberCurrent(FileObject f) {
        String physical=f.getPhysicalObjectKey()==null ? f.getObjectKey() : f.getPhysicalObjectKey();
        String etag=f.getPhysicalEtag()==null ? f.getEtag() : f.getPhysicalEtag();
        String version=f.getPhysicalObjectKey()==null ? f.getObjectVersionId() : f.getPhysicalVersion();
        if (etag==null || f.getEtag()==null) return;
        var p=plan(f,f.getStorageConfigId(),Purpose.INSTALLED,null,null,physical,version,etag,f.readKey());
        ready(p,new Publication(f.readKey(),f.getObjectVersionId(),f.getEtag()));
    }

    private FileObject lock(long project,long file,long config,FileStatus status) {
        var owner=access.requireWritable(projects.selectByIdForUpdate(project));
        var row=files.selectByIdForUpdate(file);
        if (row==null || row.getProjectId()!=project || row.getStorageConfigId()!=config || row.getStatus()!=status
                || row.getOrigin()!=FileOrigin.S3 || owner.getStorageConfigId()!=config) throw StorageFailure.metadataConflict();
        return row;
    }

    public Publication legacy(S3ObjectGateway gateway,AwsStorageConfig config,FileObject hint) {
        if (hint.getProjectId()==null || hint.getId()==null) throw StorageFailure.metadataConflict();
        // If the second transaction loses its response or rolls back, purge and retry still know the planned address.
        Plan p=tx.execute(status->{
            var f=lock(hint.getProjectId(),hint.getId(),config.getId(),FileStatus.AVAILABLE);
            if (f.getPublishedObjectKey()!=null || S3ObjectGateway.immutableVersion(f.getObjectVersionId())) return null;
            return plan(f,config.getId(),Purpose.LEGACY,null,null,f.getObjectKey(),f.getObjectVersionId(),f.getEtag(),S3ObjectGateway.legacySnapshotKey(f));
        });
        return tx.execute(status->{
            var f=lock(hint.getProjectId(),hint.getId(),config.getId(),FileStatus.AVAILABLE);
            if (f.getPublishedObjectKey()!=null || S3ObjectGateway.immutableVersion(f.getObjectVersionId()))
                return new Publication(f.readKey(),f.getObjectVersionId(),f.getEtag());
            if (p==null || !Objects.equals(p.physicalEtag,f.getEtag())) throw StorageFailure.metadataConflict();
            var c=configs.selectByIdForUpdate(config.getId());
            if (c==null || c.getStatus()!=EnabledStatus.ENABLED) throw StorageFailure.metadataConflict();
            // This transaction owns the project and file locks through publication; migration and purge must wait.
            var copy=gateway.publishSnapshot(c,f,p.physicalKey,p.physicalVersion,p.physicalEtag,p.readKey,
                    ()->lock(f.getProjectId(),f.getId(),c.getId(),FileStatus.AVAILABLE));
            ready(p,copy);
            MetadataAccess.changed(jdbc.update("""
                    UPDATE tb_file_object SET physical_object_key=object_key,physical_version=object_version_id,physical_etag=etag,
                        published_object_key=?,object_version_id=?,etag=? WHERE id=? AND status='AVAILABLE' AND published_object_key IS NULL
                    """,copy.key(),copy.version(),copy.etag(),f.getId()));
            return copy;
        });
    }

    void recoverLegacy(S3ObjectGateway gateway) {
        var due=jdbc.queryForList("""
                SELECT l.file_id FROM tb_file_publication_location l JOIN tb_file_object f ON f.id=l.file_id
                WHERE l.purpose='LEGACY' AND l.status='PLANNED' AND f.status='AVAILABLE'
                  AND f.storage_config_id=l.storage_config_id AND f.published_object_key IS NULL
                  AND (l.next_retry_at IS NULL OR l.next_retry_at<=CURRENT_TIMESTAMP(6))
                ORDER BY l.file_id LIMIT 32
                """,Long.class);
        for (long id:due) {
            var f=files.selectById(id);
            try { legacy(gateway,configs.selectById(f.getStorageConfigId()),f); }
            catch (RuntimeException failure) {
                jdbc.update("""
                        UPDATE tb_file_publication_location SET status=IF(failures>=9,'REVIEW','PLANNED'),
                          next_retry_at=TIMESTAMPADD(SECOND,LEAST(3600,30*POW(2,failures)),CURRENT_TIMESTAMP(6)),failures=failures+1
                        WHERE file_id=? AND storage_config_id=? AND purpose='LEGACY' AND status='PLANNED'
                        """,id,f.getStorageConfigId());
                org.slf4j.LoggerFactory.getLogger(PublicationLocations.class).warn("Legacy publication {} pending review or retry ({})",id,failure.getClass().getSimpleName());
            }
        }
    }

    void collectSuperseded(S3ObjectGateway gateway) {
        var due=jdbc.queryForList("""
                SELECT l.file_id,l.storage_config_id,l.operation_hash,f.project_id FROM tb_file_publication_location l
                JOIN tb_file_object f ON f.id=l.file_id JOIN tb_file_operation_task t ON t.id=l.owner_task_id
                WHERE l.status='PLANNED' AND BINARY l.physical_key<>BINARY l.read_key AND t.claim_version>l.owner_generation
                  AND (l.next_retry_at IS NULL OR l.next_retry_at<=CURRENT_TIMESTAMP(6))
                ORDER BY l.file_id,l.storage_config_id LIMIT 32
                """);
        for (var row:due) {
            long id=((Number)row.get("file_id")).longValue(),config=((Number)row.get("storage_config_id")).longValue();
            String operation=row.get("operation_hash").toString();
            try {
                tx.executeWithoutResult(status->{
                    projects.selectByIdForUpdate(((Number)row.get("project_id")).longValue());
                    var f=files.selectByIdForUpdate(id);
                    jdbc.query("""
                            SELECT read_key,physical_etag FROM tb_file_publication_location l JOIN tb_file_operation_task t ON t.id=l.owner_task_id
                            WHERE l.file_id=? AND l.storage_config_id=? AND l.operation_hash=? AND l.status='PLANNED'
                              AND t.claim_version>l.owner_generation FOR UPDATE OF l
                            """,rs->{
                        String key=rs.getString(1);
                        if (f.getStorageConfigId()==config && key.equals(f.readKey())) return;
                        gateway.removePlanned(configs.selectByIdForUpdate(config),f,key,null,null,rs.getString(2));
                        jdbc.update("UPDATE tb_file_publication_location SET status='RETIRED' WHERE file_id=? AND storage_config_id=? AND operation_hash=?",
                                id,config,operation);
                    },id,config,operation);
                });
            } catch (RuntimeException failure) {
                jdbc.update("UPDATE tb_file_publication_location SET next_retry_at=CURRENT_TIMESTAMP(6)+INTERVAL 5 MINUTE WHERE file_id=? AND storage_config_id=? AND operation_hash=?",
                        id,config,operation);
                org.slf4j.LoggerFactory.getLogger(PublicationLocations.class).warn("Superseded publication {} awaits cleanup ({})",id,failure.getClass().getSimpleName());
            }
        }
    }

    void removeFailedSnapshots(S3ObjectGateway gateway,AwsStorageConfig config,FileObject file) {
        jdbc.query("""
                SELECT read_key,read_version,read_etag,physical_etag FROM tb_file_publication_location
                WHERE file_id=? AND storage_config_id=? AND purpose='UPLOAD' AND status<>'CLEANED'
                """,rs->{gateway.removePlanned(config,file,rs.getString(1),rs.getString(2),rs.getString(3),rs.getString(4));},
                file.getId(),config.getId());
    }

    /** Physical purge worker entry point for the exact retained recycle batch. */
    public void purge(S3ObjectGateway gateway,long fileId,long batch,String worker) {
        var hint=files.selectById(fileId);
        if (hint==null) throw StorageFailure.metadataMissing();
        if (hint.getStatus()==FileStatus.DELETED && Objects.equals(hint.getRecycleBatchId(),batch)) return;
        tx.executeWithoutResult(status->{
            var f=lock(hint.getProjectId(),fileId,hint.getStorageConfigId(),FileStatus.DELETING);
            if (!Objects.equals(f.getRecycleBatchId(),batch)) throw StorageFailure.metadataConflict();
            if (f.getEtag()==null) throw StorageFailure.metadataConflict();
            rememberCurrent(f);
            jdbc.query("""
                    SELECT * FROM tb_file_publication_location WHERE file_id=? AND status<>'CLEANED'
                    ORDER BY storage_config_id,operation_hash FOR UPDATE
                    """,rs->{
                var c=configs.selectByIdForUpdate(rs.getLong("storage_config_id"));
                if (c==null) throw StorageFailure.metadataConflict();
                String physical=rs.getString("physical_key"),read=rs.getString("read_key");
                if (!physical.equals(read)) gateway.removePlanned(c,f,read,rs.getString("read_version"),
                        rs.getString("read_etag"),rs.getString("physical_etag"));
                gateway.removePhysical(c,physical,rs.getString("physical_version"),rs.getString("physical_etag"));
            },fileId);
            jdbc.update("UPDATE tb_file_publication_location SET status='CLEANED' WHERE file_id=?",fileId);
            MetadataAccess.changed(files.finalizeDeletion(f.getProjectId(),fileId,batch,worker));
        });
    }
}
