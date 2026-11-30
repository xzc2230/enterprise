package com.ruoyi.auth.security;

import com.nimbusds.jose.jwk.source.ImmutableSecret;
import com.ruoyi.auth.service.AuthService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.stereotype.Service;

import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;

@Service
public class JwtService {
    public static final Duration LIFETIME = Duration.ofMinutes(30);
    private static final String ISSUER = "ruoyi-aws-file-center";
    private final JwtEncoder encoder;
    private final NimbusJwtDecoder decoder;
    private final AuthService users;

    public JwtService(@Value("${app.auth.jwt-secret}") String secret, AuthService users) {
        byte[] bytes = secret.getBytes(StandardCharsets.UTF_8);
        if (secret.isBlank() || bytes.length < 32) {
            throw new IllegalStateException("Configure a JWT signing secret of at least 32 bytes");
        }
        var key = new SecretKeySpec(bytes, "HmacSHA256");
        encoder = new NimbusJwtEncoder(new ImmutableSecret<>(key));
        decoder = NimbusJwtDecoder.withSecretKey(key).macAlgorithm(MacAlgorithm.HS256).build();
        decoder.setJwtValidator(new JwtTimestampValidator(Duration.ZERO));
        this.users = users;
    }

    public String issue(LoginUser user) {
        Instant now = Instant.now();
        var claims = JwtClaimsSet.builder().issuer(ISSUER).subject("user:" + user.userId())
                .issuedAt(now).expiresAt(now.plus(LIFETIME)).build();
        var header = JwsHeader.with(MacAlgorithm.HS256).build();
        return encoder.encode(JwtEncoderParameters.from(header, claims)).getTokenValue();
    }

    public LoginUser parse(String token) {
        try {
            Jwt jwt = decoder.decode(token);
            String subject = jwt.getSubject();
            if (jwt.getExpiresAt() == null || !ISSUER.equals(jwt.getClaimAsString("iss"))
                    || subject == null || !subject.startsWith("user:")) {
                throw new BadCredentialsException("Invalid bearer token");
            }
            return users.loadActiveUser(Long.parseLong(subject.substring("user:".length())));
        } catch (JwtException | NumberFormatException ex) {
            throw new BadCredentialsException("Invalid bearer token");
        }
    }
}
