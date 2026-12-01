package com.ruoyi.aws.service;

import java.time.*;
import java.util.Base64;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class AwsDownloadTokenServiceTest {
    final Instant time=Instant.parse("2026-01-12T00:00:00Z");
    final DownloadAccess access=mock(DownloadAccess.class);
    final String first=key(), second=key();

    static String key() {
        return Base64.getEncoder().encodeToString(new java.security.SecureRandom().generateSeed(32));
    }

    AwsDownloadTokenService signer(String ring,Instant now) {
        return new AwsDownloadTokenService(access,ring,"",Clock.fixed(now,ZoneOffset.UTC));
    }

    @Test void signedFileReleaseAndProjectSurviveRotationUntilExclusiveExpiry() {
        when(access.scope(7L,2L,false)).thenReturn(new DownloadAccess.Scope(11,"owner"));
        var service=signer(first,time);
        var token=service.issue(7,2L,Duration.ofSeconds(10));
        var grant=signer(second+","+first,time.plusSeconds(9)).verify(token,7);
        assertThat(grant.projectId()).isEqualTo(11);
        assertThat(grant.releaseId()).isEqualTo(2);
        assertThat(grant.fileId()).isEqualTo(7);
        assertThat(grant.jti()).isInstanceOf(UUID.class);
        assertThat(grant.issuedAt()).isEqualTo(time);
        assertThat(grant.expiresAt()).isEqualTo(time.plusSeconds(10));
        assertThat(service.issue(7,2L,Duration.ofSeconds(10))).isNotEqualTo(token);
        assertThatThrownBy(()->signer(first,time.plusSeconds(10)).verify(token,7)).isInstanceOf(StorageFailure.class);
        assertThatThrownBy(()->signer(first,time.minusSeconds(1)).verify(token,7)).isInstanceOf(StorageFailure.class);
        assertThatThrownBy(()->signer(second,time).verify(token,7)).isInstanceOf(StorageFailure.class);
        assertThatThrownBy(()->service.verify(token,8)).isInstanceOfSatisfying(StorageFailure.class,
                ex->assertThat(ex.status().value()).isEqualTo(403));
    }

    @Test void tokenEncodingIsCanonicalAndBounded() {
        when(access.scope(7L,null,false)).thenReturn(new DownloadAccess.Scope(11,"owner"));
        var service=signer(first,time);
        var token=service.issue(7,null,Duration.ofMinutes(1));
        assertThat(service.verify(token,7).releaseId()).isNull();
        for(String bad:new String[]{null,"",token+"="," "+token,token+".",token.substring(1),"x".repeat(2048),
                (token.startsWith("A")?"B":"A")+token.substring(1)}) {
            assertThatThrownBy(()->service.verify(bad,7)).isInstanceOfSatisfying(StorageFailure.class,
                    ex->assertThat(ex.status().value()).isEqualTo(401));
        }
        assertThatThrownBy(()->service.issue(7,null,Duration.ZERO)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->service.issue(7,null,Duration.ofDays(1))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->signer("weak",time)).isInstanceOf(IllegalStateException.class);
    }
}
