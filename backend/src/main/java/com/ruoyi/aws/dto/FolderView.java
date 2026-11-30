package com.ruoyi.aws.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.ruoyi.aws.domain.AwsValues.FolderStatus;
import com.ruoyi.aws.domain.FileFolder;

public record FolderView(long id, long projectId, @JsonInclude(JsonInclude.Include.ALWAYS) Long parentId,
                         String folderName, int depth, FolderStatus status) {
    public static FolderView of(FileFolder row) {
        return new FolderView(row.getId(),row.getProjectId(),row.getParentId(),row.getFolderName(),row.getDepth(),row.getStatus());
    }
}
