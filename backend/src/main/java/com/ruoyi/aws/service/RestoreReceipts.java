package com.ruoyi.aws.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ruoyi.aws.domain.FileOperationTask;
import com.ruoyi.aws.dto.FileView;
import com.ruoyi.aws.dto.FolderView;
import com.ruoyi.aws.mapper.MetadataQueryMapper;
import org.springframework.stereotype.Component;
import java.util.Map;

import static com.ruoyi.aws.service.MetadataAccess.actor;
import static com.ruoyi.aws.service.MetadataAccess.changed;

@Component
class RestoreReceipts {
    private final ObjectMapper json;
    private final MetadataQueryMapper queries;

    RestoreReceipts(ObjectMapper json, MetadataQueryMapper queries) {
        this.json = json;
        this.queries = queries;
    }

    FolderView folderResponse(FileOperationTask task) {
        return decode(result(task).path("response"),FolderView.class);
    }

    FileView fileResponse(FileOperationTask task, long fileId) {
        JsonNode result = result(task);
        if ("RECYCLE_FILE".equals(task.getOperation())) {
            if (!Long.valueOf(fileId).equals(task.getBusinessId())) throw StorageFailure.metadataConflict();
            return decode(result.path("response"),FileView.class);
        }
        String key = Long.toString(fileId);
        JsonNode member = result.path("restoredMembers").path(key).path("response");
        if (member.isMissingNode()) member = result.path("subtreeFiles").path(key);
        return decode(member,FileView.class);
    }

    void recordFolder(long batch, FolderView restored, Map<Long,FileView> members) {
        changed(queries.recordRootRestore(restored.projectId(),batch,restored.parentId(),restored.folderName(),actor(),
                encode(restored),encode(members)));
    }

    void recordFile(FileOperationTask task, FileView file) {
        if ("RECYCLE_FILE".equals(task.getOperation())) {
            changed(queries.recordRootRestore(file.projectId(),task.getId(),file.folderId(),file.displayName(),
                    actor(),encode(file),"{}"));
        } else {
            changed(queries.recordMemberRestore(file.projectId(),task.getId(),file.id(),file.folderId(),
                    file.displayName(),actor(),encode(file)));
        }
    }

    private JsonNode result(FileOperationTask task) {
        if (task == null || task.getResult() == null) throw StorageFailure.metadataConflict();
        try {
            return json.readTree(task.getResult());
        } catch (JsonProcessingException error) {
            throw StorageFailure.metadataConflict();
        }
    }

    private <T> T decode(JsonNode snapshot, Class<T> type) {
        // Earlier receipts contain a name and target, but cannot reproduce a complete original response.
        if (!snapshot.isObject()) throw StorageFailure.metadataConflict();
        try {
            return json.treeToValue(snapshot,type);
        } catch (JsonProcessingException error) {
            throw StorageFailure.metadataConflict();
        }
    }

    private String encode(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (JsonProcessingException error) {
            throw new IllegalStateException("Could not serialize restore receipt",error);
        }
    }
}
