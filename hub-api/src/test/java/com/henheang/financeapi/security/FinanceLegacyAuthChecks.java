package com.henheang.financeapi.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.henheang.hubapi.HubApiApplication;
import com.henheang.hubapi.support.SyntheticSupabase;
import com.henheang.securityapi.domain.AuthProvider;
import com.henheang.securityapi.domain.User;
import com.henheang.securityapi.repository.UserRepository;
import com.henheang.securityapi.security.JwtTokenProvider;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

/**
 * SEC-06: with Finance's own flag off, Finance keeps security-api's JWT exactly as before, whether
 * or not the Auth V2 pilot is on - and a Supabase token is no credential there (no fallback either
 * way). Subclasses set the flags. Synthetic users only.
 */
@SpringBootTest(classes = HubApiApplication.class)
@AutoConfigureMockMvc
@Transactional
abstract class FinanceLegacyAuthChecks {

    // Shared by both subclasses (one per flag set), so it is not closed after either: the
    // loopback server stops with the test JVM.
    static final SyntheticSupabase SUPABASE = new SyntheticSupabase();

    @Autowired MockMvc mvc;
    @Autowired private UserRepository userRepository;
    @Autowired private JwtTokenProvider legacyTokens;

    // Every endpoint reaches its controller: 200, or 404 for an id the caller doesn't own.
    @Test
    void everyEndpoint_legacyJwt_reachesFinance() throws Exception {
        String legacy = legacyTokens.generateToken(saveLegacyUser());
        assertThat(FinanceEndpoints.every()).hasSize(FinanceEndpoints.COUNT);
        int i = 0;
        for (var request : FinanceEndpoints.every()) {
            int status =
                    mvc.perform(request.get().header(HttpHeaders.AUTHORIZATION, "Bearer " + legacy))
                            .andReturn()
                            .getResponse()
                            .getStatus();
            assertThat(status).as("endpoint #" + i++).isIn(200, 404);
        }
    }

    @Test
    void everyEndpoint_supabaseToken_is401_neverLooksAnythingUp() throws Exception {
        UUID user = saveLegacyUser().getId(); // same UUID as a users row: still no credential
        SUPABASE.admission.put(user.toString(), "approved");
        int calls = SUPABASE.admissionCalls.get() + SUPABASE.mfaCalls.get();
        for (String aal : new String[] {"aal1", "aal2"}) {
            String token = SUPABASE.token(user, aal);
            for (var request : FinanceEndpoints.every()) {
                mvc.perform(request.get().header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                        .andExpect(status().isUnauthorized());
            }
        }
        assertThat(SUPABASE.admissionCalls.get() + SUPABASE.mfaCalls.get()).isEqualTo(calls);
    }

    @Test
    void everyEndpoint_withoutAToken_is401() throws Exception {
        for (var request : FinanceEndpoints.every()) {
            MockHttpServletRequestBuilder built = request.get();
            mvc.perform(built).andExpect(status().isUnauthorized());
        }
    }

    User saveLegacyUser() {
        String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        User user = new User();
        user.setEmail("finance-legacy-" + suffix + "@example.com");
        user.setUsername("l" + suffix);
        user.setName("Finance Legacy Tester");
        user.setProvider(AuthProvider.LOCAL);
        user.setEmailVerified(true);
        return userRepository.saveAndFlush(user);
    }
}
