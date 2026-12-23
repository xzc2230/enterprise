package com.ruoyi.aws.service;

import com.ruoyi.aws.domain.FileFolder;
import com.ruoyi.aws.domain.StorageProject;
import com.ruoyi.aws.mapper.FileFolderMapper;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.HashSet;
import org.springframework.stereotype.Component;

import static com.ruoyi.aws.domain.AwsValues.FolderStatus.ACTIVE;

@Component
class FolderStoragePaths {
    private final FileFolderMapper folders;

    FolderStoragePaths(FileFolderMapper folders) {
        this.folders = folders;
    }

    String prefix(long project, FileFolder folder) {
        return prefix(project,folder,true);
    }

    String retainedPrefix(long project,FileFolder folder) {
        return prefix(project,folder,false);
    }

    private String prefix(long project,FileFolder folder,boolean activeOnly) {
        var segments = new ArrayDeque<String>();
        var visited = new HashSet<Long>();
        while (true) {
            if (folder==null || folder.getProjectId()!=project || (activeOnly && folder.getStatus()!=ACTIVE))
                throw StorageFailure.metadataMissing();
            if (!visited.add(folder.getId())) throw StorageFailure.metadataConflict();
            if (folder.getParentId()==null) return String.join("",segments);
            segments.push(segment(folder.getFolderName()));
            folder = folders.selectById(folder.getParentId());
        }
    }

    static String markerDisplayPath(String root,String marker) {
        String prefix=root+"/objects/by-folder/";
        if (!marker.startsWith(prefix) || !marker.endsWith("/") || marker.length()==prefix.length())
            throw StorageFailure.metadataConflict();
        return "/"+java.util.Arrays.stream(marker.substring(prefix.length(),marker.length()-1).split("/"))
                .map(segment->switch (segment) {
                    case "%6Fbjects" -> "objects";
                    case "%2Efile-center" -> ".file-center";
                    case "%2Efile-center-versions" -> ".file-center-versions";
                    default -> segment.replace("%25","%");
                }).collect(java.util.stream.Collectors.joining("/"));
    }

    static String segment(String name) {
        // Protect reserved object namespaces while keeping ordinary folder names readable.
        String segment = switch (name) {
            case "objects" -> "%6Fbjects";
            case ".file-center" -> "%2Efile-center";
            case ".file-center-versions" -> "%2Efile-center-versions";
            default -> name.replace("%","%25");
        };
        return segment + "/";
    }

    static String fullKey(StorageProject project, String tail) {
        String key = project.getRootPrefix() + "/objects/by-folder/" + tail;
        if (key.codePointCount(0,key.length()) > 512 || key.getBytes(StandardCharsets.UTF_8).length > 1024)
            throw StorageFailure.storagePathTooLong();
        return key;
    }
}
