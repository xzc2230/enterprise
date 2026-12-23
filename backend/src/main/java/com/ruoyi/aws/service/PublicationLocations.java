package com.ruoyi.aws.service;

import com.ruoyi.aws.domain.*;
import com.ruoyi.aws.mapper.*;
import com.ruoyi.aws.storage.S3ObjectGateway;
import com.ruoyi.aws.storage.S3ObjectGateway.Publication;
import java.util.*;
import java.util.function.Consumer;
import software.amazon.awssdk.awscore.exception.AwsServiceException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import static com.ruoyi.aws.domain.AwsValues.*;

/** Commits a discoverable object address before any server-side copy. */
@Service
public class PublicationLocations {
    enum Purpose { LEGACY, UPLOAD, MIGRATION, INSTALLED, STAGE }
    public record Plan(long file,long config,String operation,String physicalKey,String physicalVersion,String physicalEtag,String readKey,
                       Long owner,Long generation,String nonce) {}
    @org.springframework.beans.factory.annotation.Autowired private TaskLeases leases;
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
        if (owner!=null && requestedReadKey==null) {
            // Acknowledged writes can be verified by the new owner without issuing another S3 copy.
            var adopt=jdbc.query("""
                    SELECT operation_hash,read_key,write_nonce FROM tb_file_publication_location
                    WHERE file_id=? AND storage_config_id=? AND purpose=? AND owner_task_id=? AND owner_generation<=?
                      AND BINARY physical_key=BINARY ? AND (BINARY physical_version <=> BINARY ?) AND BINARY physical_etag=BINARY ?
                      AND (status='PLANNED' OR (purpose IN ('STAGE','MIGRATION') AND status='READY')) AND response_recorded_at IS NOT NULL
                    ORDER BY owner_generation DESC LIMIT 1 FOR UPDATE
                    """,(rs,i)->new Plan(file.getId(),config,rs.getString(1),physical,version,etag,rs.getString(2),owner,generation,rs.getString(3)),
                    file.getId(),config,purpose.name(),owner,generation,physical,version,etag);
            if (!adopt.isEmpty()) {
                var retained=adopt.getFirst();
                jdbc.update("UPDATE tb_file_publication_location SET owner_generation=? WHERE file_id=? AND storage_config_id=? AND operation_hash=?",
                        generation,retained.file,config,retained.operation);
                return retained;
            }
        }
        String identity=operationHash(purpose,owner,generation,physical,version,etag,requestedReadKey);
        boolean managed=requestedReadKey==null || purpose==Purpose.LEGACY;
        // An immutable-version alias also has a ledger identity, independently of its S3 version.
        String nonce=managed || purpose==Purpose.MIGRATION ? UUID.randomUUID().toString() : null;
        String read=requestedReadKey;
        if (managed) {
            String generated=S3ObjectGateway.attemptKey(file,nonce);
            String root=projects.selectById(file.getProjectId()).getRootPrefix();
            read=purpose==Purpose.STAGE ? root+"/objects/migrations/"+nonce+"/"+file.getSha256()
                    : root+"/"+generated.substring(generated.lastIndexOf(".file-center/published/"));
        }
        String cleanupScope=switch (purpose) {
            case STAGE -> "WRITE_TARGET";
            case MIGRATION -> managed ? "WRITE_TARGET" : "REFERENCE";
            case INSTALLED -> file.isCleanupViaMigrationReceipts() ? "REFERENCE" : "FILE_CONTENT";
            case UPLOAD, LEGACY -> "FILE_CONTENT";
        };
        Long cleanupGeneration=null;
        if (!"REFERENCE".equals(cleanupScope)) {
            if (configs.selectByIdForUpdate(config)==null) throw StorageFailure.metadataConflict();
            configs.captureCleanupRoute(config);
            cleanupGeneration=configs.capturedGeneration(config);
            if (cleanupGeneration==null) throw StorageFailure.metadataConflict();
        }
        var p=new Plan(file.getId(),config,identity,physical,version,etag,read,owner,generation,nonce);
        jdbc.update("""
                INSERT INTO tb_file_publication_location(file_id,storage_config_id,operation_hash,physical_key,
                    physical_version,physical_etag,read_key,purpose,owner_task_id,owner_generation,write_nonce,source_storage_config_id,cleanup_scope,cleanup_route_generation,cleanup_route_digest)
                    VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,(SELECT route_digest FROM tb_file_cleanup_route WHERE storage_config_id=? AND route_generation=?))
                ON DUPLICATE KEY UPDATE operation_hash=VALUES(operation_hash)
                """,p.file,p.config,p.operation,p.physicalKey,p.physicalVersion,p.physicalEtag,p.readKey,purpose.name(),owner,generation,nonce,purpose==Purpose.STAGE?file.getStorageConfigId():null,cleanupScope,cleanupGeneration,config,cleanupGeneration);
        var plans=jdbc.query("""
                SELECT read_key,write_nonce FROM tb_file_publication_location WHERE file_id=? AND storage_config_id=? AND operation_hash=?
                  AND (owner_task_id <=> ?) AND (owner_generation <=> ?)
                """,(rs,i)->new Plan(p.file,p.config,p.operation,p.physicalKey,p.physicalVersion,p.physicalEtag,rs.getString(1),
                        owner,generation,rs.getString(2)),p.file,p.config,p.operation,owner,generation);
        if (plans.size()!=1) throw StorageFailure.metadataConflict();
        return plans.getFirst();
    }

    private static String operationHash(Purpose purpose,Long owner,Long generation,String key,String version,String etag,String read) {
        return MetadataAccess.hash(purpose+"\n"+owner+"\n"+generation+"\n"+key+"\n"+version+"\n"+etag+"\n"+read);
    }

    @org.springframework.transaction.annotation.Transactional(propagation=org.springframework.transaction.annotation.Propagation.MANDATORY)
    void ready(Plan p,Publication published) {
        if (!p.readKey.equals(published.key()) || published.etag()==null) throw StorageFailure.metadataConflict();
        var rows=jdbc.queryForList("""
                SELECT status,read_etag,read_version FROM tb_file_publication_location l
                WHERE file_id=? AND storage_config_id=? AND operation_hash=? AND BINARY read_key=BINARY ?
                  AND (owner_task_id <=> ?) AND (owner_generation <=> ?) AND (BINARY write_nonce <=> BINARY ?)
                  AND (owner_task_id IS NULL OR EXISTS (SELECT 1 FROM tb_file_operation_task t
                    WHERE t.id=l.owner_task_id AND t.claim_version=l.owner_generation AND t.status='RUNNING'
                      AND t.lease_until>CURRENT_TIMESTAMP(6) AND COALESCE(t.result->>'$.switched','false')<>'true' FOR SHARE))
                FOR UPDATE
                """,p.file,p.config,p.operation,p.readKey,p.owner,p.generation,p.nonce);
        if (rows.size()!=1) throw StorageFailure.metadataConflict();
        var row=rows.getFirst();
        boolean exact=published.etag().equals(row.get("read_etag")) && Objects.equals(published.version(),row.get("read_version"));
        if ("READY".equals(row.get("status")) && exact) return;
        boolean pinnedAlias=p.readKey.equals(p.physicalKey) && S3ObjectGateway.immutableVersion(p.physicalVersion)
                && p.physicalVersion.equals(published.version()) && p.physicalEtag.equals(published.etag());
        if (!"PLANNED".equals(row.get("status")) || ((p.nonce!=null && !pinnedAlias || row.get("read_etag")!=null) && !exact))
            throw StorageFailure.metadataConflict();
        MetadataAccess.changed(jdbc.update("""
                UPDATE tb_file_publication_location SET status='READY',read_version=?,read_etag=?
                WHERE file_id=? AND storage_config_id=? AND operation_hash=? AND status='PLANNED'
                  AND (owner_task_id <=> ?) AND (owner_generation <=> ?) AND (BINARY write_nonce <=> BINARY ?)
                """,published.version(),published.etag(),p.file,p.config,p.operation,p.owner,p.generation,p.nonce));
    }

    /** Capture the provider's successful write independently of installing the file or migration row. */
    Publication publish(S3ObjectGateway gateway,AwsStorageConfig config,FileObject file,Plan p,Runnable renew) {
        return publish(gateway,config,config,file,p,renew);
    }

    Publication publish(S3ObjectGateway gateway,AwsStorageConfig source,AwsStorageConfig config,FileObject file,Plan p,Runnable renew) {
        return publish(gateway,source,config,file,p,renew,null);
    }

    private Publication publish(S3ObjectGateway gateway,AwsStorageConfig source,AwsStorageConfig config,FileObject file,
                                Plan p,Runnable renew,LocationLease legacyLease) {
        var rows=jdbc.queryForList("""
                SELECT status,read_etag,read_version,object_modified_at FROM tb_file_publication_location
                WHERE file_id=? AND storage_config_id=? AND operation_hash=? AND BINARY read_key=BINARY ?
                  AND (owner_task_id <=> ?) AND (owner_generation <=> ?) AND (BINARY write_nonce <=> BINARY ?)
                """,p.file,p.config,p.operation,p.readKey,p.owner,p.generation,p.nonce);
        if (rows.size()!=1) throw StorageFailure.metadataConflict();
        var ledger=rows.getFirst();
        if ("REVIEW".equals(ledger.get("status"))) throw new S3ObjectGateway.UnprovenVersion();
        if (!Set.of("PLANNED","READY").contains(ledger.get("status"))) throw StorageFailure.metadataConflict();
        Publication receipt=null;
        try {
            if (ledger.get("read_etag")==null) {
                receipt=Objects.equals(source.getId(),config.getId())
                        ? gateway.publishSnapshot(config,file,p.physicalKey,p.physicalVersion,p.physicalEtag,p.readKey,renew)
                        : gateway.stageMigration(source,config,file,p.physicalKey,p.physicalVersion,p.physicalEtag,p.readKey,renew);
                if (!p.readKey.equals(receipt.key()) || receipt.etag()==null) {
                    receipt=null;
                    throw new S3ObjectGateway.UnprovenVersion();
                }
                var raw=receipt;
                // This is the first operation after S3 returns. Persist even after this worker loses its lease.
                tx.executeWithoutResult(status->{
                    Long receiptGeneration=legacyLease==null?p.generation:Long.valueOf(legacyLease.generation);
                    int saved=jdbc.update("""
                            UPDATE tb_file_publication_location SET read_version=?,read_etag=?,response_recorded_at=CURRENT_TIMESTAMP(6),
                                response_generation=?,object_modified_at=?
                            WHERE file_id=? AND storage_config_id=? AND operation_hash=? AND BINARY read_key=BINARY ? AND read_etag IS NULL
                              AND (owner_task_id <=> ?) AND (owner_generation <=> ?) AND (BINARY write_nonce <=> BINARY ?)
                            """,raw.version(),raw.etag(),receiptGeneration,timestamp(raw.modifiedAt()),p.file,p.config,p.operation,p.readKey,
                            p.owner,p.generation,p.nonce);
                    if (saved!=1) throw StorageFailure.metadataConflict();
                    if (currentWriter(p,legacyLease)) jdbc.update("""
                            UPDATE tb_file_publication_location SET status='RETIRED',next_retry_at=CURRENT_TIMESTAMP(6)
                            WHERE file_id=? AND storage_config_id=? AND operation_hash=? AND status IN ('REVIEW','CLEANED','RETIRED')
                            """,p.file,p.config,p.operation);
                });
            } else receipt=new Publication(p.readKey,(String)ledger.get("read_version"),(String)ledger.get("read_etag"),
                    instant(ledger.get("object_modified_at")));
            renew.run();
            var verified=gateway.verifySnapshot(config,file,receipt,p.physicalEtag);
            if (verified.modifiedAt()!=null) tx.executeWithoutResult(status->{
                if (!currentWriter(p,legacyLease)) return;
                jdbc.update("""
                    UPDATE tb_file_publication_location SET object_modified_at=? WHERE file_id=? AND storage_config_id=?
                    AND operation_hash=? AND BINARY read_etag=BINARY ? AND object_modified_at IS NULL
                      AND status IN ('PLANNED','READY') AND (owner_task_id <=> ?) AND (owner_generation <=> ?) AND (BINARY write_nonce <=> BINARY ?)
                    """,timestamp(verified.modifiedAt()),p.file,p.config,p.operation,verified.etag(),p.owner,p.generation,p.nonce);
            });
            return verified;
        } catch (S3ObjectGateway.UnprovenVersion unknown) {
            quarantine(p,receipt,legacyLease);
            throw unknown;
        }
    }

    /** Invalidate only the observed claim and object. Serialize with verification and cutover on the task row. */
    void quarantine(Plan p,Publication observed) {
        quarantine(p,observed,null);
    }

    private boolean currentWriter(Plan p,LocationLease lease) {
        if (lease==null) return p.owner!=null;
        return !jdbc.queryForList("""
                SELECT file_id FROM tb_file_publication_location WHERE file_id=? AND storage_config_id=? AND operation_hash=?
                AND purpose='LEGACY' AND owner_task_id IS NULL AND maintenance_generation=? AND maintenance_until>CURRENT_TIMESTAMP(6)
                FOR UPDATE
                """,Long.class,p.file,p.config,p.operation,lease.generation).isEmpty();
    }

    private void quarantine(Plan p,Publication observed,LocationLease legacyLease) {
        tx.executeWithoutResult(status->{
            if (!currentWriter(p,legacyLease)) return;
            if (p.owner!=null && jdbc.queryForList("""
                    SELECT id FROM tb_file_operation_task WHERE id=? AND claim_version=? AND status='RUNNING'
                      AND lease_until>CURRENT_TIMESTAMP(6) AND COALESCE(result->>'$.switched','false')<>'true' FOR UPDATE
                    """,Long.class,p.owner,p.generation).isEmpty()) return;
            int changed=jdbc.update("""
                    UPDATE tb_file_publication_location SET status='REVIEW',next_retry_at=NULL
                    WHERE file_id=? AND storage_config_id=? AND operation_hash=? AND BINARY read_key=BINARY ?
                      AND (owner_task_id <=> ?) AND (owner_generation <=> ?) AND (BINARY write_nonce <=> BINARY ?)
                      AND status IN ('PLANNED','READY','RETIRED') AND (BINARY read_etag <=> BINARY ?) AND (BINARY read_version <=> BINARY ?)
                    """,p.file,p.config,p.operation,p.readKey,p.owner,p.generation,p.nonce,
                    observed==null?null:observed.etag(),observed==null?null:observed.version());
            if (p.owner==null || p.nonce==null) return;
            int invalidated=0;
            if (changed==1) invalidated=jdbc.update("""
                        UPDATE tb_file_migration_version SET invalidated_at=COALESCE(invalidated_at,CURRENT_TIMESTAMP(6))
                        WHERE task_id=? AND claim_version=? AND file_id=? AND (stage_nonce=? OR read_nonce=?)
                        """,p.owner,p.generation,p.file,p.nonce,p.nonce);
            if (observed!=null && S3ObjectGateway.immutableVersion(observed.version()))
                invalidated+=invalidatePinnedVersion(p,observed);
            if (invalidated>0) jdbc.update("""
                        UPDATE tb_file_operation_task SET result=JSON_REMOVE(result,'$.verified','$.verifiedClaimVersion','$.versionPinsVerified')
                        WHERE id=? AND claim_version=?
                        """,p.owner,p.generation);
        });
    }

    /** Called under the active task lock. The PLANNED alias already binds the provider version in its physical fields. */
    private int invalidatePinnedVersion(Plan p,Publication observed) {
        jdbc.update("""
                UPDATE tb_file_publication_location alias
                JOIN tb_file_publication_location witness ON witness.file_id=alias.file_id AND witness.storage_config_id=alias.storage_config_id
                    AND witness.owner_task_id=alias.owner_task_id AND witness.owner_generation=alias.owner_generation
                    AND (witness.write_nonce=alias.write_nonce OR (witness.purpose='STAGE' AND BINARY witness.read_key=BINARY alias.read_key
                        AND BINARY witness.read_version=BINARY alias.physical_version AND BINARY witness.read_etag=BINARY alias.physical_etag))
                SET alias.status='REVIEW',alias.next_retry_at=NULL
                WHERE alias.file_id=? AND alias.storage_config_id=? AND alias.owner_task_id=? AND alias.owner_generation=?
                  AND alias.purpose='MIGRATION' AND alias.write_nonce IS NOT NULL AND witness.write_nonce=?
                  AND BINARY alias.physical_key=BINARY ? AND BINARY alias.read_key=BINARY alias.physical_key
                  AND BINARY alias.physical_version=BINARY ? AND BINARY alias.physical_etag=BINARY ?
                  AND ((alias.status='PLANNED' AND alias.read_version IS NULL AND alias.read_etag IS NULL)
                    OR (alias.status IN ('PLANNED','READY') AND BINARY alias.read_version=BINARY alias.physical_version
                        AND BINARY alias.read_etag=BINARY alias.physical_etag))
                """,p.file,p.config,p.owner,p.generation,p.nonce,observed.key(),observed.version(),observed.etag());
        // A compatibility mapping can predate both nonce columns. Match both physical and read identities before revoking it.
        return jdbc.update("""
                UPDATE tb_file_migration_version v JOIN tb_file_operation_task t ON t.id=v.task_id
                SET v.invalidated_at=COALESCE(v.invalidated_at,CURRENT_TIMESTAMP(6))
                WHERE v.task_id=? AND v.claim_version=? AND v.file_id=? AND v.target_versioned=1 AND t.task_type='STORAGE_MIGRATE'
                  AND CAST(COALESCE(t.payload->>'$.targetStorageConfigId',t.payload->>'$.targetConfigId') AS UNSIGNED)=?
                  AND BINARY v.target_physical_key=BINARY ? AND BINARY v.target_read_key=BINARY v.target_physical_key
                  AND BINARY v.target_physical_version=BINARY ? AND BINARY v.target_version=BINARY v.target_physical_version
                  AND BINARY v.target_physical_etag=BINARY ? AND BINARY v.target_etag=BINARY v.target_physical_etag
                  AND ((v.read_nonce IS NULL AND v.stage_nonce IS NULL) OR v.read_nonce=? OR v.stage_nonce=?)
                """,p.owner,p.generation,p.file,p.config,observed.key(),observed.version(),observed.etag(),p.nonce,p.nonce);
    }

    private static java.sql.Timestamp timestamp(java.time.Instant value) {
        return value==null ? null : java.sql.Timestamp.from(value);
    }

    private static java.time.Instant instant(Object value) {
        return value==null ? null : ((java.sql.Timestamp)value).toInstant();
    }

    private void review(long file,long config,String operation) {
        jdbc.update("""
                UPDATE tb_file_publication_location SET status='REVIEW',next_retry_at=NULL
                WHERE file_id=? AND storage_config_id=? AND operation_hash=?
                """,file,config,operation);
    }

    void rememberCurrent(FileObject f) {
        String physical=f.getPhysicalObjectKey()==null ? f.getObjectKey() : f.getPhysicalObjectKey();
        String etag=f.getPhysicalEtag()==null ? f.getEtag() : f.getPhysicalEtag();
        String version=f.getPhysicalObjectKey()==null ? f.getObjectVersionId() : f.getPhysicalVersion();
        if (etag==null || f.getEtag()==null) return;
        var p=plan(f,f.getStorageConfigId(),Purpose.INSTALLED,null,null,physical,version,etag,f.readKey());
        if (f.getStatus()==FileStatus.DELETING && Set.of("CLEANED","REVIEW","RETIRED").contains(jdbc.queryForObject("""
                SELECT status FROM tb_file_publication_location WHERE file_id=? AND storage_config_id=? AND operation_hash=?
                """,String.class,p.file,p.config,p.operation))) return;
        ready(p,new Publication(f.readKey(),f.getObjectVersionId(),f.getEtag()));
    }

    record CleanupRoute(long config,long generation,byte[] digest) {}

    @org.springframework.transaction.annotation.Transactional(propagation=org.springframework.transaction.annotation.Propagation.MANDATORY)
    CleanupRoute captureImportCleanupRoute(long config) {
        if (configs.selectByIdForUpdate(config)==null) throw StorageFailure.metadataConflict();
        configs.captureCleanupRoute(config);
        Long generation=configs.capturedGeneration(config);
        if (generation==null) throw StorageFailure.metadataConflict();
        byte[] digest=jdbc.queryForObject("""
                SELECT route_digest FROM tb_file_cleanup_route WHERE storage_config_id=? AND route_generation=?
                """,byte[].class,config,generation);
        if (digest==null) throw StorageFailure.metadataConflict();
        return new CleanupRoute(config,generation,digest);
    }

    /** Freshly inserted import files already have verified physical and read identities. */
    @org.springframework.transaction.annotation.Transactional(propagation=org.springframework.transaction.annotation.Propagation.MANDATORY)
    void rememberImported(CleanupRoute route,List<FileObject> files) {
        var rows=files.stream().map(f->{
            String physical=f.getPhysicalObjectKey()==null ? f.getObjectKey() : f.getPhysicalObjectKey();
            String etag=f.getPhysicalEtag()==null ? f.getEtag() : f.getPhysicalEtag();
            String version=f.getPhysicalObjectKey()==null ? f.getObjectVersionId() : f.getPhysicalVersion();
            if (f.getId()==null || f.getStorageConfigId()!=route.config || f.isCleanupViaMigrationReceipts()
                    || physical==null || etag==null || f.readKey()==null || f.getEtag()==null)
                throw StorageFailure.metadataConflict();
            String operation=operationHash(Purpose.INSTALLED,null,null,physical,version,etag,f.readKey());
            return new Object[]{f.getId(),route.config,operation,physical,version,etag,f.readKey(),
                    f.getObjectVersionId(),f.getEtag(),route.generation,route.digest};
        }).toList();
        MetadataBatch.insert(jdbc,"""
                INSERT INTO tb_file_publication_location(file_id,storage_config_id,operation_hash,physical_key,
                    physical_version,physical_etag,read_key,read_version,read_etag,purpose,status,cleanup_scope,
                    cleanup_route_generation,cleanup_route_digest)
                VALUES
                ""","(?,?,?,?,?,?,?,?,?,'INSTALLED','READY','FILE_CONTENT',?,?)",rows);
    }

    private FileObject lock(long project,long file,long config,FileStatus status) {
        var owner=access.requireWritable(projects.selectByIdForUpdate(project));
        var row=files.selectByIdForUpdate(file);
        if (row==null || row.getProjectId()!=project || row.getStorageConfigId()!=config || row.getStatus()!=status
                || row.getOrigin()!=FileOrigin.S3 || owner.getStorageConfigId()!=config) throw StorageFailure.metadataConflict();
        return row;
    }

    private record LocationKey(long file,long config,String operation) {}
    private record LocationLease(LocationKey key,long generation,long binding,String route) {}
    private record LegacyWrite(FileObject file,AwsStorageConfig route,Plan plan,LocationLease lease) {}

    private LocationLease claimLocation(LocationKey key,long project) {
        long binding=projects.selectById(project).getBindingVersion();
        String route=configs.routeIdentity(key.config);
        int changed=jdbc.update("""
                UPDATE tb_file_publication_location SET maintenance_generation=maintenance_generation+1,
                    maintenance_until=CURRENT_TIMESTAMP(6)+INTERVAL 5 MINUTE,maintenance_binding=?,maintenance_route=?
                WHERE file_id=? AND storage_config_id=? AND operation_hash=?
                  AND (maintenance_until IS NULL OR maintenance_until<=CURRENT_TIMESTAMP(6))
                """,binding,route,key.file,key.config,key.operation);
        if (changed!=1) throw StorageFailure.unavailable();
        long generation=jdbc.queryForObject("""
                SELECT maintenance_generation FROM tb_file_publication_location WHERE file_id=? AND storage_config_id=? AND operation_hash=?
                """,Long.class,key.file,key.config,key.operation);
        return new LocationLease(key,generation,binding,route);
    }

    private void renewLocation(LocationLease lease,long project) {
        if (projects.selectById(project).getBindingVersion()!=lease.binding || !lease.route.equals(configs.routeIdentity(lease.key.config)))
            throw StorageFailure.metadataConflict();
        MetadataAccess.changed(jdbc.update("""
                UPDATE tb_file_publication_location SET maintenance_until=CURRENT_TIMESTAMP(6)+INTERVAL 5 MINUTE
                WHERE file_id=? AND storage_config_id=? AND operation_hash=? AND maintenance_generation=?
                  AND maintenance_until>CURRENT_TIMESTAMP(6)
                """,lease.key.file,lease.key.config,lease.key.operation,lease.generation));
    }

    private void releaseLocation(LocationLease lease) {
        jdbc.update("""
                UPDATE tb_file_publication_location SET maintenance_until=NULL WHERE file_id=? AND storage_config_id=?
                    AND operation_hash=? AND maintenance_generation=?
                """,lease.key.file,lease.key.config,lease.key.operation,lease.generation);
    }

    public Publication legacy(S3ObjectGateway gateway,AwsStorageConfig config,FileObject hint) {
        return legacy(gateway,config,hint,null);
    }

    private record Recovery(LocationKey key,long generation) {}

    private Publication legacy(S3ObjectGateway gateway,AwsStorageConfig config,FileObject hint,Recovery recovery) {
        if (hint.getProjectId()==null || hint.getId()==null) throw StorageFailure.metadataConflict();
        var work=tx.execute(status->{
            var f=lock(hint.getProjectId(),hint.getId(),config.getId(),FileStatus.AVAILABLE);
            if (f.getPublishedObjectKey()!=null || S3ObjectGateway.immutableVersion(f.getObjectVersionId()))
                return new LegacyWrite(f,null,null,null);
            var c=configs.selectByIdForUpdate(config.getId());
            if (c==null || c.getStatus()!=EnabledStatus.ENABLED) throw StorageFailure.metadataConflict();
            var plan=plan(f,config.getId(),Purpose.LEGACY,null,null,f.getObjectKey(),f.getObjectVersionId(),f.getEtag(),S3ObjectGateway.legacySnapshotKey(f));
            var lease=claimLocation(new LocationKey(f.getId(),c.getId(),plan.operation()),f.getProjectId());
            if (recovery!=null && (!lease.key.equals(recovery.key) || lease.generation!=recovery.generation+1))
                throw StorageFailure.metadataConflict();
            return new LegacyWrite(f,c,plan,lease);
        });
        if (work.plan==null) return new Publication(work.file.readKey(),work.file.getObjectVersionId(),work.file.getEtag());
        try {
            var copy=publish(gateway,work.route,work.route,work.file,work.plan,()->tx.executeWithoutResult(status->validateLegacy(work)),work.lease);
            return tx.execute(status->{
                validateLegacy(work);
                ready(work.plan,copy);
                MetadataAccess.changed(jdbc.update("""
                        UPDATE tb_file_object SET physical_object_key=object_key,physical_version=object_version_id,physical_etag=etag,
                            published_object_key=?,object_version_id=?,etag=? WHERE id=? AND status='AVAILABLE' AND published_object_key IS NULL
                        """,copy.key(),copy.version(),copy.etag(),work.file.getId()));
                return copy;
            });
        } catch (RuntimeException failure) {
            if (recovery!=null) deferLegacy(work.lease.key,work.lease.generation,true);
            throw failure;
        } finally { releaseLocation(work.lease); }
    }

    private void deferLegacy(LocationKey key,long generation,boolean claimed) {
        String lease=claimed ? "maintenance_until>CURRENT_TIMESTAMP(6)"
                : "(maintenance_until IS NULL OR maintenance_until<=CURRENT_TIMESTAMP(6)) AND (next_retry_at IS NULL OR next_retry_at<=CURRENT_TIMESTAMP(6))";
        jdbc.update("""
                UPDATE tb_file_publication_location SET status=IF(failures>=9,'REVIEW','PLANNED'),
                  next_retry_at=IF(failures>=9,NULL,TIMESTAMPADD(SECOND,LEAST(3600,30*POW(2,failures)),CURRENT_TIMESTAMP(6))),failures=failures+1
                WHERE file_id=? AND storage_config_id=? AND operation_hash=? AND purpose='LEGACY' AND owner_task_id IS NULL
                  AND status='PLANNED' AND maintenance_generation=? AND
                """+lease,key.file,key.config,key.operation,generation);
    }

    private void validateLegacy(LegacyWrite work) {
        var f=lock(work.file.getProjectId(),work.file.getId(),work.route.getId(),FileStatus.AVAILABLE);
        var config=configs.selectByIdForUpdate(work.route.getId());
        if (f.getPublishedObjectKey()!=null || !Objects.equals(f.getObjectKey(),work.plan.physicalKey)
                || !Objects.equals(f.getEtag(),work.plan.physicalEtag) || !Objects.equals(f.getObjectVersionId(),work.plan.physicalVersion)
                || config.getStatus()!=EnabledStatus.ENABLED || !Objects.equals(config.getConfigVersion(),work.route.getConfigVersion()))
            throw StorageFailure.metadataConflict();
        renewLocation(work.lease,f.getProjectId());
    }

    void recoverLegacy(S3ObjectGateway gateway) {
        var due=jdbc.query("""
                SELECT l.file_id,l.storage_config_id,l.operation_hash,l.maintenance_generation
                FROM tb_file_publication_location l JOIN tb_file_object f ON f.id=l.file_id
                JOIN tb_storage_project p ON p.id=f.project_id AND p.storage_config_id=l.storage_config_id
                JOIN tb_aws_storage_config c ON c.id=l.storage_config_id
                WHERE l.purpose='LEGACY' AND l.owner_task_id IS NULL AND l.status='PLANNED' AND f.status='AVAILABLE' AND f.origin='S3'
                  AND p.status='ENABLED' AND c.status='ENABLED' AND NOT EXISTS (
                      SELECT 1 FROM tb_file_operation_task t WHERE t.project_id=p.id AND t.task_type='STORAGE_MIGRATE' AND t.status='RUNNING'
                        AND (t.lease_until>CURRENT_TIMESTAMP(6) OR t.result->>'$.verified'='true'))
                  AND f.storage_config_id=l.storage_config_id AND f.published_object_key IS NULL
                  AND (f.object_version_id IS NULL OR BINARY f.object_version_id=BINARY 'null')
                  AND (l.next_retry_at IS NULL OR l.next_retry_at<=CURRENT_TIMESTAMP(6))
                  AND (l.maintenance_until IS NULL OR l.maintenance_until<=CURRENT_TIMESTAMP(6))
                ORDER BY l.file_id LIMIT 32
                """,(rs,n)->new Recovery(new LocationKey(rs.getLong(1),rs.getLong(2),rs.getString(3)),rs.getLong(4)));
        for (var candidate:due) {
            var key=candidate.key;
            try { legacy(gateway,configs.selectById(key.config),files.selectById(key.file),candidate); }
            catch (RuntimeException failure) {
                deferLegacy(key,candidate.generation,false);
                org.slf4j.LoggerFactory.getLogger(PublicationLocations.class).warn("Legacy publication {} pending review or retry ({})",key.file,failure.getClass().getSimpleName());
            }
        }
    }

    private static final String SUPERSEDED="""
            FROM tb_file_publication_location l JOIN tb_file_object f ON f.id=l.file_id
            LEFT JOIN tb_file_operation_task t ON t.id=l.owner_task_id
            WHERE l.cleanup_scope<>'REFERENCE' AND l.status IN ('PLANNED','RETIRED') AND f.status<>'DELETING'
              AND BINARY l.physical_key<>BINARY l.read_key
              AND ((t.claim_version>l.owner_generation OR (l.status='RETIRED' AND t.claim_version=l.owner_generation))
                   OR (l.purpose='LEGACY' AND l.owner_task_id IS NULL AND l.status='RETIRED'))
              AND (f.status='DELETED' OR f.storage_config_id<>l.storage_config_id OR (BINARY l.read_key<>BINARY COALESCE(f.published_object_key,f.object_key)
                AND BINARY l.read_key<>BINARY COALESCE(f.physical_object_key,f.object_key)))
              AND NOT (l.status='PLANNED' AND l.response_recorded_at IS NOT NULL
                AND (COALESCE(t.result->>'$.stage','') IN ('CONFIRMING','VERIFYING') OR (t.task_type='STORAGE_MIGRATE' AND t.status IN ('PENDING','RUNNING','RETRY'))))
            """;
    private record CleanupWork(FileObject file,Address address,LocationLease lease) {}

    void collectSuperseded(S3ObjectGateway gateway) {
        var due=jdbc.query("SELECT l.file_id,l.storage_config_id,l.operation_hash "+SUPERSEDED+"""
                 AND (l.next_retry_at IS NULL OR l.next_retry_at<=CURRENT_TIMESTAMP(6))
                 AND (l.maintenance_until IS NULL OR l.maintenance_until<=CURRENT_TIMESTAMP(6))
                 ORDER BY l.next_retry_at,l.file_id,l.storage_config_id,l.operation_hash LIMIT 32
                """,(rs,i)->new LocationKey(rs.getLong(1),rs.getLong(2),rs.getString(3)));
        for (var key:due) {
            CleanupWork work=null;
            try {
                work=tx.execute(status->prepareCleanup(key));
                if (work!=null) {
                    var claimed=work;
                    leases.keepAlive(()->tx.executeWithoutResult(status->renewLocation(claimed.lease,claimed.file.getProjectId())),
                            300,()->{ collect(gateway,claimed); return null; });
                }
            } catch (RuntimeException failure) {
                if (work!=null) jdbc.update("""
                        UPDATE tb_file_publication_location SET next_retry_at=CURRENT_TIMESTAMP(6)+INTERVAL 5 MINUTE
                        WHERE file_id=? AND storage_config_id=? AND operation_hash=? AND maintenance_generation=?
                        """,key.file,key.config,key.operation,work.lease.generation);
                org.slf4j.LoggerFactory.getLogger(PublicationLocations.class).warn("Superseded publication {} awaits cleanup",key.file);
            } finally { if (work!=null) releaseLocation(work.lease); }
        }
    }

    private CleanupWork prepareCleanup(LocationKey key) {
        var hint=files.selectById(key.file);
        projects.selectByIdForUpdate(hint.getProjectId());
        var file=files.selectByIdForUpdate(key.file);
        configs.selectByIdForUpdate(key.config);
        if (jdbc.queryForList("SELECT l.file_id "+SUPERSEDED+"""
                 AND l.file_id=? AND l.storage_config_id=? AND l.operation_hash=?
                 AND (l.next_retry_at IS NULL OR l.next_retry_at<=CURRENT_TIMESTAMP(6))
                 AND (l.maintenance_until IS NULL OR l.maintenance_until<=CURRENT_TIMESTAMP(6)) FOR UPDATE OF l
                """,Long.class,key.file,key.config,key.operation).isEmpty()) return null;
        var lease=claimLocation(key,file.getProjectId());
        // A new upload/migration claim cannot adopt a write that is already being removed.
        jdbc.update("UPDATE tb_file_publication_location SET status='RETIRED' WHERE file_id=? AND storage_config_id=? AND operation_hash=?",
                key.file,key.config,key.operation);
        return new CleanupWork(file,addresses(key.file,key).getFirst(),lease);
    }

    private void collect(S3ObjectGateway gateway,CleanupWork work) {
        var a=work.address;
        var key=work.lease.key;
        boolean removed;
        try {
            withCleanupCredentials(key.file,key.config,key.operation,a.generation,
                    route->removeRead(gateway,route,work.file,a.read,a.readVersion,a.readEtag,a.etag));
            removed=true;
        } catch (S3ObjectGateway.UnprovenVersion uncertain) { removed=false; }
        final boolean success=removed;
        tx.executeWithoutResult(status->{
            projects.selectByIdForUpdate(work.file.getProjectId());
            var current=files.selectByIdForUpdate(key.file);
            configs.selectByIdForUpdate(key.config);
            renewLocation(work.lease,current.getProjectId());
            if (current.getStatus()!=work.file.getStatus() || !Objects.equals(current.getStorageConfigId(),work.file.getStorageConfigId())
                    || !Objects.equals(current.readKey(),work.file.readKey()) || !Objects.equals(current.getPhysicalObjectKey(),work.file.getPhysicalObjectKey())
                    || !addresses(key.file,key).contains(a)) throw StorageFailure.metadataConflict();
            if (success) finishCleanup(key.file,key.config,key.operation,a.watch);
            else review(key.file,key.config,key.operation);
        });
    }

    private void finishCleanup(long file,long config,String operation,boolean watch) {
        // Only an unacknowledged write can still appear after a successful empty scan.
        jdbc.update("""
                UPDATE tb_file_publication_location SET status=?,next_retry_at=IF(?,CURRENT_TIMESTAMP(6)+INTERVAL 1 HOUR,NULL)
                WHERE file_id=? AND storage_config_id=? AND operation_hash=?
                """,watch?"RETIRED":"CLEANED",watch,file,config,operation);
    }

    private void withCleanupCredentials(long file,long config,String operation,Long generation,
            Consumer<AwsStorageConfig> cleanup) {
        var original=cleanupRoute(config,generation);
        try {
            runCleanup(original,cleanup);
        } catch (AwsServiceException failure) {
            if (!credentialDenied(failure)) throw failure;
            var replacement=configs.selectCleanupReplacement(file,config,operation,generation);
            if (replacement==null) throw failure;
            // Re-run every identity and bucket-policy check on the same pinned destination.
            runCleanup(replacement,cleanup);
        }
    }

    private static boolean credentialDenied(AwsServiceException failure) {
        return Set.of("FORBIDDEN","INVALID_CREDENTIALS").contains(StorageDependencyErrors.classify(failure));
    }

    private static void runCleanup(AwsStorageConfig route,Consumer<AwsStorageConfig> cleanup) {
        try { cleanup.accept(route); }
        catch (S3ObjectGateway.UnprovenVersion unknown) {
            if (unknown.getCause() instanceof AwsServiceException denied && credentialDenied(denied)) throw denied;
            throw unknown;
        }
    }

    private AwsStorageConfig cleanupRoute(long config,Long generation) {
        if (generation==null) throw new S3ObjectGateway.UnprovenVersion();
        var route=configs.selectCleanupRoute(config,generation);
        if (route==null) throw new S3ObjectGateway.UnprovenVersion();
        return route;
    }

    private S3ObjectGateway.Generation generation(long file,AwsStorageConfig config,String key,String etag) {
        if (etag==null) return null;
        var snapshot=jdbc.query("""
                SELECT l.write_nonce,l.object_modified_at FROM tb_file_publication_location l JOIN tb_file_cleanup_route r
                    ON r.storage_config_id=l.storage_config_id AND r.route_generation=l.cleanup_route_generation
                WHERE l.file_id=? AND l.storage_config_id=? AND BINARY r.destination_hash=BINARY ? AND BINARY l.read_key=BINARY ? AND BINARY l.read_etag=BINARY ?
                    AND cleanup_scope<>'REFERENCE' AND write_nonce IS NOT NULL AND response_recorded_at IS NOT NULL AND object_modified_at IS NOT NULL
                LIMIT 1
                """,(rs,i)->new S3ObjectGateway.Generation(key,etag,"publication-generation",rs.getString(1),rs.getTimestamp(2).toInstant()),
                file,config.getId(),config.getDestinationFingerprint(),key,etag);
        if (!snapshot.isEmpty()) return snapshot.getFirst();
        var original=jdbc.query("""
                SELECT result->>'$.nonce',result->>'$.providerLastModified' FROM tb_file_operation_task
                WHERE business_id=? AND task_type='UPLOAD_INIT' AND operation='UPLOAD_INIT'
                    AND payload->>'$.storageConfigId'=? AND BINARY (payload->>'$.objectKey')=BINARY ?
                    AND result->>'$.completionWitness'='true' AND BINARY (result->>'$.etag')=BINARY ?
                    AND JSON_TYPE(result->'$.providerLastModified')='STRING' LIMIT 1
                """,(rs,i)->new S3ObjectGateway.Generation(key,etag,"upload-session",rs.getString(1),java.time.Instant.parse(rs.getString(2))),
                file,config.getId(),key,etag);
        if (!original.isEmpty()) return original.getFirst();
        var imported=jdbc.query("""
                SELECT z.id, IF(BINARY e.physical_key=BINARY ?,e.physical_written_at,e.read_written_at) AS written_at
                FROM tb_zip_import_entry e JOIN tb_zip_import z ON z.id=e.import_id
                WHERE e.file_id=? AND z.storage_config_id=? AND (
                    (BINARY e.physical_key=BINARY ? AND BINARY e.physical_etag=BINARY ? AND e.physical_written_at IS NOT NULL)
                 OR (BINARY e.read_key=BINARY ? AND BINARY e.read_etag=BINARY ? AND e.read_written_at IS NOT NULL))
                AND EXISTS (SELECT 1 FROM tb_file_publication_location l JOIN tb_file_cleanup_route r
                    ON r.storage_config_id=l.storage_config_id AND r.route_generation=l.cleanup_route_generation
                    WHERE l.file_id=e.file_id AND l.storage_config_id=z.storage_config_id AND l.purpose='INSTALLED'
                      AND BINARY l.physical_key=BINARY e.physical_key AND BINARY l.read_key=BINARY e.read_key
                      AND BINARY r.destination_hash=BINARY ?) LIMIT 1
                """,(rs,i)->new S3ObjectGateway.Generation(key,etag,"zip-import",rs.getString(1),rs.getTimestamp(2).toInstant()),
                key,file,config.getId(),key,etag,key,etag,config.getDestinationFingerprint());
        return imported.isEmpty()?null:imported.getFirst();
    }

    private void removeRead(S3ObjectGateway gateway,AwsStorageConfig config,FileObject file,String key,String version,String etag,String sourceEtag) {
        var proof=S3ObjectGateway.immutableVersion(version)?null:generation(file.getId(),config,key,etag);
        if (proof==null) gateway.removePlanned(config,file,key,version,etag,sourceEtag);
        else gateway.removeControlled(config,proof);
    }

    void removeFailedSnapshots(S3ObjectGateway gateway,AwsStorageConfig config,FileObject file) {
        jdbc.query("""
                SELECT read_key,read_version,read_etag,physical_etag,operation_hash,cleanup_route_generation FROM tb_file_publication_location
                WHERE file_id=? AND storage_config_id=? AND purpose='UPLOAD' AND cleanup_scope<>'REFERENCE' AND status<>'CLEANED'
                """,rs->{
                    String key=rs.getString(1),version=rs.getString(2),etag=rs.getString(3),sourceEtag=rs.getString(4);
                    try { withCleanupCredentials(file.getId(),config.getId(),rs.getString(5),rs.getObject("cleanup_route_generation",Long.class),
                            route->removeRead(gateway,route,file,key,version,etag,sourceEtag)); }
                    catch (S3ObjectGateway.UnprovenVersion unknown) {
                        review(file.getId(),config.getId(),rs.getString(5)); throw unknown;
                    }
                },
                file.getId(),config.getId());
    }

    private record Address(long config,String operation,String physical,String version,String etag,String read,
                           String readVersion,String readEtag,Long generation,boolean content,boolean watch,String state) {}
    private record PurgePlan(FileObject file,com.fasterxml.jackson.databind.node.ObjectNode identity,List<Address> locations) {}

    private List<Address> addresses(long file,LocationKey key) {
        String filter=key==null?"":" AND storage_config_id=? AND operation_hash=?";
        Object[] args=key==null?new Object[]{file}:new Object[]{file,key.config,key.operation};
        return jdbc.query("""
                SELECT * FROM tb_file_publication_location WHERE file_id=? AND cleanup_scope<>'REFERENCE' AND status<>'CLEANED'
                """+filter+" ORDER BY storage_config_id,operation_hash FOR UPDATE",(rs,i)->new Address(rs.getLong("storage_config_id"),rs.getString("operation_hash"),
                        rs.getString("physical_key"),rs.getString("physical_version"),rs.getString("physical_etag"),
                        rs.getString("read_key"),rs.getString("read_version"),rs.getString("read_etag"),
                        rs.getObject("cleanup_route_generation",Long.class),"FILE_CONTENT".equals(rs.getString("cleanup_scope")),
                        (rs.getObject("owner_generation")!=null || "LEGACY".equals(rs.getString("purpose"))) && rs.getTimestamp("response_recorded_at")==null
                                && rs.getString("read_etag")==null && !rs.getString("physical_key").equals(rs.getString("read_key")),
                        rs.getString("status")),args);
    }

    private PurgePlan lockedPurge(FileObject hint,long batch,boolean install,LocationKey key) {
        var f=lock(hint.getProjectId(),hint.getId(),hint.getStorageConfigId(),FileStatus.DELETING);
        if (!Objects.equals(f.getRecycleBatchId(),batch)) throw StorageFailure.metadataConflict();
        if (f.getEtag()==null || Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM tb_version_release_file WHERE project_id=? AND file_id=? AND active)
                """,Boolean.class,f.getProjectId(),f.getId()))) throw new S3ObjectGateway.UnprovenVersion();
        if (Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM tb_file_publication_location WHERE file_id=? AND maintenance_until>CURRENT_TIMESTAMP(6))
                """,Boolean.class,hint.getId()))) throw StorageFailure.metadataConflict();
        if (install) rememberCurrent(f);
        var config=configs.selectByIdForUpdate(f.getStorageConfigId());
        var identity=com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.objectNode()
                .put("project",f.getProjectId()).put("binding",projects.selectById(f.getProjectId()).getBindingVersion())
                .put("config",config.getId()).put("configVersion",config.getConfigVersion()).put("route",configs.routeIdentity(config.getId()))
                .put("file",f.getId()).put("batch",batch).put("key",f.getObjectKey()).put("read",f.readKey())
                .put("version",f.getObjectVersionId()).put("etag",f.getEtag()).put("physical",f.getPhysicalObjectKey())
                .put("physicalVersion",f.getPhysicalVersion()).put("physicalEtag",f.getPhysicalEtag());
        return new PurgePlan(f,identity,addresses(f.getId(),key));
    }

    /** Legacy direct callers supply the already admitted recycle batch. */
    public void purge(S3ObjectGateway gateway,long fileId,long batch,String worker) {
        purge(gateway,fileId,batch,worker,ignored->{},()->{});
    }

    public void purge(S3ObjectGateway gateway,long fileId,long batch,String worker,
                      Consumer<com.fasterxml.jackson.databind.JsonNode> pin,Runnable fence) {
        var hint=files.selectById(fileId);
        if (hint==null) throw StorageFailure.metadataMissing();
        if (hint.getStatus()==FileStatus.DELETED && Objects.equals(hint.getRecycleBatchId(),batch)) return;
        var plan=tx.execute(status->{
            var prepared=lockedPurge(hint,batch,true,null);
            pin.accept(prepared.identity);
            return prepared;
        });
        var watching=new java.util.HashSet<String>();
        boolean reviewRequired=false;
        for (var address:plan.locations) {
            tx.executeWithoutResult(status->verifyPurge(plan,batch,address,fence));
            boolean removed;
            try {
                withCleanupCredentials(fileId,address.config,address.operation,address.generation,c->{
                    if (!address.content || !address.physical.equals(address.read) || !Objects.equals(address.version,address.readVersion))
                        removeRead(gateway,c,plan.file,address.read,address.readVersion,address.readEtag,address.etag);
                    if (address.content) {
                        var proof=S3ObjectGateway.immutableVersion(address.version)?null:generation(fileId,c,address.physical,address.etag);
                        if (proof==null) gateway.removePhysical(c,address.physical,address.version,address.etag);
                        else gateway.removeControlled(c,proof);
                    }
                });
                removed=true;
            } catch (S3ObjectGateway.UnprovenVersion uncertain) { removed=false; }
            final boolean success=removed;
            tx.executeWithoutResult(status->{
                verifyPurge(plan,batch,address,fence);
                if (success) finishCleanup(fileId,address.config,address.operation,address.watch);
                else review(fileId,address.config,address.operation);
            });
            if (success && address.watch) watching.add(address.config+":"+address.operation);
            if (!success) reviewRequired=true;
        }
        if (reviewRequired) throw new S3ObjectGateway.UnprovenVersion();
        tx.executeWithoutResult(status->{
            var current=verifyPurge(plan,batch,null,fence);
            // A late provider receipt can re-open a retired location during remote work.
            if (current.locations.stream().anyMatch(a->!a.watch || !"RETIRED".equals(a.state)
                    || !watching.contains(a.config+":"+a.operation))) throw StorageFailure.metadataConflict();
            MetadataAccess.changed(files.finalizeDeletion(hint.getProjectId(),fileId,batch,worker));
        });
    }

    private PurgePlan verifyPurge(PurgePlan saved,long batch,Address address,Runnable fence) {
        var current=lockedPurge(saved.file,batch,false,address==null?null:new LocationKey(saved.file.getId(),address.config,address.operation));
        fence.run();
        if (!current.identity.equals(saved.identity) || (address!=null && !current.locations.contains(address)))
            throw StorageFailure.metadataConflict();
        return current;
    }
}
