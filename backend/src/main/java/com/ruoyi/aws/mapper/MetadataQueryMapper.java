package com.ruoyi.aws.mapper;

import com.ruoyi.aws.domain.FileObject;
import com.ruoyi.aws.service.AwsFileService.RecycleEntry;
import com.ruoyi.aws.service.AwsFileService.Reference;
import com.ruoyi.aws.service.AwsFileService.Location;
import org.apache.ibatis.annotations.Param;

import java.util.List;

public interface MetadataQueryMapper {
    record Filter(long project, Long folder, String search, String status, long offset, int limit) {}

    List<FileObject> list(Filter filter);
    long count(Filter filter);
    List<RecycleEntry> bin(Filter filter);
    long binCount(Filter filter);
    List<Reference> references(@Param("project") long project, @Param("id") long id);
    Location location(@Param("project") long project, @Param("id") long id);
    int snapshotBatch(@Param("project") long project, @Param("batch") long batch);
    int recordRootRestore(@Param("project") long project, @Param("batch") long batch, @Param("target") long target,
                          @Param("name") String name, @Param("actor") String actor,
                          @Param("response") String response, @Param("members") String members);
    int recordMemberRestore(@Param("project") long project, @Param("batch") long batch, @Param("file") long file,
                            @Param("target") long target, @Param("name") String name, @Param("actor") String actor,
                            @Param("response") String response);
    int restore(@Param("projectId") long project, @Param("id") long id, @Param("batch") long batch,
                @Param("folder") long folder, @Param("name") String name, @Param("actor") String actor);
}
