package com.ruoyi.aws.mapper;

import com.ruoyi.aws.domain.AwsValues.FailureKind;
import com.ruoyi.aws.domain.FileObject;
import java.time.Instant;
import java.util.List;
import org.apache.ibatis.annotations.Param;

public interface FileObjectMapper {
    /** Hold the project's row lock for tree, file lifecycle, and release membership writes. */
    int recycle(@Param("projectId") long projectId, @Param("fileId") long fileId,
                @Param("batchId") long batchId, @Param("now") Instant now, @Param("purgeAfter") Instant purgeAfter,
                @Param("actor") String actor);

    int beginPurge(@Param("projectId") long projectId, @Param("fileId") long fileId,
                   @Param("batchId") long batchId, @Param("now") Instant now, @Param("actor") String actor);

    int finalizeDeletion(@Param("projectId") long projectId, @Param("fileId") long fileId,
                         @Param("batchId") long batchId, @Param("actor") String actor);

    int markFailed(@Param("projectId") long projectId, @Param("fileId") long fileId,
                   @Param("kind") FailureKind kind, @Param("actor") String actor);

    /** Call after verifying the complete S3 object against the immutable upload reservation. */
    int confirmUpload(@Param("projectId") long projectId, @Param("fileId") long fileId,
                      @Param("etag") String etag, @Param("actor") String actor);

    int confirmVerifiedUpload(@Param("projectId") long projectId,@Param("fileId") long fileId,
                              @Param("etag") String etag,@Param("version") String version,@Param("publishedKey") String publishedKey, @Param("physicalEtag") String physicalEtag,
                              @Param("physicalVersion") String physicalVersion,@Param("actor") String actor);

    FileObject selectById(@Param("id") long id);

    List<FileObject> selectList(@Param("projectId") long projectId, @Param("folderId") long folderId);

    int insert(FileObject row);

    /** The caller holds the writable project's lock for the entire import commit. */
    int insertAvailableBatch(@Param("rows") List<FileObject> rows);

    int update(FileObject row);

    int renameFailed(@Param("projectId") long projectId, @Param("fileId") long fileId,
                     @Param("name") String name, @Param("actor") String actor);

    int dismissFailed(@Param("projectId") long projectId, @Param("fileId") long fileId,
                      @Param("actor") String actor);

    FileObject selectByIdForUpdate(@Param("id") long id);

    List<FileObject> selectRecycleBatch(@Param("projectId") long projectId, @Param("batchId") long batchId);

    int restoreFromBatch(
            @Param("projectId") long projectId,
            @Param("fileId") long fileId,
            @Param("batchId") long batchId,
            @Param("actor") String actor);
}
