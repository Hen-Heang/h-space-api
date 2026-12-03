package com.henheang.hubapi.security;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.henheang.hubapi.config.HubSupabaseAuthProperties;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The pilot's two reads from Supabase's Data API, both with the project's publishable key as {@code
 * apikey} and the <em>caller's own</em> bearer token - no service-role key, no admin API:
 *
 * <ul>
 *   <li>admission: {@code GET <url>/rest/v1/kori_app_access?select=status&user_id=eq.<id>}; the
 *       table's row-level security returns at most the caller's row;
 *   <li>MFA requirement: {@code POST <url>/rest/v1/rpc/kori_mfa_requirement_met} with {@code {}};
 *       the function (security definer, granted to {@code authenticated} only) answers for the
 *       caller the token names: {@code aal2}, or no verified authenticator.
 * </ul>
 *
 * <p>Both fail closed: anything but a 200 with the expected JSON within the deadline is {@code
 * UNAVAILABLE}. Admission: no row, or a row whose status isn't exactly {@code approved}, is {@code
 * DENIED}. MFA: only a JSON {@code true} is {@code MET}, only {@code false} is {@code NOT_MET}.
 * Redirects aren't followed, a reply is capped at {@value #MAX_BODY_BYTES} bytes, and nothing about
 * the token or a reply body is logged.
 */
public class SupabaseDataApiAdmissionClient implements AdmissionClient, MfaRequirementClient {

    private static final Logger log = LoggerFactory.getLogger(SupabaseDataApiAdmissionClient.class);

    static final String TABLE = "kori_app_access";
    static final String MFA_FUNCTION = "kori_mfa_requirement_met";
    static final int MAX_BODY_BYTES = 4 * 1024;

    // Runs each lookup (headers + body) so the request thread can give up on time.
    // Daemon threads; a lookup abandoned at the deadline has its stream closed.
    private static final ExecutorService READERS =
            Executors.newCachedThreadPool(
                    task -> {
                        Thread thread = new Thread(task, "hub-admission-lookup");
                        thread.setDaemon(true);
                        return thread;
                    });

    private final HttpClient http;
    private final String baseUrl;
    private final String publishableKey;
    private final Duration timeout;
    private final ObjectMapper objectMapper;

    public SupabaseDataApiAdmissionClient(
            HubSupabaseAuthProperties properties, ObjectMapper objectMapper) {
        this.baseUrl = properties.normalizedUrl();
        this.publishableKey = properties.publishableKey().trim();
        this.timeout = properties.admissionTimeout();
        this.objectMapper = objectMapper;
        this.http =
                HttpClient.newBuilder()
                        .connectTimeout(timeout)
                        .followRedirects(HttpClient.Redirect.NEVER)
                        .build();
    }

    @Override
    public Admission check(UUID userId, String bearerToken) {
        HttpRequest request =
                callerRequest(
                                "/rest/v1/"
                                        + TABLE
                                        + "?select=status&user_id=eq."
                                        + userId
                                        + "&limit=2",
                                bearerToken)
                        .GET()
                        .build();
        return exchange(
                request,
                "Admission lookup",
                SupabaseDataApiAdmissionClient::interpret,
                Admission.UNAVAILABLE);
    }

    @Override
    public MfaRequirement requirementFor(String bearerToken) {
        HttpRequest request =
                callerRequest("/rest/v1/rpc/" + MFA_FUNCTION, bearerToken)
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString("{}"))
                        .build();
        return exchange(
                request,
                "MFA requirement lookup",
                SupabaseDataApiAdmissionClient::interpretMfa,
                MfaRequirement.UNAVAILABLE);
    }

    private HttpRequest.Builder callerRequest(String pathAndQuery, String bearerToken) {
        return HttpRequest.newBuilder(URI.create(baseUrl + pathAndQuery))
                .timeout(timeout)
                .header("apikey", publishableKey)
                .header("Authorization", "Bearer " + bearerToken)
                .header("Accept", "application/json");
    }

    /**
     * One bounded exchange. The request timeout only bounds the wait for response headers; a server
     * that then stalls the body would block a plain read forever. So the whole exchange - headers
     * and body - runs off the request thread, and the caller waits for at most {@code timeout} in
     * total. On expiry the stream is closed (ending the read) and the answer is {@code
     * unavailable}.
     */
    private <T> T exchange(
            HttpRequest request, String what, Function<JsonNode, T> interpret, T unavailable) {
        AtomicReference<InputStream> openBody = new AtomicReference<>();
        CompletableFuture<T> exchange =
                CompletableFuture.supplyAsync(
                        () -> fetch(request, openBody, what, interpret, unavailable), READERS);
        try {
            return exchange.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException tooSlow) {
            log.warn("{} failed: no complete reply within {} ms", what, timeout.toMillis());
            closeQuietly(openBody.get());
            exchange.cancel(true);
            return unavailable;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            log.warn("{} interrupted", what);
            closeQuietly(openBody.get());
            exchange.cancel(true);
            return unavailable;
        } catch (ExecutionException | RuntimeException failure) {
            log.warn("{} failed: {}", what, failure.getClass().getSimpleName());
            return unavailable;
        }
    }

    private <T> T fetch(
            HttpRequest request,
            AtomicReference<InputStream> openBody,
            String what,
            Function<JsonNode, T> interpret,
            T unavailable) {
        try {
            HttpResponse<InputStream> response =
                    http.send(request, HttpResponse.BodyHandlers.ofInputStream());
            try (InputStream body = response.body()) {
                openBody.set(body);
                if (response.statusCode() != 200) {
                    log.warn("{} failed: HTTP {}", what, response.statusCode());
                    return unavailable;
                }
                byte[] bytes = body.readNBytes(MAX_BODY_BYTES + 1);
                if (bytes.length > MAX_BODY_BYTES) {
                    log.warn("{} failed: reply too large", what);
                    return unavailable;
                }
                return interpret.apply(objectMapper.readTree(bytes));
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return unavailable;
        } catch (IOException | RuntimeException failure) {
            // Class name only: an exception message can carry a URL or a reply fragment.
            // (A stream closed by the timeout above also lands here; that's expected.)
            log.debug("{} ended: {}", what, failure.getClass().getSimpleName());
            return unavailable;
        }
    }

    private static void closeQuietly(InputStream stream) {
        if (stream == null) {
            return;
        }
        try {
            stream.close();
        } catch (IOException ignored) {
            // Already failing closed; nothing else to do.
        }
    }

    static Admission interpret(JsonNode rows) {
        if (rows == null || !rows.isArray() || rows.size() > 1) {
            return Admission.UNAVAILABLE;
        }
        if (rows.isEmpty()) {
            return Admission.DENIED;
        }
        JsonNode status = rows.get(0).get("status");
        if (status == null || !status.isTextual()) {
            return Admission.UNAVAILABLE;
        }
        return "approved".equals(status.textValue()) ? Admission.APPROVED : Admission.DENIED;
    }

    /** A scalar function's reply is the bare JSON value: only a boolean is an answer. */
    static MfaRequirement interpretMfa(JsonNode reply) {
        if (reply == null || !reply.isBoolean()) {
            return MfaRequirement.UNAVAILABLE;
        }
        return reply.booleanValue() ? MfaRequirement.MET : MfaRequirement.NOT_MET;
    }
}
