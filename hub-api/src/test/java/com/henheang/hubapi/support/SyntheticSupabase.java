package com.henheang.hubapi.support;

import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.ECDSASigner;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.gen.ECKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Date;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * A synthetic Supabase on loopback for Auth V2 tests - never a real project, never real users:
 *
 * <ul>
 *   <li>{@code GET /auth/v1/.well-known/jwks.json}: one ES256 public key; tokens are minted here;
 *   <li>{@code GET /rest/v1/kori_app_access}: the caller's admission row from {@link #admission};
 *   <li>{@code POST /rest/v1/rpc/kori_mfa_requirement_met}: the bare JSON boolean PostgREST returns
 *       for a scalar function, per the {@code sub} of the bearer token, from {@link #mfa} (no entry
 *       = {@code true}: no verified authenticator). Without a bearer token it answers 401, as the
 *       function isn't granted to {@code anon}.
 * </ul>
 *
 * Failure modes, as a map value: {@code ERROR} (500), {@code MALFORMED}, {@code SLOW} (past any
 * test deadline), {@code NOT_FOUND} (404, e.g. the function not applied).
 */
public final class SyntheticSupabase implements AutoCloseable {

    public static final String PUBLISHABLE_KEY = "sb_publishable_synthetic_test_only";

    private final ECKey signingKey = newKey("synthetic-key");
    private final ECKey unpublishedKey = newKey("synthetic-key");

    /** user id -> admission status ({@code approved}, {@code suspended}, ...) or a failure mode. */
    public final Map<String, String> admission = new ConcurrentHashMap<>();

    /** user id -> {@code true} / {@code false} (the function's answer) or a failure mode. */
    public final Map<String, String> mfa = new ConcurrentHashMap<>();

    public final AtomicInteger admissionCalls = new AtomicInteger();
    public final AtomicInteger mfaCalls = new AtomicInteger();
    public final AtomicReference<String> lastMfaMethod = new AtomicReference<>();
    public final AtomicReference<String> lastMfaApikey = new AtomicReference<>();
    public final AtomicReference<String> lastMfaAuthorization = new AtomicReference<>();
    public final AtomicReference<String> lastMfaBody = new AtomicReference<>();

    private final HttpServer server;

    public SyntheticSupabase() {
        try {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        server.createContext(
                "/auth/v1/.well-known/jwks.json",
                ex -> reply(ex, 200, new JWKSet(signingKey.toPublicJWK()).toString()));
        server.createContext("/rest/v1/kori_app_access", this::admissionRead);
        server.createContext("/rest/v1/rpc/kori_mfa_requirement_met", this::mfaRead);
        server.setExecutor(Executors.newCachedThreadPool());
        server.start();
    }

    public String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    public String issuer() {
        return url() + "/auth/v1";
    }

    @Override
    public void close() {
        server.stop(0);
    }

    // ---- tokens -------------------------------------------------------------------------

    public String token(UUID user, String aal) {
        return token(user, aal, c -> {});
    }

    public String token(UUID user, String aal, Consumer<JWTClaimsSet.Builder> customize) {
        JWTClaimsSet.Builder claims = claims(user, aal);
        customize.accept(claims);
        return signed(signingKey, claims.build());
    }

    /** Valid claims, signed by a key with the published kid that isn't the published key. */
    public String tokenFromUnpublishedKey(UUID user, String aal) {
        return signed(unpublishedKey, claims(user, aal).build());
    }

    /** Valid claims, HS256 with a made-up secret (the legacy shape the pilot refuses). */
    public String hs256Token(UUID user, String aal) {
        try {
            SignedJWT jwt =
                    new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), claims(user, aal).build());
            jwt.sign(new MACSigner("synthetic-legacy-style-secret-0123456789-abcdef"));
            return jwt.serialize();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public JWTClaimsSet.Builder claims(UUID user, String aal) {
        Instant now = Instant.now();
        return new JWTClaimsSet.Builder()
                .issuer(issuer())
                .audience("authenticated")
                .subject(user.toString())
                .claim("role", "authenticated")
                .claim("aal", aal)
                .issueTime(Date.from(now))
                .expirationTime(Date.from(now.plus(10, ChronoUnit.MINUTES)));
    }

    private static String signed(ECKey key, JWTClaimsSet claims) {
        try {
            SignedJWT jwt =
                    new SignedJWT(
                            new JWSHeader.Builder(JWSAlgorithm.ES256)
                                    .keyID(key.getKeyID())
                                    .type(JOSEObjectType.JWT)
                                    .build(),
                            claims);
            jwt.sign(new ECDSASigner(key));
            return jwt.serialize();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static ECKey newKey(String kid) {
        try {
            return new ECKeyGenerator(Curve.P_256).keyID(kid).generate();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    // ---- Data API -------------------------------------------------------------------------

    private void admissionRead(HttpExchange exchange) throws IOException {
        admissionCalls.incrementAndGet();
        String query = exchange.getRequestURI().getQuery();
        String userId = query.replaceAll(".*user_id=eq\\.([0-9a-f-]{36}).*", "$1");
        String mode = admission.get(userId);
        if (mode == null) {
            reply(exchange, 200, "[]");
            return;
        }
        if (!failure(exchange, mode)) {
            reply(exchange, 200, "[{\"status\":\"" + mode + "\"}]");
        }
    }

    private void mfaRead(HttpExchange exchange) throws IOException {
        mfaCalls.incrementAndGet();
        lastMfaMethod.set(exchange.getRequestMethod());
        lastMfaApikey.set(exchange.getRequestHeaders().getFirst("apikey"));
        String authorization = exchange.getRequestHeaders().getFirst("Authorization");
        lastMfaAuthorization.set(authorization);
        lastMfaBody.set(
                new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
        if (authorization == null || !authorization.startsWith("Bearer ")) {
            reply(exchange, 401, "{\"message\":\"permission denied\"}");
            return;
        }
        String subject;
        try {
            subject = SignedJWT.parse(authorization.substring(7)).getJWTClaimsSet().getSubject();
        } catch (Exception e) {
            reply(exchange, 401, "{\"message\":\"invalid token\"}");
            return;
        }
        String mode = mfa.getOrDefault(subject, "true");
        if (!failure(exchange, mode)) {
            reply(exchange, 200, mode);
        }
    }

    /** Answers a failure mode and returns true, or returns false for a normal value. */
    private static boolean failure(HttpExchange exchange, String mode) throws IOException {
        switch (mode) {
            case "ERROR" -> reply(exchange, 500, "{\"message\":\"boom\"}");
            case "NOT_FOUND" -> reply(exchange, 404, "{\"message\":\"not found\"}");
            case "MALFORMED" -> reply(exchange, 200, "{\"status\":\"approved\",\"met\":\"true\"}");
            case "SLOW" -> {
                try {
                    Thread.sleep(1_500);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                reply(exchange, 200, "true");
            }
            default -> {
                return false;
            }
        }
        return true;
    }

    private static void reply(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        try {
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
        } catch (IOException clientGone) {
            // The caller timed out first (SLOW); nothing to do.
        } finally {
            exchange.close();
        }
    }
}
