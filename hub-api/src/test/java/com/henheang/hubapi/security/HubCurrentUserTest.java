package com.henheang.hubapi.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.henheang.hubapi.config.HubSupabaseAuthProperties;
import com.henheang.securityapi.security.UserPrincipal;
import com.henheang.supabaseauth.SupabaseAuthenticationConverter;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

/**
 * SEC-05b: the one current-user resolver for the routes the Auth V2 chain can own. Exactly one kind
 * of caller per configuration, and with the pilot on, the route group's own assurance is re-checked
 * here so a routing mistake in the filter chain can't turn into access. Synthetic ids only.
 */
class HubCurrentUserTest {

    private static final String MEMBER = HubAuthorities.MEMBER;
    private static final String USER = SupabaseAuthenticationConverter.USER;
    private static final String MFA = SupabaseAuthenticationConverter.MFA;

    private final HubCurrentUser pilotOn = new HubCurrentUser(properties(true));
    private final HubCurrentUser pilotOff = new HubCurrentUser(properties(false));
    private final UUID alice = UUID.randomUUID();

    // ---- pilot on: Supabase tokens only ------------------------------------------------

    @Test
    void pilotOn_admittedAal2_getsTheSubject_onEveryGroup() {
        Authentication auth = supabase(alice.toString(), USER, MFA, MEMBER);
        for (HubRouteGroup group : HubRouteGroup.values()) {
            assertThat(pilotOn.requireUserId(auth, group)).isEqualTo(alice);
        }
    }

    @Test
    void pilotOn_admittedAal1_getsTheSubject_onlyWhereAal1IsEnough() {
        Authentication auth = supabase(alice.toString(), USER, MEMBER);
        assertThat(pilotOn.requireUserId(auth, HubRouteGroup.SESSION)).isEqualTo(alice);
        assertDenied(pilotOn, auth, HubRouteGroup.INBOX);
    }

    @Test
    void pilotOn_verifiedButNotAdmitted_isDenied_evenWithAal2() {
        Authentication auth = supabase(alice.toString(), USER, MFA);
        for (HubRouteGroup group : HubRouteGroup.values()) {
            assertDenied(pilotOn, auth, group);
        }
    }

    @Test
    void pilotOn_legacyPrincipal_orNoCaller_isDenied() {
        for (HubRouteGroup group : HubRouteGroup.values()) {
            assertDenied(pilotOn, legacy(alice), group);
            assertDenied(pilotOn, null, group);
        }
    }

    // A MEMBER authority with a sub that isn't a canonical UUID can't happen through the chain
    // (USER requires one); if it ever did, it's a 403, not a 500 from a parse error.
    @Test
    void pilotOn_memberWithoutACanonicalSubject_isDenied_notAnError() {
        for (String sub : Arrays.asList("1-1-1-1-1", "not-a-uuid", null)) {
            Authentication auth = supabase(sub, USER, MFA, MEMBER);
            assertDenied(pilotOn, auth, HubRouteGroup.INBOX);
        }
    }

    // ---- pilot off: security-api's principal only, as before -----------------------------

    @Test
    void pilotOff_legacyPrincipal_getsItsId() {
        assertThat(pilotOff.requireUserId(legacy(alice), HubRouteGroup.INBOX)).isEqualTo(alice);
    }

    @Test
    void pilotOff_supabaseToken_isDenied_evenIfAdmittedWithAal2() {
        Authentication auth = supabase(alice.toString(), USER, MFA, MEMBER);
        assertDenied(pilotOff, auth, HubRouteGroup.INBOX);
        assertDenied(pilotOff, null, HubRouteGroup.INBOX);
    }

    // ---- helpers ------------------------------------------------------------------------

    private static void assertDenied(
            HubCurrentUser resolver, Authentication auth, HubRouteGroup g) {
        assertThatThrownBy(() -> resolver.requireUserId(auth, g))
                .isInstanceOf(AccessDeniedException.class);
    }

    private static JwtAuthenticationToken supabase(String subject, String... authorities) {
        Jwt.Builder jwt = Jwt.withTokenValue("synthetic").header("alg", "ES256").claim("aal", "x");
        if (subject != null) {
            jwt.subject(subject);
        }
        return new JwtAuthenticationToken(
                jwt.build(), Arrays.stream(authorities).map(SimpleGrantedAuthority::new).toList());
    }

    private static Authentication legacy(UUID id) {
        UserPrincipal principal =
                new UserPrincipal(
                        id,
                        "legacy@example.com",
                        null,
                        "Legacy",
                        true,
                        null,
                        List.of(new SimpleGrantedAuthority("ROLE_USER")));
        return new UsernamePasswordAuthenticationToken(principal, null, principal.getAuthorities());
    }

    private static HubSupabaseAuthProperties properties(boolean enabled) {
        return new HubSupabaseAuthProperties(
                enabled,
                "https://example-ref.supabase.co",
                "sb_publishable_synthetic_test_only",
                "authenticated",
                Duration.ofSeconds(3));
    }
}
