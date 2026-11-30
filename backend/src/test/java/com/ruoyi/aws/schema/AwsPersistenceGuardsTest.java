package com.ruoyi.aws.schema;

import com.ruoyi.aws.domain.AwsValues.FileRole;
import com.ruoyi.aws.domain.AwsValues.FileStatus;
import com.ruoyi.aws.domain.AwsValues.ReleaseStatus;
import com.ruoyi.aws.domain.AwsValues.TaskStatus;
import com.ruoyi.aws.domain.FileOperationTask;
import com.ruoyi.aws.domain.VersionReleaseFile;
import com.ruoyi.aws.mapper.FileObjectMapper;
import com.ruoyi.aws.mapper.FileOperationTaskMapper;
import com.ruoyi.aws.mapper.StorageProjectMapper;
import com.ruoyi.aws.mapper.VersionReleaseFileMapper;
import com.ruoyi.aws.mapper.VersionReleaseMapper;
import org.apache.ibatis.session.SqlSessionFactory;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.annotation.Transactional;

import java.sql.SQLException;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Transactional
class AwsPersistenceGuardsTest extends AwsDatabaseFixture {
    private static final String ACTOR = "user:1";

    @Autowired FileObjectMapper files;
    @Autowired FileOperationTaskMapper tasks;
    @Autowired StorageProjectMapper projects;
    @Autowired VersionReleaseFileMapper links;
    @Autowired SqlSessionFactory sessions;

    @Test
    void ordinaryFileEditPreservesLifecycleAndStorageIdentity() {
        long project = createProject("file-edits");
        long source = projects.selectByIdForUpdate(project).getStorageConfigId();
        long id = file(project, root(project), "AVAILABLE");
        var stale = files.selectByIdForUpdate(id);
        stale.setStatus(FileStatus.DELETED);
        stale.setPurgeAfter(Instant.now());
        stale.setStorageConfigId(createConfiguration());
        stale.setObjectKey("old-key");
        stale.setDisplayName("edited");
        assertThat(files.update(stale)).isOne();
        var stored = files.selectById(id);
        assertThat(stored.getStatus()).isEqualTo(FileStatus.AVAILABLE);
        assertThat(stored.getStorageConfigId()).isEqualTo(source);
        assertThat(stored.getObjectKey()).isNotEqualTo("old-key");
        assertThat(stored.getPurgeAfter()).isNull();
        assertThat(stored.getDisplayName()).isEqualTo("edited");
    }

    @Test
    void staleProjectEditCannotUndoNewBinding() {
        long project = createProject("stale");
        var old = projects.selectByIdForUpdate(project);
        long target = createConfiguration();
        jdbc.update("UPDATE tb_storage_project SET storage_config_id=? WHERE id=?", target, project);
        old.setRootPrefix("stale/");
        old.setProjectName("renamed");
        assertThat(projects.update(old)).isOne();
        assertThat(projects.selectById(project).getStorageConfigId()).isEqualTo(target);
        assertThat(projects.selectById(project).getRootPrefix()).isEqualTo("root/");
    }

    @Test
    void membershipRequiresDraftAndAvailableFile() {
        long project = createProject("membership");
        projects.selectByIdForUpdate(project);
        long folder = root(project);
        long available = file(project, folder, "AVAILABLE");
        long uploading = file(project, folder, "UPLOADING");
        long draft = release(project, "DRAFT");
        assertThat(links.insert(link(project, release(project, "PUBLISHED"), available))).isZero();
        assertThat(links.insert(link(project, release(project, "OFFLINE"), available))).isZero();
        assertThat(links.insert(link(project, draft, uploading))).isZero();
        assertThat(links.insert(link(project, draft, available))).isOne();
        assertThat(links.countReferences(available)).isOne();
        assertThat(links.unlink(project, draft, available, FileRole.PACKAGE, "user:2")).isOne();
        assertThat(links.countReferences(available)).isZero();
        assertThat(links.insert(link(project, draft, available))).isPositive();
        var restored = links.selectById(draft, available, FileRole.PACKAGE);
        assertThat(restored.getUnlinkedBy()).isEqualTo("user:2");
        assertThat(restored.getUnlinkedAt()).isNotNull();
    }

