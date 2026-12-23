package com.ruoyi.aws.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.ruoyi.aws.dto.FolderView;
import com.ruoyi.aws.dto.MetadataId;
import com.ruoyi.aws.controller.AwsStorageConfigController.Data;
import com.ruoyi.aws.service.AwsFolderService;
import com.ruoyi.aws.service.StorageFailure;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import java.util.List;

@RestController
@RequestMapping("/api/aws/folders")
public class AwsFolderController extends MetadataControllerSupport {
    private final AwsFolderService folders;
    public AwsFolderController(AwsFolderService folders) { this.folders = folders; }

    public record NewFolder(@MetadataId Long projectId, @MetadataId Long parentId, String folderName) {}
    public record EditFolder(String folderName, JsonNode restore, @MetadataId Long recycleBatchId, @MetadataId Long parentId) {
        public EditFolder {
            if (restore != null && !restore.isBoolean()) throw new IllegalArgumentException("Expected a boolean restore flag");
        }

        public boolean restoring() { return restore != null && restore.booleanValue(); }
    }

    @GetMapping("/tree")
    @PreAuthorize("@ss.hasPermi('aws:file:list')")
    public Data<List<FolderView>> tree(@RequestParam long projectId, @RequestParam(required=false) Long parentId) {
        return new Data<>(folders.tree(projectId,parentId).stream().map(FolderView::of).toList());
    }

    @GetMapping("/{id}/storage-path")
    @PreAuthorize("@ss.hasPermi('aws:file:list')")
    public Data<String> storagePath(@PathVariable long id,@RequestParam long projectId) {
        return new Data<>(folders.storagePath(projectId,id));
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("@ss.hasPermi('aws:file:upload')")
    public Data<FolderView> create(@RequestBody NewFolder body) {
        return new Data<>(FolderView.of(folders.createFolder(requiredId(body.projectId()),requiredId(body.parentId()),body.folderName())));
    }

    @PutMapping("/{id}")
    @PreAuthorize("#body.restoring() ? @ss.hasPermi('aws:file:restore') : @ss.hasPermi('aws:file:move')")
    public Data<FolderView> edit(@PathVariable long id, @RequestBody EditFolder body) {
        if (body.restoring()) {
            return new Data<>(folders.restore(id,body.recycleBatchId(),body.parentId(),body.folderName()));
        }
        if (body.recycleBatchId() != null || body.parentId() != null) throw StorageFailure.invalidMetadata();
        return new Data<>(FolderView.of(folders.rename(id,body.folderName())));
    }

    @PostMapping("/{id}/move")
    @PreAuthorize("@ss.hasPermi('aws:file:move')")
    public Data<FolderView> move(@PathVariable long id, @RequestBody Target body) {
        return new Data<>(FolderView.of(folders.moveFolder(id,requiredId(body.targetFolderId()))));
    }

    @DeleteMapping("/{id}")
    @PreAuthorize("@ss.hasPermi('aws:file:remove')")
    public ResponseEntity<Void> recycle(@PathVariable long id,@RequestHeader("Idempotency-Key") String key,
            @RequestParam(defaultValue="false") boolean permanent) {
        folders.recycle(id,key,permanent);
        return permanent ? ResponseEntity.accepted().build() : ResponseEntity.noContent().build();
    }
}
