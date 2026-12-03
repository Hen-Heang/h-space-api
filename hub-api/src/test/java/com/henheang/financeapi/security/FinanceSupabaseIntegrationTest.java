package com.henheang.financeapi.security;

import static com.henheang.financeapi.security.FinanceEndpoints.json;
import static com.henheang.financeapi.security.FinanceEndpoints.krw;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.notNullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.henheang.hubapi.HubApiApplication;
import com.henheang.hubapi.support.SyntheticSupabase;
import com.henheang.securityapi.domain.AuthProvider;
import com.henheang.securityapi.domain.User;
import com.henheang.securityapi.repository.UserRepository;
import com.henheang.securityapi.security.JwtTokenProvider;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

/**
 * SEC-06 Phase A: Finance on the Auth V2 chain - pilot on and {@code finance-enabled} on - against
 * a synthetic Supabase on loopback and the real Flyway schema. Every Finance endpoint is checked
 * against every gate: token (401), membership (403 / 503), "aal2 if enrolled" (403 / 503), and
 * ownership (404). Synthetic users and data only.
 *
 * <p>Alice and Bob have a {@code users} row with the same UUID as their Supabase subject - how
 * imported accounts line up. Since Phase B (finance V3) Finance rows belong to {@code app_users},
 * so Supabase-only members (no {@code users} row) are covered too.
 */
@SpringBootTest(classes = HubApiApplication.class)
@AutoConfigureMockMvc
@Transactional
class FinanceSupabaseIntegrationTest {

    private static final String MFA_MESSAGE =
            "This needs a session verified with your authenticator code.";

    private static final SyntheticSupabase SUPABASE = new SyntheticSupabase();

    @DynamicPropertySource
    static void financeOnThePilot(DynamicPropertyRegistry registry) {
        registry.add("hub.supabase-auth.enabled", () -> "true");
        registry.add("hub.supabase-auth.finance-enabled", () -> "true");
        registry.add("hub.supabase-auth.url", SUPABASE::url);
        registry.add("hub.supabase-auth.publishable-key", () -> SyntheticSupabase.PUBLISHABLE_KEY);
        registry.add("hub.supabase-auth.admission-timeout", () -> "500ms");
    }

    @AfterAll
    static void stopSupabase() {
        SUPABASE.close();
    }

    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private UserRepository userRepository;
    @Autowired private JwtTokenProvider legacyTokens;

    private User aliceUser;
    private UUID alice;
    private UUID bob;

    @BeforeEach
    void freshUsers() {
        aliceUser = saveLegacyUser();
        alice = aliceUser.getId();
        bob = saveLegacyUser().getId();
        SUPABASE.admission.put(alice.toString(), "approved");
        SUPABASE.admission.put(bob.toString(), "approved");
    }

    private static List<Supplier<MockHttpServletRequestBuilder>> everyEndpoint() {
        return FinanceEndpoints.every();
    }

    // ---- token gate: 401 before any lookup ---------------------------------------------

    @Test
    void everyEndpoint_withoutAToken_is401() throws Exception {
        int callsBefore = SUPABASE.admissionCalls.get() + SUPABASE.mfaCalls.get();
        for (var request : everyEndpoint()) {
            mvc.perform(request.get()).andExpect(status().isUnauthorized());
        }
        assertThat(SUPABASE.admissionCalls.get() + SUPABASE.mfaCalls.get()).isEqualTo(callsBefore);
    }

    // ISO-01 for Finance: with Finance on the pilot chain, a valid security-api JWT is no
    // credential there - no fallback from one kind to the other.
    @Test
    void everyEndpoint_legacySpringJwt_is401_noFallback() throws Exception {
        String legacy = legacyTokens.generateToken(aliceUser);
        for (var request : everyEndpoint()) {
            send(request.get(), legacy).andExpect(status().isUnauthorized());
        }
    }

