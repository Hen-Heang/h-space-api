package com.henheang.hubapi.security;

import com.henheang.hubapi.config.HubSupabaseAuthProperties;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import org.springframework.http.HttpMethod;

/**
 * The route groups the Auth V2 chain can own, and the assurance each needs on top of a verified,
 * currently admitted H-Space member. This is the only place a group is declared: {@link
 * HubSupabaseSecurityConfig} builds its matcher and authorization rules from the groups it owns,
 * {@link HubAdmissionFilter} runs the enrollment check for them, and {@link HubCurrentUser}
 * re-checks the same assurance in the controller.
 *
 * <p>A group the chain doesn't own keeps security-api's legacy chain, completely: on one route
 * exactly one kind of credential works, never "try one, then the other". Moving another area onto
 * Supabase identity means one entry here plus its controllers calling {@link HubCurrentUser} - and
 * its own tests. Paths name one area or resource; a catch-all would hand legacy routes to this
 * chain.
 */
public enum HubRouteGroup {

    /** Session probe: {@code aal1} is enough, so the web app can send the user to their code. */
    SESSION(Assurance.AAL1, HttpMethod.GET, "/api/hub/session"),

    /** Quick Capture Inbox: {@code aal2} on every request (decision H12). */
    INBOX(Assurance.AAL2, null, "/api/hub/inbox-items", "/api/hub/inbox-items/**"),

    /**
     * The whole Finance area ({@code com.henheang.financeapi}), opt-in: owned only when {@code
     * hub.supabase-auth.finance-enabled} is set on top of the pilot. {@code aal2} only for an
     * account with a verified authenticator - the web app's Finance rule (SEC-06, owner decision
     * 2026-12-03).
     */
    FINANCE(Assurance.AAL2_IF_ENROLLED, null, "/api/finance", "/api/finance/**");

    /** Authenticator assurance a group requires, from the token and, if needed, Supabase. */
    public enum Assurance {
        /** Any admitted session. */
        AAL1,
        /** The token's {@code aal} must be {@code aal2}. */
        AAL2,
        /**
         * {@code aal2} if the account has a verified authenticator, any session otherwise. The
         * token alone can't tell, so the chain asks Supabase ({@code kori_mfa_requirement_met()},
         * the RLS rule) on each request where the token is only {@code aal1}; no answer is a 503.
         */
        AAL2_IF_ENROLLED
    }

    private final Assurance assurance;
    private final HttpMethod method;
    private final String[] paths;

    HubRouteGroup(Assurance assurance, HttpMethod method, String... paths) {
        this.assurance = assurance;
        this.method = method;
        this.paths = paths;
    }

    public Assurance assurance() {
        return assurance;
    }

    /** {@code aal2} on every request, whatever the account. */
    public boolean requiresMfa() {
        return assurance == Assurance.AAL2;
    }

    /** The one method the group accepts, or empty for any method; others are denied. */
    public Optional<HttpMethod> method() {
        return Optional.ofNullable(method);
    }

    public String[] paths() {
        return paths.clone();
    }

    /**
     * Whether the Auth V2 chain owns this group under this configuration: always needs the pilot
     * ({@code hub.supabase-auth.enabled}); an opt-in group also needs its own flag.
     */
    public boolean ownedBy(HubSupabaseAuthProperties config) {
        if (!config.enabled()) {
            return false;
        }
        return switch (this) {
            case SESSION, INBOX -> true;
            case FINANCE -> config.financeEnabled();
        };
    }

    /** The groups the chain owns under this configuration. */
    public static List<HubRouteGroup> owned(HubSupabaseAuthProperties config) {
        return Arrays.stream(values()).filter(g -> g.ownedBy(config)).toList();
    }

    /** Every path of the given groups: what the chain's security matcher owns. */
    public static String[] pathsOf(List<HubRouteGroup> groups) {
        return groups.stream().flatMap(g -> Arrays.stream(g.paths)).toArray(String[]::new);
    }

    /** Every path of every group. */
    public static String[] allPaths() {
        return pathsOf(Arrays.asList(values()));
    }
}