    @Test
    void publicationAndHistoricalReferencesProtectTheWholePurgeLifecycle() {
        long project = createProject("release-guards");
        projects.selectByIdForUpdate(project);
        long file = file(project, root(project), "AVAILABLE");
        long release = release(project, "DRAFT");
        var membership = link(project, release, file);
        assertThat(links.insert(membership)).isOne();
        jdbc.update("UPDATE tb_version_release SET status='PUBLISHED' WHERE id=?", release);
        assertThat(links.countPublishedReferences(file)).isOne();
        requireStatement(FileObjectMapper.class, "recycle");
        requireStatement(VersionReleaseFileMapper.class, "unlink");
        long batch = task(project, "RECYCLE", "PENDING").getId();
        Instant now = Instant.now();
        Instant due = now.plusSeconds(600);
        assertThat(files.recycle(project, file, batch, now, due, ACTOR)).isZero();
        assertThat(links.unlink(project, release, file, FileRole.PACKAGE, ACTOR)).isZero();
        jdbc.update("UPDATE tb_version_release SET status='OFFLINE' WHERE id=?", release);
        assertThat(files.recycle(project, file, batch, now, due, ACTOR)).isOne();
        assertThat(files.recycle(project, file, batch, now, due, ACTOR)).isZero();
        assertThat(files.restoreFromBatch(project, file, batch + 1, ACTOR)).isZero();
        assertThat(files.restoreFromBatch(project, file, batch, ACTOR)).isOne();
        assertThat(files.recycle(project, file, batch, now, due, ACTOR)).isZero();
        batch = task(project, "RECYCLE", "PENDING").getId();
        assertThat(files.recycle(project, file, batch, now, due, ACTOR)).isOne();
        assertThat(files.beginPurge(project, file, batch, due.plusSeconds(1), ACTOR)).isZero();
        assertThat(links.unlink(project, release, file, FileRole.PACKAGE, "user:2")).isOne();
        assertThat(links.countReferences(file)).isZero();
        assertThat(links.selectList(release)).isEmpty();
        assertThat(links.selectById(release, file, FileRole.PACKAGE)).isNull();
        assertThat(jdbc.queryForObject("""
                SELECT updated_by FROM tb_version_release_file
                WHERE release_id=? AND file_id=? AND file_role='PACKAGE' AND unlinked_at IS NOT NULL
                """, String.class, release, file)).isEqualTo("user:2");
        assertThat(links.insert(membership)).isZero();
        assertThat(files.beginPurge(project, file, batch, now, ACTOR)).isZero();
        assertThat(files.finalizeDeletion(project, file, batch, ACTOR)).isZero();
        assertThat(files.beginPurge(project, file, batch, due.plusSeconds(1), ACTOR)).isOne();
        assertThat(files.restoreFromBatch(project, file, batch, ACTOR)).isZero();
        assertThat(files.finalizeDeletion(project, file, batch, ACTOR)).isOne();
        assertThat(files.finalizeDeletion(project, file, batch, ACTOR)).isZero();
    }

    @Test
    void runningTasksRequireLeasesAndOnlyTheCurrentClaimCanFinish() {
        long project = createProject("leases");
        var row = task(project, "COPY", "PENDING");
        long id = row.getId();
        assertThatThrownBy(() -> jdbc.update("UPDATE tb_file_operation_task SET status='RUNNING' WHERE id=?", id))
                .rootCause().isInstanceOfSatisfying(SQLException.class, e -> assertThat(e.getErrorCode()).isEqualTo(3819));
        var pending = tasks.selectById(id);
        pending.setStatus(TaskStatus.RUNNING);
        assertThat(tasks.update(pending)).isZero();
        pending.setKeyHash("c".repeat(64));
        assertThat(tasks.insert(pending)).isZero();
        Instant now = Instant.now();
        assertThat(tasks.claim(id, 0, now, null, ACTOR)).isZero();
        assertThat(tasks.claim(id, 0, now, now, ACTOR)).isZero();
        assertThat(tasks.claim(id, 0, now, now.plusSeconds(60), ACTOR)).isOne();
        assertThat(tasks.claim(id, 1, now.plusSeconds(10), now.plusSeconds(90), ACTOR)).isZero();
        var originalWorker = tasks.selectById(id);
        Instant expired = now.plusSeconds(61);
        assertThat(tasks.selectDueForUpdate(expired, 10)).extracting(FileOperationTask::getId).contains(id);
        assertThat(tasks.claim(id, 0, expired, expired.plusSeconds(60), ACTOR)).isZero();
        assertThat(tasks.claim(id, 1, expired, expired.plusSeconds(60), ACTOR)).isOne();
        originalWorker.setStatus(TaskStatus.SUCCEEDED);
        assertThat(tasks.update(originalWorker)).isZero();
        var newWorker = tasks.selectById(id);
        newWorker.setStatus(TaskStatus.SUCCEEDED);
        assertThat(tasks.update(newWorker)).isOne();
        assertThat(tasks.claim(id, 3, expired, expired.plusSeconds(60), ACTOR)).isZero();
    }

