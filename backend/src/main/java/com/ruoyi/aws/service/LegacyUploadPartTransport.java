package com.ruoyi.aws.service;

import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import org.springframework.stereotype.Component;

/** Receives only URLs returned by the current gateway's destination-validated signer. */
@Component
class LegacyUploadPartTransport {
    String put(String signedUrl,byte[] part) {
        URI uri;
        try { uri=URI.create(signedUrl); } catch(IllegalArgumentException e) { throw StorageFailure.unavailable(); }
        if(!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost()==null || uri.getUserInfo()!=null || uri.getFragment()!=null)
            throw StorageFailure.unavailable();
        try(var client=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(30)).followRedirects(HttpClient.Redirect.NEVER).build()) {
            var request=HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(90)).PUT(HttpRequest.BodyPublishers.ofByteArray(part)).build();
            var response=client.send(request,HttpResponse.BodyHandlers.discarding());
            String tag=response.headers().firstValue("ETag").orElse(null);
            if(response.statusCode()<200 || response.statusCode()>=300 || tag==null || tag.isBlank()) throw StorageFailure.unavailable();
            return tag;
        }catch(InterruptedException e) {
            Thread.currentThread().interrupt();throw StorageFailure.unavailable();
        }catch(java.io.IOException e) {throw StorageFailure.unavailable();}
    }
}
