package com.ruoyi.aws.controller;

import com.ruoyi.aws.controller.AwsStorageConfigController.Data;
import com.ruoyi.aws.domain.AwsValues.FileStatus;
import com.ruoyi.aws.dto.FileView;
import com.ruoyi.aws.dto.MetadataId;
import com.ruoyi.aws.service.AwsFileService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/aws")
public class AwsFileController extends MetadataControllerSupport {
    private final AwsFileService files;
    public AwsFileController(AwsFileService files) { this.files = files; }

    public record Rename(String displayName) {}
    public record Restore(@MetadataId Long recycleBatchId, @MetadataId Long targetFolderId, String displayName) {}

    @GetMapping("/files")
    @PreAuthorize("@ss.hasPermi('aws:file:list')")
    public Data<AwsFileService.Page<FileView>> list(@RequestParam long projectId, @RequestParam(required=false) Long folderId,
            @RequestParam(required=false) String search, @RequestParam(required=false) FileStatus status,
            @RequestParam(defaultValue="1") int page, @RequestParam(defaultValue="20") int pageSize) {
        return new Data<>(files.list(projectId,folderId,search,status,page,pageSize));
    }

    @GetMapping("/recycle-bin")
    @PreAuthorize("@ss.hasPermi('aws:file:list')")
    public Data<AwsFileService.Page<AwsFileService.RecycleEntry>> bin(@RequestParam long projectId,
            @RequestParam(defaultValue="1") int page, @RequestParam(defaultValue="20") int pageSize) {
        return new Data<>(files.recycleBin(projectId,page,pageSize));
    }

    @GetMapping("/files/{id}")
    @PreAuthorize("@ss.hasPermi('aws:file:list')")
    public Data<AwsFileService.Detail> get(@PathVariable long id) { return new Data<>(files.get(id)); }

    @PutMapping("/files/{id}/rename")
    @PreAuthorize("@ss.hasPermi('aws:file:move')")
    public Data<FileView> rename(@PathVariable long id, @RequestBody Rename body) {
        return new Data<>(files.rename(id,body.displayName()));
    }

    @PostMapping("/files/{id}/move")
    @PreAuthorize("@ss.hasPermi('aws:file:move')")
    public Data<FileView> move(@PathVariable long id, @RequestBody Target body) {
        return new Data<>(files.move(id,requiredId(body.targetFolderId())));
    }

    @DeleteMapping("/files/{id}")
    @PreAuthorize("@ss.hasPermi('aws:file:remove')")
    public ResponseEntity<Void> recycle(@PathVariable long id,@RequestHeader("Idempotency-Key") String key,
            @RequestParam(defaultValue="false") boolean permanent) {
        files.recycleWithKey(id,key,permanent);
        return permanent ? ResponseEntity.accepted().build() : ResponseEntity.noContent().build();
    }

    @PostMapping("/files/{id}/restore")
    @PreAuthorize("@ss.hasPermi('aws:file:restore')")
    public Data<FileView> restore(@PathVariable long id, @RequestBody Restore body) {
        return new Data<>(files.restore(id,body.recycleBatchId(),body.targetFolderId(),body.displayName()));
    }

    @DeleteMapping("/files/{id}/failed-record")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("@ss.hasPermi('aws:file:remove')")
    public void dismissFailed(@PathVariable long id) { files.dismissFailed(id); }
}