    @Test
    void rebindRequiresAnEmptyProjectOrAMatchingVerifiedMigration() {
        long project = createProject("rebind");
        long source = projects.selectByIdForUpdate(project).getStorageConfigId();
        long target = createConfiguration();
        requireStatement(StorageProjectMapper.class, "rebindEmpty");
        assertThat(projects.rebindEmpty(project, source, target, 1, ACTOR)).isZero();
        assertThat(projects.rebindEmpty(project, source, target, 0, ACTOR)).isOne();
        assertThat(projects.rebindEmpty(project, target, source, 0, ACTOR)).isZero();
        long file = file(project, root(project), "AVAILABLE");
        assertThat(projects.rebindEmpty(project, target, source, 1, ACTOR)).isZero();
        var migration = task(project, "STORAGE_MIGRATE", "PENDING");
        long id = migration.getId();
        jdbc.update("""
                UPDATE tb_file_operation_task SET payload=JSON_OBJECT('sourceConfigId', ?, 'targetConfigId', ?,
                    'bindingVersion', 1), result=JSON_OBJECT('verified', TRUE) WHERE id=?
                """, target, source, id);
        assertThat(projects.completeMigration(project, target, source, 1, id, 0, ACTOR)).isZero();
        jdbc.update("UPDATE tb_file_operation_task SET status='SUCCEEDED' WHERE id=?", id);
        assertThat(projects.completeMigration(project, target, source, 1, id, 1, ACTOR)).isZero();
        jdbc.update("UPDATE tb_file_operation_task SET result=JSON_OBJECT('verified', FALSE) WHERE id=?", id);
        assertThat(projects.switchMigratedFiles(project, target, source, 1, id, 0, ACTOR)).isZero();
        jdbc.update("UPDATE tb_file_operation_task SET result=JSON_OBJECT('verified', TRUE) WHERE id=?", id);
        assertThat(projects.switchMigratedFiles(project, target, createConfiguration(), 1, id, 0, ACTOR)).isZero();
        var staleFile = files.selectById(file);
        assertThat(projects.completeMigration(project, target, source, 1, id, 0, ACTOR)).isZero();
        assertThat(projects.switchMigratedFiles(project, target, source, 1, id, 0, ACTOR)).isOne();
        assertThat(projects.completeMigration(project, target, source, 1, id, 0, ACTOR)).isOne();
        assertThat(files.update(staleFile)).isOne();
        assertThat(files.selectById(file).getStorageConfigId()).isEqualTo(source);
        assertThat(projects.selectById(project).getStorageConfigId()).isEqualTo(source);
        assertThat(projects.completeMigration(project, target, source, 1, id, 0, ACTOR)).isZero();
    }

