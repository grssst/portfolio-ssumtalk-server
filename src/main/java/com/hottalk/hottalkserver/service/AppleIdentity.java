package com.hottalk.hottalkserver.service;

import com.auth0.jwt.JWT;
import com.auth0.jwt.algorithms.Algorithm;
import com.auth0.jwt.interfaces.DecodedJWT;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigInteger;
import java.net.URI;
import java.net.http.*;
import java.security.KeyFactory;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.RSAPublicKeySpec;
import java.time.*;
import java.util.*;

@org.springframework.stereotype.Service
public class AppleIdentity {
    private static final String ISSUER = "https://appleid.apple.com";
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    private final Map<String, RSAPublicKey> keys = new HashMap<>();
    private Instant refresh = Instant.EPOCH;

    public DecodedJWT verify(String token, String audience) throws Exception {
        return verify(token, audience, key(JWT.decode(token).getKeyId()));
    }

    DecodedJWT verify(String token, String audience, RSAPublicKey key) {
        var jwt = JWT.require(Algorithm.RSA256(key, null)).withIssuer(ISSUER)
                .withAudience(audience).build().verify(token);
        if (jwt.getExpiresAt() == null || jwt.getSubject() == null || jwt.getSubject().isBlank())
            throw new IllegalArgumentException();
        return jwt;
    }

    // 토큰에 담긴 주소는 사용하지 않고 애플의 공개 키만 가져온다.
    private synchronized RSAPublicKey key(String kid) throws Exception {
        if (Instant.now().isAfter(refresh)) {
            var request = HttpRequest.newBuilder(URI.create(ISSUER + "/auth/keys"))
                    .timeout(Duration.ofSeconds(5)).build();
            var response = client.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) throw new IllegalStateException();
            keys.clear();
            for (var k : new ObjectMapper().readTree(response.body()).path("keys")) {
                if (!"RSA".equals(k.path("kty").asText()) || !"RS256".equals(k.path("alg").asText())) continue;
                var spec = new RSAPublicKeySpec(number(k.path("n").asText()), number(k.path("e").asText()));
                keys.put(k.path("kid").asText(), (RSAPublicKey) KeyFactory.getInstance("RSA").generatePublic(spec));
            }
            refresh = Instant.now().plusSeconds(300);
        }
        return Objects.requireNonNull(keys.get(kid));
    }

    private BigInteger number(String value) {
        return new BigInteger(1, Base64.getUrlDecoder().decode(value));
    }
}
