package com.ruoyi.aws.service;

import com.ruoyi.aws.mapper.AwsStorageConfigMapper;
import com.ruoyi.aws.storage.S3ClientFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import software.amazon.awssdk.awscore.exception.AwsServiceException;
import software.amazon.awssdk.services.s3.model.ListObjectVersionsRequest;

import static org.junit.jupiter.api.Assertions.assertNotNull;

@EnabledIfEnvironmentVariable(named = "AWS_OWNER_DIAGNOSTIC_CONFIG_ID", matches = "[1-9][0-9]*")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class LocalStorageOwnerDiagnosticTest {
    @Autowired AwsStorageConfigMapper configs;
    @Autowired S3ClientFactory clients;

    @Test
    void compareOwnerConstraintReadOnly() {
        long configId = Long.parseLong(System.getenv("AWS_OWNER_DIAGNOSTIC_CONFIG_ID"));
        var row = configs.selectById(configId);
        assertNotNull(row, "The diagnostic storage configuration does not exist");
        var account = clients.accountId(row, null);
        try (var s3 = clients.create(row)) {
            var request = ListObjectVersionsRequest.builder().bucket(row.getBucket())
                    .prefix(".file-center/credential-check/diagnostic").maxKeys(1);
            try {
                s3.listObjectVersions(request.build());
                System.out.println("LIST_WITHOUT_OWNER=OK");
            } catch (AwsServiceException e) {
                System.out.println("LIST_WITHOUT_OWNER=" + e.statusCode() + ":" + e.awsErrorDetails().errorCode());
                System.out.println("LIST_WITHOUT_OWNER_MESSAGE=" + e.awsErrorDetails().errorMessage());
            }
            try {
                s3.listObjectVersions(request.expectedBucketOwner(account).build());
                System.out.println("LIST_WITH_OWNER=OK");
            } catch (AwsServiceException e) {
                System.out.println("LIST_WITH_OWNER=" + e.statusCode() + ":" + e.awsErrorDetails().errorCode());
                System.out.println("LIST_WITH_OWNER_MESSAGE=" + e.awsErrorDetails().errorMessage());
            }
        }
    }
}
