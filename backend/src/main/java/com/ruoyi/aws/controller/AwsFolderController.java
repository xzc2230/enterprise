package com.ruoyi.aws.controller;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.ruoyi.aws.controller.AwsStorageConfigController.Data;
import com.ruoyi.aws.domain.FileFolder;
import com.ruoyi.aws.domain.AwsValues.FolderStatus;
import com.ruoyi.aws.service.AwsFolderService;
import com.ruoyi.aws.service.StorageFailure;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import java.util.List;

@RestController
@RequestMapping("/api/aws/folders")
public class AwsFolderController extends MetadataControllerSupport {
    private final AwsFolderService folders;
    public AwsFolderController(AwsFolderService folders) { this.folders = folders; }

    public record NewFolder(Long projectId, Long parentId, String folderName) {}
    public record EditFolder(String folderName, Boolean restore, Long recycleBatchId, Long parentId) {}
    public record Folder(long id, long projectId, @JsonInclude(JsonInclude.Include.ALWAYS) Long parentId, String folderName,
                         int depth, FolderStatus status) {
        static Folder of(FileFolder row) {
            return new Folder(row.getId(),row.getProjectId(),row.getParentId(),row.getFolderName(),row.getDepth(),row.getStatus());
        }
    }

    @GetMapping("/tree")
    @PreAuthorize("@ss.hasPermi('aws:file:list')")
    public Data<List<Folder>> tree(@RequestParam long projectId, @RequestParam(required=false) Long parentId) {
        return new Data<>(folders.tree(projectId,parentId).stream().map(Folder::of).toList());
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("@ss.hasPermi('aws:file:upload')")
    public Data<Folder> create(@RequestBody NewFolder body) {
        return new Data<>(Folder.of(folders.createFolder(requiredId(body.projectId()),requiredId(body.parentId()),body.folderName())));
    }

    @PutMapping("/{id}")
    @PreAuthorize("#body.restore == true ? @ss.hasPermi('aws:file:restore') : @ss.hasPermi('aws:file:move')")
    public Data<Folder> edit(@PathVariable long id, @RequestBody EditFolder body) {
        if (Boolean.TRUE.equals(body.restore())) {
            return new Data<>(Folder.of(folders.restore(id,body.recycleBatchId(),body.parentId(),body.folderName())));
        }
        if (body.recycleBatchId() != null || body.parentId() != null) throw StorageFailure.invalidMetadata();
        return new Data<>(Folder.of(folders.rename(id,body.folderName())));
    }

    @PostMapping("/{id}/move")
    @PreAuthorize("@ss.hasPermi('aws:file:move')")
    public Data<Folder> move(@PathVariable long id, @RequestBody Target body) {
        return new Data<>(Folder.of(folders.moveFolder(id,requiredId(body.targetFolderId()))));
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("@ss.hasPermi('aws:file:remove')")
    public void recycle(@PathVariable long id, @RequestHeader("Idempotency-Key") String key) {
        folders.recycle(id,key);
    }
}