    @Test
    void badTokens_are401_beforeAnyLookup() throws Exception {
        int admissionBefore = SUPABASE.admissionCalls.get();
        int mfaBefore = SUPABASE.mfaCalls.get();
        List<String> bad =
                List.of(
                        SUPABASE.token(alice, "aal2", c -> c.audience("anon")),
                        SUPABASE.token(
                                alice, "aal2", c -> c.issuer("https://evil.example/auth/v1")),
                        SUPABASE.token(
                                alice,
                                "aal2",
                                c ->
                                        c.expirationTime(
                                                java.util.Date.from(
                                                        java.time.Instant.now()
                                                                .minusSeconds(600)))),
                        SUPABASE.token(alice, "aal2", c -> c.expirationTime(null)),
                        SUPABASE.token(alice, "aal2", c -> c.claim("client_id", "test-client")),
                        SUPABASE.tokenFromUnpublishedKey(alice, "aal2"),
                        SUPABASE.hs256Token(alice, "aal2"),
                        "not-a-jwt");
        for (String token : bad) {
            for (var request : everyEndpoint()) {
                send(request.get(), token).andExpect(status().isUnauthorized());
            }
        }
        assertThat(SUPABASE.admissionCalls.get()).isEqualTo(admissionBefore);
        assertThat(SUPABASE.mfaCalls.get()).isEqualTo(mfaBefore);
    }

    @Test
    void nonUuidSubject_is403_withoutAnyLookup() throws Exception {
        int admissionBefore = SUPABASE.admissionCalls.get();
        String token = SUPABASE.token(alice, "aal2", c -> c.subject("service"));
        expectForbidden(send(get("/api/finance/categories"), token));
        assertThat(SUPABASE.admissionCalls.get()).isEqualTo(admissionBefore);
    }

    // ---- membership gate ---------------------------------------------------------------

    @Test
    void everyEndpoint_notAdmittedOrSuspended_is403_neverAskedAboutMfa_writesNothing()
            throws Exception {
        int mfaBefore = SUPABASE.mfaCalls.get();
        for (String status : new String[] {null, "suspended", "pending", "active", "deleted"}) {
            if (status == null) {
                SUPABASE.admission.remove(alice.toString());
            } else {
                SUPABASE.admission.put(alice.toString(), status);
            }
            for (String aal : List.of("aal1", "aal2")) {
                for (var request : everyEndpoint()) {
                    expectForbidden(send(request.get(), SUPABASE.token(alice, aal)));
                }
            }
        }
        assertThat(SUPABASE.mfaCalls.get()).isEqualTo(mfaBefore);
        assertThat(categoriesOwnedBy(alice)).isZero();
        assertThat(transactionsOwnedBy(alice)).isZero();
    }

    @Test
    void everyEndpoint_admissionUnavailable_is503_neverAdmitted() throws Exception {
        for (String mode : List.of("ERROR", "MALFORMED", "SLOW")) {
            SUPABASE.admission.put(alice.toString(), mode);
            for (var request : everyEndpoint()) {
                expectUnavailable(send(request.get(), SUPABASE.token(alice, "aal2")));
            }
        }
        assertThat(categoriesOwnedBy(alice)).isZero();
    }

    @Test
    void suspension_appliesToTheNextRequest() throws Exception {
        String token = SUPABASE.token(alice, "aal2");
        send(get("/api/finance/categories"), token).andExpect(status().isOk());
        SUPABASE.admission.put(alice.toString(), "suspended");
        expectForbidden(send(get("/api/finance/categories"), token));
        SUPABASE.admission.put(alice.toString(), "approved");
        send(get("/api/finance/categories"), token).andExpect(status().isOk());
    }

    // ---- "aal2 if enrolled" ------------------------------------------------------------

    @Test
    void enrolledAal1_everyEndpoint_is403_withTheMfaMessage_writesNothing() throws Exception {
        SUPABASE.mfa.put(alice.toString(), "false");
        String aal1 = SUPABASE.token(alice, "aal1");
        for (var request : everyEndpoint()) {
            expectForbidden(send(request.get(), aal1))
                    .andExpect(jsonPath("$.status.message").value(MFA_MESSAGE));
        }
        assertThat(categoriesOwnedBy(alice)).isZero();
        assertThat(transactionsOwnedBy(alice)).isZero();
    }

    @Test
    void notEnrolledAal1_canUseFinance() throws Exception {
        SUPABASE.mfa.put(alice.toString(), "true");
        String aal1 = SUPABASE.token(alice, "aal1");
        String category = createCategory(aal1, "Test Food");
        data(send(post("/api/finance/transactions"), aal1, krw("2026-11-10", 12_000, category)));
        JsonNode summary = data(send(get("/api/finance/analytics/categories?month=2026-11"), aal1));
        assertThat(summary.path("totalExpenseKrw").decimalValue()).isEqualByComparingTo("12000");
    }

