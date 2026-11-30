package com.ruoyi.aws.service;

import com.ruoyi.aws.domain.AwsStorageConfig;
import com.ruoyi.aws.mapper.StorageProbeMapper.Root;
import com.ruoyi.aws.storage.S3ClientFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionException;
import software.amazon.awssdk.awscore.exception.AwsServiceException;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.core.exception.ApiCallTimeoutException;
import software.amazon.awssdk.core.exception.ApiCallAttemptTimeoutException;
import software.amazon.awssdk.services.s3.model.HeadBucketRequest;
import java.util.Set;
import java.util.List;
import java.util.concurrent.Semaphore;

@Component
class StorageConnectionCheck {
    record Outcome(String message, String accountId) {
        boolean success() { return message.equals("REACHABLE_READ_ONLY") || message.equals("CAPABILITY_VERIFIED") || message.equals("CLEANUP_SUCCEEDED"); }
    }
    private final S3ClientFactory clients;
    private final StorageProbeVerifier probes;
    private final Semaphore slots = new Semaphore(16);
    private static final Set<String> INVALID_CREDENTIALS = Set.of("InvalidAccessKeyId","InvalidClientTokenId",
            "SignatureDoesNotMatch","ExpiredToken","InvalidToken","UnrecognizedClientException");

    StorageConnectionCheck(S3ClientFactory clients, StorageProbeVerifier probes) {
        this.clients = clients;
        this.probes = probes;
    }

    List<Root> roots(long id) { return probes.roots(id); }

    Outcome test(AwsStorageConfig row, StorageProbeVerifier.Deadline deadline) {
        if (!slots.tryAcquire()) throw StorageFailure.unavailable();
        try (var s3 = clients.create(row)) {
            s3.headBucket(HeadBucketRequest.builder().bucket(row.getBucket()).overrideConfiguration(deadline.call()).build());
            probes.preflight(s3, row, roots(row.getId()), deadline);
            String account = clients.accountId(row, deadline.call());
            if (row.getVerifiedAccountId() != null && !row.getVerifiedAccountId().equals(account))
                return new Outcome("CONFIGURATION_ERROR", null);
            return new Outcome("REACHABLE_READ_ONLY", account);
        } catch (StorageFailure failure) {
            if (failure.code().equals("INVALID_ARGUMENT")) return new Outcome("CONFIGURATION_ERROR", null);
            throw failure;
        } catch (DataAccessException | TransactionException outage) {
            throw outage;
        } catch (RuntimeException failure) {
            return new Outcome(classify(failure), null);
        } finally {
            slots.release();
        }
    }

    Outcome verify(AwsStorageConfig previous, AwsStorageConfig candidate, List<Root> bindings, List<Root> targets,
                   StorageProbeVerifier.Deadline deadline) {
        if (!slots.tryAcquire()) throw StorageFailure.unavailable();
        try {
            String original = previous.getVerifiedAccountId();
            if (original == null) original = clients.accountId(previous, deadline.call());
            String account = clients.accountId(candidate, deadline.call());
            if (!account.equals(original)) return new Outcome("ACCOUNT_MISMATCH", null);
            try (var s3 = clients.create(candidate)) {
                probes.verify(s3, candidate, account, bindings, targets, deadline);
            }
            return new Outcome("CAPABILITY_VERIFIED", account);
        } catch (StorageFailure failure) {
            if (failure.code().equals("INVALID_ARGUMENT")) return new Outcome("CONFIGURATION_ERROR", null);
            throw failure;
        } catch (DataAccessException | TransactionException outage) {
            throw outage;
        } catch (RuntimeException failure) {
            return new Outcome(classify(failure), null);
        } finally {
            slots.release();
        }
    }

    Outcome recover(AwsStorageConfig row, boolean replacement, StorageProbeVerifier.Deadline deadline) {
        if (!slots.tryAcquire()) throw StorageFailure.unavailable();
        try (var s3 = clients.create(row)) {
            String account = replacement ? clients.accountId(row, deadline.call()) : null;
            probes.recover(s3, row, account, deadline);
            return new Outcome("CLEANUP_SUCCEEDED", account);
        } catch (StorageFailure failure) {
            if (failure.code().equals("CONFLICT")) return new Outcome("CLEANUP_PENDING", null);
            throw failure;
        } catch (DataAccessException | TransactionException outage) {
            throw outage;
        } catch (RuntimeException failure) {
            return new Outcome("CLEANUP_" + classify(failure), null);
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
            boolean dns = false;
            for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
                if (cause instanceof java.net.UnknownHostException) dns = true;
                if (cause instanceof java.io.InterruptedIOException || cause instanceof ApiCallTimeoutException
                        || cause instanceof ApiCallAttemptTimeoutException) return "TIMEOUT";
            }
            return dns ? "DNS_ERROR" : "NETWORK_ERROR";
        }
        return "CONFIGURATION_ERROR";
    }
}