    @Test
    void foreignKeysRejectCrossProjectFolderFileAndReleaseRelations() {
        long project = createProject("left");
        long other = createProject("right");
        long leftRoot = root(project);
        long rightRoot = root(other);
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO tb_file_folder (project_id,parent_id,folder_name,path_cache,depth,status,created_by,updated_by)
                VALUES (?,?,'child','/child',1,'ACTIVE','user:1','user:1')
                """, project, rightRoot)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> file(project, rightRoot, "AVAILABLE")).isInstanceOf(DataIntegrityViolationException.class);
        long leftFile = file(project, leftRoot, "AVAILABLE");
        long rightFile = file(other, rightRoot, "AVAILABLE");
        long draft = release(project, "DRAFT");
        assertThatThrownBy(() -> rawLink(project, draft, rightFile)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> rawLink(other, draft, rightFile)).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(links.insert(link(project, draft, leftFile))).isOne();
    }

    @Test
    void draftReferenceBlocksPurgeAndRecycledFileBlocksPublication(@Autowired VersionReleaseMapper releases) {
        long project = createProject("draft-ref");
        projects.selectByIdForUpdate(project);
        long file = file(project, root(project), "AVAILABLE");
        long release = release(project, "DRAFT");
        assertThat(links.insert(link(project, release, file))).isOne();
        long batch = task(project, "RECYCLE", "PENDING").getId();
        Instant now = Instant.now();
        Instant due = now.plusSeconds(60);
        assertThat(files.recycle(project, file, batch, now, due, ACTOR)).isOne();
        assertThat(files.beginPurge(project, file, batch, due.plusSeconds(1), ACTOR)).isZero();
        var draft = releases.selectById(release);
        draft.setStatus(ReleaseStatus.PUBLISHED);
        draft.setPublishTime(now);
        assertThat(releases.update(draft)).isZero();
    }

    private void requireStatement(Class<?> mapper, String name) {
        assertThat(sessions.getConfiguration().hasStatement(mapper.getName() + "." + name)).as(name).isTrue();
    }

    private long root(long project) {
        jdbc.update("""
                INSERT INTO tb_file_folder (project_id,folder_name,path_cache,depth,status,created_by,updated_by)
                VALUES (?,'/','/',0,'ACTIVE','user:1','user:1')
                """, project);
        return lastId();
    }

    private long file(long project, long folder, String status) {
        String key = UUID.randomUUID().toString();
        jdbc.update("""
                INSERT INTO tb_file_object (project_id,folder_id,storage_config_id,display_name,object_key,origin,
                    size_bytes,sha256,status,created_by,updated_by)
                SELECT id,?,storage_config_id,?,?,'S3',100,REPEAT('a',64),?,'user:1','user:1'
                FROM tb_storage_project WHERE id=?
                """, folder, key, key, status, project);
        return lastId();
    }

    private long release(long project, String status) {
        jdbc.update("""
                INSERT INTO tb_version_release (release_no,project_id,merchant_no,platform,channel,release_type,version,
                    status,created_by,updated_by)
                SELECT ?,id,merchant_no,'android','stable','package','1',?,'user:1','user:1'
                FROM tb_storage_project WHERE id=?
                """, UUID.randomUUID().toString(), status, project);
        return lastId();
    }

    private FileOperationTask task(long project, String type, String status) {
        FileOperationTask row = new FileOperationTask();
        row.setProjectId(project);
        row.setMerchantNo(projects.selectById(project).getMerchantNo());
        row.setTaskType(type);
        row.setOperation(type);
        row.setSubjectId(ACTOR);
        row.setKeyHash(UUID.randomUUID().toString().replace("-", "").repeat(2));
        row.setPayloadHash("b".repeat(64));
        row.setPayload("{}");
        row.setStatus(TaskStatus.valueOf(status));
        row.setCreatedBy(ACTOR);
        tasks.insert(row);
        return row;
    }

    private void rawLink(long project, long release, long file) {
        jdbc.update("""
                INSERT INTO tb_version_release_file (project_id,release_id,file_id,file_role,sort_order,required_flag,
                    created_by,updated_by) VALUES (?,?,?,'PACKAGE',1,TRUE,'user:1','user:1')
                """, project, release, file);
    }

    private VersionReleaseFile link(long project, long release, long file) {
        VersionReleaseFile row = new VersionReleaseFile();
        row.setProjectId(project);
        row.setReleaseId(release);
        row.setFileId(file);
        row.setFileRole(FileRole.PACKAGE);
        row.setSortOrder(1);
        row.setRequiredFlag(true);
        row.setCreatedBy(ACTOR);
        return row;
    }
}