    // An aal2 session meets the rule without asking: even a failing or "false" function
    // isn't consulted.
    @Test
    void aal2_needsNoLookup_evenWhenTheFunctionWouldFail() throws Exception {
        for (String mode : List.of("false", "ERROR", "SLOW")) {
            SUPABASE.mfa.put(alice.toString(), mode);
            int before = SUPABASE.mfaCalls.get();
            send(get("/api/finance/categories"), SUPABASE.token(alice, "aal2"))
                    .andExpect(status().isOk());
            assertThat(SUPABASE.mfaCalls.get()).isEqualTo(before);
        }
    }

    // Fail closed: no usable answer is a 503, never "no authenticator".
    @Test
    void aal1_functionUnavailable_is503_writesNothing() throws Exception {
        for (String mode : List.of("ERROR", "NOT_FOUND", "MALFORMED", "SLOW", "\"true\"", "null")) {
            SUPABASE.mfa.put(alice.toString(), mode);
            String aal1 = SUPABASE.token(alice, "aal1");
            expectUnavailable(send(get("/api/finance/categories"), aal1));
            expectUnavailable(
                    send(
                            post("/api/finance/categories"),
                            aal1,
                            Map.of("name", "Test", "type", "expense")));
        }
        assertThat(categoriesOwnedBy(alice)).isZero();
    }

    // The function is asked as the caller - their own token, the publishable key - with POST {}.
    @Test
    void functionIsAskedWithTheCallersOwnToken() throws Exception {
        String aal1 = SUPABASE.token(alice, "aal1");
        send(get("/api/finance/categories"), aal1).andExpect(status().isOk());
        assertThat(SUPABASE.lastMfaMethod.get()).isEqualTo("POST");
        assertThat(SUPABASE.lastMfaApikey.get()).isEqualTo(SyntheticSupabase.PUBLISHABLE_KEY);
        assertThat(SUPABASE.lastMfaAuthorization.get()).isEqualTo("Bearer " + aal1);
        assertThat(SUPABASE.lastMfaBody.get()).isEqualTo("{}");
    }

    // A newly added authenticator applies at once: no cached verdict.
    @Test
    void enrollingAnAuthenticator_appliesToTheNextRequest() throws Exception {
        String aal1 = SUPABASE.token(alice, "aal1");
        SUPABASE.mfa.put(alice.toString(), "true");
        send(get("/api/finance/categories"), aal1).andExpect(status().isOk());
        SUPABASE.mfa.put(alice.toString(), "false");
        expectForbidden(send(get("/api/finance/categories"), aal1));
    }

    // ---- ownership: Alice and Bob ---------------------------------------------------------

    @Test
    void bob_neverSeesOrChangesAlicesFinance() throws Exception {
        String a = SUPABASE.token(alice, "aal2");
        String b = SUPABASE.token(bob, "aal2");
        String category = createCategory(a, "Test Food");
        String method =
                data(send(post("/api/finance/payment-methods"), a, Map.of("name", "Test Card")))
                        .path("id")
                        .asText();
        Map<String, Object> body = krw("2026-11-10", 12_345, category);
        body.put("paymentMethodId", method);
        String tx = data(send(post("/api/finance/transactions"), a, body)).path("id").asText();

        // Lists and aggregates
        assertThat(data(send(get("/api/finance/categories"), b))).isEmpty();
        assertThat(data(send(get("/api/finance/payment-methods"), b))).isEmpty();
        assertThat(
                        data(send(
                                        get(
                                                "/api/finance/transactions?start=2026-11-01&end=2026-12-01"),
                                        b))
                                .path("transactions"))
                .isEmpty();
        assertThat(
                        data(send(get("/api/finance/analytics/categories?month=2026-11"), b))
                                .path("categories"))
                .isEmpty();
        assertThat(data(send(get("/api/finance/transactions/suggestions?q=Synthetic"), b)))
                .isEmpty();

        // Alice's ids in Bob's path or body: 404, never a change
        send(patch("/api/finance/categories/" + category), b, Map.of("name", "Mine"))
                .andExpect(status().isNotFound());
        send(delete("/api/finance/categories/" + category), b).andExpect(status().isNotFound());
        send(patch("/api/finance/payment-methods/" + method), b, Map.of("name", "Mine"))
                .andExpect(status().isNotFound());
        send(delete("/api/finance/payment-methods/" + method), b).andExpect(status().isNotFound());
        send(patch("/api/finance/transactions/" + tx), b, krw("2026-11-11", 1, null))
                .andExpect(status().isNotFound());
        send(delete("/api/finance/transactions/" + tx), b).andExpect(status().isNotFound());
        send(post("/api/finance/transactions"), b, krw("2026-11-11", 1, category))
                .andExpect(status().isNotFound());
        assertThat(
                        data(send(
                                        post("/api/finance/transactions/bulk"),
                                        b,
                                        Map.of("action", "delete", "ids", List.of(tx))))
                                .path("affected")
                                .asInt())
                .isZero();

        // Alice's data is intact
        JsonNode summary = data(send(get("/api/finance/analytics/categories?month=2026-11"), a));
        assertThat(summary.path("totalExpenseKrw").decimalValue()).isEqualByComparingTo("12345");
        assertThat(transactionsOwnedBy(bob)).isZero();
    }

