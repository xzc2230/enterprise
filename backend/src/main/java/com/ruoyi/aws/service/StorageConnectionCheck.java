package com.ruoyi.aws.service;

import com.ruoyi.aws.domain.AwsStorageConfig;
import com.ruoyi.aws.storage.S3ClientFactory;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.awscore.exception.AwsServiceException;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.core.exception.ApiCallTimeoutException;
import software.amazon.awssdk.core.exception.ApiCallAttemptTimeoutException;
import software.amazon.awssdk.services.s3.model.HeadBucketRequest;
import java.util.Set;
import java.util.concurrent.Semaphore;

@Component
class StorageConnectionCheck {
    record Outcome(String message, String accountId) {
        boolean success() { return message.equals("OK"); }
    }
    private final S3ClientFactory clients;
    private final Semaphore slots = new Semaphore(16);
    private static final Set<String> INVALID_CREDENTIALS = Set.of("InvalidAccessKeyId","InvalidClientTokenId",
            "SignatureDoesNotMatch","ExpiredToken","InvalidToken","UnrecognizedClientException");

    StorageConnectionCheck(S3ClientFactory clients) { this.clients = clients; }

    Outcome test(AwsStorageConfig row) {
        if (!slots.tryAcquire()) throw StorageFailure.unavailable();
        try (var s3 = clients.create(row)) {
            s3.headBucket(HeadBucketRequest.builder().bucket(row.getBucket()).build());
            String account = clients.accountId(row);
            if (row.getVerifiedAccountId() != null && !row.getVerifiedAccountId().equals(account))
                return new Outcome("CONFIGURATION_ERROR", null);
            return new Outcome("OK", account);
        } catch (RuntimeException failure) {
            return new Outcome(classify(failure), null);
        } finally {
            slots.release();
        }
    }

    Outcome rotate(AwsStorageConfig previous, AwsStorageConfig candidate) {
        if (!slots.tryAcquire()) throw StorageFailure.unavailable();
        try {
            String original = previous.getVerifiedAccountId();
            if (original == null) original = clients.accountId(previous);
            String account = clients.accountId(candidate);
            if (!account.equals(original)) return new Outcome("ACCOUNT_MISMATCH", null);
            clients.verifyReadWrite(candidate);
            return new Outcome("OK", account);
        } catch (RuntimeException failure) {
            return new Outcome(classify(failure), null);
        } finally {
            slots.release();
        }
    }

    private static String classify(RuntimeException failure) {
        if (failure instanceof AwsServiceException aws) {
            String code = aws.awsErrorDetails() == null ? "" : aws.awsErrorDetails().errorCode();
            if (code != null && INVALID_CREDENTIALS.contains(code)) return "INVALID_CREDENTIALS";
            if (aws.statusCode() == 403 || aws.statusCode() == 401) return "FORBIDDEN";
            if (aws.statusCode() == 404) return "NOT_FOUND";
            if (aws.statusCode() == 408 || aws.statusCode() == 504) return "TIMEOUT";
            if (aws.statusCode() == 429 || aws.statusCode() >= 500) return "NETWORK_ERROR";
        }
        if (failure instanceof SdkClientException) {
            for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
                if (cause instanceof java.net.UnknownHostException) return "DNS_ERROR";
                if (cause instanceof java.net.SocketTimeoutException || cause instanceof ApiCallTimeoutException
                        || cause instanceof ApiCallAttemptTimeoutException) return "TIMEOUT";
            }
            return "NETWORK_ERROR";
        }
        return "CONFIGURATION_ERROR";
    }
}
