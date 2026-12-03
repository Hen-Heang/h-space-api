package com.henheang.financeapi.security;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.henheang.hubapi.support.SyntheticSupabase;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** The pilot on, Finance's flag off: Session and Inbox move to Supabase, Finance stays legacy. */
class FinancePilotOnFinanceOffLegacyAuthTest extends FinanceLegacyAuthChecks {

    @DynamicPropertySource
    static void pilotOnly(DynamicPropertyRegistry registry) {
        registry.add("hub.supabase-auth.enabled", () -> "true");
        registry.add("hub.supabase-auth.finance-enabled", () -> "false");
        registry.add("hub.supabase-auth.url", SUPABASE::url);
        registry.add("hub.supabase-auth.publishable-key", () -> SyntheticSupabase.PUBLISHABLE_KEY);
        registry.add("hub.supabase-auth.admission-timeout", () -> "500ms");
    }

    // The same kind of Supabase token Finance refuses is good on the pilot's own routes.
    @Test
    void theSupabaseTokenFinanceRefuses_stillWorksOnTheSessionProbe() throws Exception {
        UUID user = UUID.randomUUID();
        SUPABASE.admission.put(user.toString(), "approved");
        mvc.perform(
                        get("/api/hub/session")
                                .header(
                                        HttpHeaders.AUTHORIZATION,
                                        "Bearer " + SUPABASE.token(user, "aal1")))
                .andExpect(status().isOk());
    }
}
