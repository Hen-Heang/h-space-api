package com.henheang.hubapi.security;

import java.util.Arrays;
import java.util.Optional;
import org.springframework.http.HttpMethod;

/**
 * The route groups the Auth V2 chain owns, and the assurance each needs on top of a verified,
 * currently admitted H-Space member. This is the only place a group is declared: {@link
 * HubSupabaseSecurityConfig} builds its matcher and authorization rules from it, and {@link
 * HubCurrentUser} re-checks the same assurance in the controller.
 *
 * <p>Moving another area (e.g. Finance) onto Supabase identity means one entry here plus its
 * controllers calling {@link HubCurrentUser} - and its own tests. Paths are concrete hub routes; a
 * catch-all would hand legacy routes to this chain.
 */
public enum HubRouteGroup {

    /** Session probe: {@code aal1} is enough, so the web app can send the user to their code. */
    SESSION(Assurance.AAL1, HttpMethod.GET, "/api/hub/session"),

    /** Quick Capture Inbox: {@code aal2} on every request (decision H12). */
    INBOX(Assurance.AAL2, null, "/api/hub/inbox-items", "/api/hub/inbox-items/**");

    /** Authenticator assurance a group requires, from the token's {@code aal} claim. */
    public enum Assurance {
        AAL1,
        AAL2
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

    /** Every path of every group: what the chain's security matcher owns. */
    public static String[] allPaths() {
        return Arrays.stream(values()).flatMap(g -> Arrays.stream(g.paths)).toArray(String[]::new);
    }
}
