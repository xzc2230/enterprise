package com.ruoyi.aws.service;

import com.ruoyi.aws.storage.EndpointPolicy;
import software.amazon.awssdk.awscore.exception.AwsServiceException;
import software.amazon.awssdk.core.exception.ApiCallAttemptTimeoutException;
import software.amazon.awssdk.core.exception.ApiCallTimeoutException;
import software.amazon.awssdk.core.exception.SdkClientException;

import java.io.InterruptedIOException;
import java.net.SocketException;
import java.net.UnknownHostException;
import java.util.Set;

final class StorageDependencyErrors {
    private static final Set<String> INVALID_CREDENTIALS = Set.of("InvalidAccessKeyId", "InvalidClientTokenId",
            "SignatureDoesNotMatch", "ExpiredToken", "InvalidToken", "UnrecognizedClientException");
    private static final Set<String> RETRYABLE = Set.of("TIMEOUT", "NETWORK_ERROR", "DNS_ERROR");

    private StorageDependencyErrors() {}

    static void throwIfUnavailable(String outcome) {
        String code = outcome.startsWith("CLEANUP_") ? outcome.substring("CLEANUP_".length()) : outcome;
        if (RETRYABLE.contains(code)) throw StorageFailure.unavailable();
    }

    static String classify(RuntimeException failure) {
        if (failure instanceof AwsServiceException aws) {
            String code = aws.awsErrorDetails() == null ? null : aws.awsErrorDetails().errorCode();
            if (code != null && INVALID_CREDENTIALS.contains(code)) return "INVALID_CREDENTIALS";
            if ("RequestTimeout".equals(code) || "RequestTimeoutException".equals(code)) return "TIMEOUT";
            if (aws.statusCode() == 401 || aws.statusCode() == 403) return "FORBIDDEN";
            if (aws.statusCode() == 404) return "NOT_FOUND";
            if (aws.statusCode() == 408 || aws.statusCode() == 504) return "TIMEOUT";
            if (aws.isThrottlingException() || aws.statusCode() >= 500) return "NETWORK_ERROR";
        }
        boolean dns = false;
        boolean timeout = false;
        boolean network = false;
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof StorageFailure typed) throw typed;
            if (EndpointPolicy.isDeniedAddress(cause) || cause instanceof javax.net.ssl.SSLPeerUnverifiedException
                    || cause instanceof java.security.cert.CertificateException) throw StorageFailure.invalid();
            if (cause instanceof UnknownHostException) dns = true;
            if (cause instanceof SocketException) network = true;
            if (cause instanceof InterruptedIOException || cause instanceof ApiCallTimeoutException
                    || cause instanceof ApiCallAttemptTimeoutException) timeout = true;
        }
        if (timeout) return "TIMEOUT";
        if (dns) return "DNS_ERROR";
        return network || failure instanceof SdkClientException ? "NETWORK_ERROR" : "CONFIGURATION_ERROR";
    }
}