    // The owner is the token's subject; nothing in the body can name another.
    @Test
    void bodyOwnerFields_neverChooseTheOwner() throws Exception {
        String b = SUPABASE.token(bob, "aal2");
        Map<String, Object> body = new HashMap<>();
        body.put("name", "Test Sneaky");
        body.put("type", "expense");
        body.put("userId", alice.toString());
        body.put("user_id", alice.toString());
        send(post("/api/finance/categories"), b, body);
        assertThat(categoriesOwnedBy(alice)).isZero();
    }

    // ---- scope: Finance on the chain widens nothing else ----------------------------------

    @Test
    void supabaseToken_stillGetsNothingOnLegacyOnlyRoutes() throws Exception {
        String token = SUPABASE.token(alice, "aal2");
        for (String route : List.of("/api/auth/user", "/api/hub/vault/items")) {
            send(get(route), token).andExpect(status().isUnauthorized());
        }
    }

    @Test
    void errorBodies_leakNoInternals() throws Exception {
        SUPABASE.mfa.put(alice.toString(), "ERROR");
        List<String> bodies =
                List.of(
                        body(send(get("/api/finance/categories"), "not-a-jwt")),
                        body(send(get("/api/finance/categories"), SUPABASE.token(alice, "aal1"))),
                        body(
                                send(
                                        get("/api/finance/categories"),
                                        SUPABASE.token(bob, "aal2", c -> c.audience("anon")))));
        for (String body : bodies) {
            assertThat(body)
                    .doesNotContainIgnoringCase("exception")
                    .doesNotContain("Jwt")
                    .doesNotContain("at com.")
                    .doesNotContain(SUPABASE.url());
        }
    }

    // ---- Phase B: Supabase-only members --------------------------------------------------

