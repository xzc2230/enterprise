package com.ruoyi.aws.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.awscore.exception.AwsErrorDetails;
import software.amazon.awssdk.services.sts.model.StsException;
import java.io.UncheckedIOException;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;

import static org.assertj.core.api.Assertions.*;

class StorageDependencyErrorsTest {
    @Test
    void classifiesConnectFailureAndDnsTimeoutAcrossTransportWrappers() {
        assertThat(StorageDependencyErrors.classify(new UncheckedIOException(new ConnectException())))
                .isEqualTo("NETWORK_ERROR");
        var unresolved = new UnknownHostException();
        unresolved.initCause(new SocketTimeoutException());
        assertThat(StorageDependencyErrors.classify(SdkClientException.create("unavailable", unresolved)))
                .isEqualTo("TIMEOUT");
    }

    @ParameterizedTest
    @ValueSource(strings = {"NETWORK_ERROR", "DNS_ERROR", "TIMEOUT", "CLEANUP_NETWORK_ERROR",
            "CLEANUP_DNS_ERROR", "CLEANUP_TIMEOUT"})
    void mapsDependencyAndCleanupOutagesToUnavailable(String outcome) {
        assertThatThrownBy(() -> StorageDependencyErrors.throwIfUnavailable(outcome))
                .isInstanceOfSatisfying(StorageFailure.class, failure -> {
                    assertThat(failure.status().value()).isEqualTo(503);
                    assertThat(failure.code()).isEqualTo("DEPENDENCY_UNAVAILABLE");
                });
    }

    @Test
    void retainsAuthorizationAndLeaseConflicts() {
        var conflict = StorageFailure.conflict();
        assertThatThrownBy(() -> StorageDependencyErrors.classify(new IllegalStateException(conflict))).isSameAs(conflict);
        StorageDependencyErrors.throwIfUnavailable("CLEANUP_PENDING");
        StorageDependencyErrors.throwIfUnavailable("FORBIDDEN");
    }

    @Test
    void recognizesAwsThrottlingAndRequestTimeoutEvenWithHttp400() {
        for (String code : java.util.List.of("ThrottlingException", "RequestTimeout")) {
            var failure = StsException.builder().statusCode(400)
                    .awsErrorDetails(AwsErrorDetails.builder().errorCode(code).build()).build();
            assertThatThrownBy(() -> StorageDependencyErrors.throwIfUnavailable(StorageDependencyErrors.classify(failure)))
                    .isInstanceOfSatisfying(StorageFailure.class, error -> assertThat(error.status().value()).isEqualTo(503));
        }
    }
}
