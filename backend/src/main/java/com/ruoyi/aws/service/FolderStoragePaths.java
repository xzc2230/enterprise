package com.ruoyi.aws.service;

import com.ruoyi.aws.domain.FileFolder;
import com.ruoyi.aws.domain.StorageProject;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Component;

@Component
class FolderStoragePaths {
    private final MetadataAccess db;

    FolderStoragePaths(MetadataAccess db) {
        this.db = db;
    }

    // A folder keeps its physical prefix through application-level renames and moves.
    String pin(StorageProject project, FileFolder folder) {
        var pending = new ArrayDeque<FileFolder>();
        var visited = new HashSet<Long>();
        while (folder.getParentId() != null && folder.getS3Prefix() == null) {
            if (!visited.add(folder.getId())) throw StorageFailure.metadataConflict();
            pending.push(folder);
            folder = db.target(project.getId(),folder.getParentId());
        }
        String prefix = folder.getS3Prefix() == null ? "" : folder.getS3Prefix();
        while (!pending.isEmpty()) {
            FileFolder current = pending.pop();
            prefix = newChild(project,prefix,current.getFolderName());
            current.setS3Prefix(prefix);
            try {
                MetadataAccess.changed(db.folders.pinStoragePrefix(current));
            } catch (DuplicateKeyException duplicate) {
                throw StorageFailure.folderPathConflict();
            }
        }
        return prefix;
    }

    String newChild(StorageProject project, String parent, String name) {
        // Protect reserved object namespaces while keeping ordinary folder names readable.
        String segment = switch (name) {
            case "objects" -> "%6Fbjects";
            case ".file-center" -> "%2Efile-center";
            case ".file-center-versions" -> "%2Efile-center-versions";
            default -> name.replace("%","%25");
        };
        String prefix = parent + segment + "/";
        fullKey(project,prefix);
        // Recycling or renaming a folder leaves its objects at the original prefix.
        if (db.folders.storagePrefixInUse(project.getId(),prefix)) {
            prefix = parent + ".file-center-versions/" + UUID.randomUUID() + "/" + segment + "/";
            fullKey(project,prefix);
        }
        return prefix;
    }

    static String fullKey(StorageProject project, String tail) {
        String key = project.getRootPrefix() + "/objects/by-folder/" + tail;
        if (key.codePointCount(0,key.length()) > 512 || key.getBytes(StandardCharsets.UTF_8).length > 1024)
            throw StorageFailure.storagePathTooLong();
        return key;
    }
}