    // Since finance V3 Finance rows belong to app_users, so a member with no security-api
    // users row can write: the first create adds their app_users row (and nothing else).
    // Carol and Dave are both Supabase-only, and stay isolated from each other.
    @Test
    void supabaseOnlyMembers_canWriteFinance_andStayIsolated() throws Exception {
        UUID carol = UUID.randomUUID();
        UUID dave = UUID.randomUUID();
        SUPABASE.admission.put(carol.toString(), "approved");
        SUPABASE.admission.put(dave.toString(), "approved");
        String c = SUPABASE.token(carol, "aal2");
        String d = SUPABASE.token(dave, "aal2");

        assertThat(data(send(get("/api/finance/categories"), c))).isEmpty();
        String category = createCategory(c, "Test Food");
        String method =
                data(send(post("/api/finance/payment-methods"), c, Map.of("name", "Test Card")))
                        .path("id")
                        .asText();
        Map<String, Object> body = krw("2026-11-10", 12_345, category);
        body.put("paymentMethodId", method);
        String tx = data(send(post("/api/finance/transactions"), c, body)).path("id").asText();

        assertThat(anchorRows(carol)).isEqualTo(1);
        assertThat(usersRows(carol)).isZero();
        assertThat(categoriesOwnedBy(carol)).isEqualTo(1);
        assertThat(transactionsOwnedBy(carol)).isEqualTo(1);

        // Dave reads nothing of Carol's and can't change it.
        assertThat(data(send(get("/api/finance/categories"), d))).isEmpty();
        assertThat(data(send(get("/api/finance/payment-methods"), d))).isEmpty();
        send(patch("/api/finance/categories/" + category), d, Map.of("name", "Mine"))
                .andExpect(status().isNotFound());
        send(delete("/api/finance/payment-methods/" + method), d).andExpect(status().isNotFound());
        send(patch("/api/finance/transactions/" + tx), d, krw("2026-11-11", 1, null))
                .andExpect(status().isNotFound());
        send(delete("/api/finance/transactions/" + tx), d).andExpect(status().isNotFound());

        // Carol's category or payment method in Dave's body: 404, nothing stored.
        send(post("/api/finance/transactions"), d, krw("2026-11-11", 1, category))
                .andExpect(status().isNotFound());
        Map<String, Object> foreignMethod = krw("2026-11-11", 1, null);
        foreignMethod.put("paymentMethodId", method);
        send(post("/api/finance/transactions"), d, foreignMethod).andExpect(status().isNotFound());
        assertThat(transactionsOwnedBy(dave)).isZero();

        // Carol's data is intact.
        assertThat(categoriesOwnedBy(carol)).isEqualTo(1);
        assertThat(transactionsOwnedBy(carol)).isEqualTo(1);
    }

    // ---- helpers ------------------------------------------------------------------------

    private String createCategory(String token, String name) throws Exception {
        return data(send(
                        post("/api/finance/categories"),
                        token,
                        Map.of("name", name, "type", "expense")))
                .path("id")
                .asText();
    }

    private ResultActions send(MockHttpServletRequestBuilder request, String token)
            throws Exception {
        return mvc.perform(request.header(HttpHeaders.AUTHORIZATION, "Bearer " + token));
    }

    private ResultActions send(MockHttpServletRequestBuilder request, String token, Object body)
            throws Exception {
        return send(json(request, body), token);
    }

    private JsonNode data(ResultActions result) throws Exception {
        return objectMapper
                .readTree(
                        result.andExpect(status().isOk())
                                .andReturn()
                                .getResponse()
                                .getContentAsString())
                .path("data");
    }

    private static String body(ResultActions result) throws Exception {
        return result.andReturn().getResponse().getContentAsString();
    }

    private static ResultActions expectForbidden(ResultActions result) throws Exception {
        return result.andExpect(status().isForbidden())
                .andExpect(jsonPath("$.status.code").value(40300))
                .andExpect(jsonPath("$.status.requestId", notNullValue()));
    }

    private static void expectUnavailable(ResultActions result) throws Exception {
        result.andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.status.requestId", notNullValue()));
    }

    private int categoriesOwnedBy(UUID user) {
        Integer n =
                jdbc.queryForObject(
                        "SELECT count(*) FROM finance_categories WHERE user_id = ?",
                        Integer.class,
                        user);
        return n == null ? 0 : n;
    }

    private int anchorRows(UUID user) {
        Integer n =
                jdbc.queryForObject(
                        "SELECT count(*) FROM app_users WHERE id = ?", Integer.class, user);
        return n == null ? 0 : n;
    }

    private int usersRows(UUID user) {
        Integer n =
                jdbc.queryForObject("SELECT count(*) FROM users WHERE id = ?", Integer.class, user);
        return n == null ? 0 : n;
    }

    private int transactionsOwnedBy(UUID user) {
        Integer n =
                jdbc.queryForObject(
                        "SELECT count(*) FROM finance_transactions WHERE user_id = ?",
                        Integer.class,
                        user);
        return n == null ? 0 : n;
    }

    private User saveLegacyUser() {
        String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        User user = new User();
        user.setEmail("finance-sb-" + suffix + "@example.com");
        user.setUsername("s" + suffix);
        user.setName("Finance Supabase Tester");
        user.setProvider(AuthProvider.LOCAL);
        user.setEmailVerified(true);
        return userRepository.saveAndFlush(user);
    }
}
