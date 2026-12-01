package com.ruoyi.aws.service;

import com.ruoyi.auth.security.LoginUser;
import com.ruoyi.aws.mapper.AwsStorageConfigMapper;
import java.util.HashSet;
import java.util.List;

final class CleanupProbeScope {
    static final String OPERATION="ROTATE_CLEANUP_V3";

    private static final com.fasterxml.jackson.databind.ObjectMapper JSON=new com.fasterxml.jackson.databind.ObjectMapper();

    static String serialize(List<AwsStorageConfigMapper.ProbePrefix> directories) {
        return JSON.valueToTree(directories).toString();
    }

    private CleanupProbeScope() {}

    static boolean historical(String operation) {
        return OPERATION.equals(operation) || "ROTATE_CLEANUP_V2".equals(operation) || "ROTATE_CLEANUP".equals(operation);
    }

    // The caller holds the configuration lock. Keep every authorizing scope row locked until commit.
    static void requireAuthority(AwsStorageConfigMapper configs,long id,List<Long> retained,boolean includeCleaned) {
        var projects=configs.lockCleanupProjects(id,LoginUser.required().userId(),retained,includeCleaned);
        var allowed=new HashSet<Long>();
        for (var project:projects) {
            if (!project.authorized()) throw StorageFailure.missing();
            allowed.add(project.id());
        }
        if (!allowed.containsAll(retained)) throw StorageFailure.missing();
    }

    static List<AwsStorageConfigMapper.ProbePrefix> read(AwsStorageConfigMapper configs,long id) {
        requireAuthority(configs,id,List.of(),false);
        if (configs.hasMisplacedCleanupKey(id)) throw StorageFailure.missing();
        return configs.cleanupProbePrefixes(id,LoginUser.required().userId());
    }
}
