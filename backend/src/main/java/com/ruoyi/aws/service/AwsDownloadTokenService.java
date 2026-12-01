package com.ruoyi.aws.service;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.*;
import java.util.*;

@Service
public class AwsDownloadTokenService {
    public record DownloadGrant(UUID jti,long fileId,Long releaseId,long projectId,Instant issuedAt,Instant expiresAt) {}
    private static final int SIGNATURE_BYTES=32;
    private static final int CLAIM_BYTES=1+7*Long.BYTES;
    private static final int TOKEN_BYTES=CLAIM_BYTES+SIGNATURE_BYTES;
    private static final Duration MAX_TTL=Duration.ofMinutes(10);
    private static final Duration LINK_TTL=Duration.ofMinutes(5);
    private static final Base64.Encoder URL=Base64.getUrlEncoder().withoutPadding();
    private final DownloadAccess access;
    private final List<byte[]> keys;
    private final Clock clock;

    @Autowired
    AwsDownloadTokenService(DownloadAccess access,@Value("${aws.download.signing-keys:}") String ring,
                            @Value("${app.auth.jwt-secret}") String authSecret) {
        this(access,ring,authSecret,Clock.systemUTC());
    }

    AwsDownloadTokenService(DownloadAccess access,String ring,String authSecret,Clock clock) {
        this.access=access;
        this.clock=clock;
        var material=new ArrayList<byte[]>();
        if (ring.isEmpty()) {
            var root=authSecret.getBytes(StandardCharsets.UTF_8);
            if (root.length<32) throw new IllegalStateException("Download signing key is unavailable");
            material.add(mac(root,"ruoyi/aws/download/v1".getBytes(StandardCharsets.US_ASCII)));
        } else {
            try {
                for (String text:ring.split(",",-1)) {
                    byte[] bytes=Base64.getDecoder().decode(text);
                    if (bytes.length!=32 || !Base64.getEncoder().encodeToString(bytes).equals(text) || material.size()>=4)
                        throw new IllegalArgumentException();
                    material.add(bytes);
                }
            } catch (IllegalArgumentException ex) {
                throw new IllegalStateException("Configure one to four base64-encoded 32-byte download keys");
            }
        }
        keys=List.copyOf(material);
    }

    public String issue(long fileId,Long releaseId,Duration ttl) {
        var scope=access.scope(fileId,releaseId,false);
        if (scope==null) throw StorageFailure.downloadForbidden();
        return sign(fileId,releaseId,scope.projectId(),ttl);
    }

    /** An unavailable or no-longer-bound file has no client link. */
    String link(long project,long file,Long release) {
        var scope=access.scope(file,release,false);
        if (scope==null || scope.projectId()!=project) return null;
        return "/api/aws/files/"+file+"/download?token="+sign(file,release,project,LINK_TTL);
    }

    private String sign(long file,Long release,long project,Duration ttl) {
        if (ttl==null || ttl.getSeconds()<1 || ttl.getNano()!=0 || ttl.compareTo(MAX_TTL)>0)
            throw new IllegalArgumentException("Invalid download lifetime");
        var jti=UUID.randomUUID();
        long now=clock.instant().getEpochSecond();
        var bytes=ByteBuffer.allocate(TOKEN_BYTES);
        bytes.put((byte)1).putLong(jti.getMostSignificantBits()).putLong(jti.getLeastSignificantBits())
                .putLong(file).putLong(release==null?0:release).putLong(project).putLong(now).putLong(now+ttl.getSeconds());
        bytes.put(mac(keys.getFirst(),Arrays.copyOf(bytes.array(),CLAIM_BYTES)));
        return URL.encodeToString(bytes.array());
    }

    public DownloadGrant verify(String token,long requestedFileId) {
        if (token==null || token.length()!=(TOKEN_BYTES*8+5)/6) throw StorageFailure.invalidGrant();
        byte[] decoded;
        try { decoded=Base64.getUrlDecoder().decode(token); }
        catch (IllegalArgumentException ex) { throw StorageFailure.invalidGrant(); }
        if (decoded.length!=TOKEN_BYTES || !URL.encodeToString(decoded).equals(token)) throw StorageFailure.invalidGrant();
        var claims=Arrays.copyOf(decoded,CLAIM_BYTES);
        var signature=Arrays.copyOfRange(decoded,CLAIM_BYTES,TOKEN_BYTES);
        boolean valid=false;
        for (var key:keys) valid|=MessageDigest.isEqual(mac(key,claims),signature);
        if (!valid) throw StorageFailure.invalidGrant();
        var data=ByteBuffer.wrap(claims);
        if (data.get()!=1) throw StorageFailure.invalidGrant();
        var id=new UUID(data.getLong(),data.getLong());
        long file=data.getLong(),release=data.getLong(),project=data.getLong(),issued=data.getLong(),expires=data.getLong();
        long now=clock.instant().getEpochSecond();
        if (file<1 || release<0 || project<1 || issued<0 || issued>now || expires<=now || expires-issued>MAX_TTL.toSeconds())
            throw StorageFailure.invalidGrant();
        if (file!=requestedFileId) throw StorageFailure.downloadForbidden();
        return new DownloadGrant(id,file,release==0?null:release,project,Instant.ofEpochSecond(issued),Instant.ofEpochSecond(expires));
    }

    private static byte[] mac(byte[] key,byte[] input) {
        try {
            var mac=Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key,"HmacSHA256"));
            return mac.doFinal(input);
        } catch (GeneralSecurityException impossible) { throw new IllegalStateException(impossible); }
    }
}
