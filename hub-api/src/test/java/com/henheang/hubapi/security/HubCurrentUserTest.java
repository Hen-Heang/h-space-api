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

    private static final String MFA_MET = HubAuthorities.MFA_REQUIREMENT_MET;

    /** The groups the chain owns with the pilot on and Finance's own flag off. */
    private static final List<HubRouteGroup> PILOT_GROUPS =
            List.of(HubRouteGroup.SESSION, HubRouteGroup.INBOX);

    private final HubCurrentUser pilotOn = new HubCurrentUser(properties(true, false));
    private final HubCurrentUser financeOn = new HubCurrentUser(properties(true, true));
    private final HubCurrentUser pilotOff = new HubCurrentUser(properties(false, false));
    private final UUID alice = UUID.randomUUID();

    // ---- pilot on: Supabase tokens only ------------------------------------------------

    @Test
    void pilotOn_admittedAal2_getsTheSubject_onEveryGroup() {
        Authentication auth = supabase(alice.toString(), USER, MFA, MEMBER);
        for (HubRouteGroup group : PILOT_GROUPS) {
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
        for (HubRouteGroup group : PILOT_GROUPS) {
            assertDenied(pilotOn, auth, group);
        }
    }

    @Test
    void pilotOn_legacyPrincipal_orNoCaller_isDenied() {
        for (HubRouteGroup group : PILOT_GROUPS) {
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

    // ---- Finance (SEC-06): its own flag, on top of the pilot -----------------------------

    @Test
    void financeFlagOff_finance_staysLegacy_evenWithThePilotOn() {
        assertThat(pilotOn.requireUserId(legacy(alice), HubRouteGroup.FINANCE)).isEqualTo(alice);
        Authentication supabase = supabase(alice.toString(), USER, MFA, MEMBER, MFA_MET);
        assertDenied(pilotOn, supabase, HubRouteGroup.FINANCE);
        assertThat(pilotOff.requireUserId(legacy(alice), HubRouteGroup.FINANCE)).isEqualTo(alice);
        assertDenied(pilotOff, supabase, HubRouteGroup.FINANCE);
    }

    @Test
    void financeFlagOn_memberWhoMeetsTheMfaRule_getsTheSubject_aal1OrAal2() {
        assertThat(
                        financeOn.requireUserId(
                                supabase(alice.toString(), USER, MEMBER, MFA_MET),
                                HubRouteGroup.FINANCE))
                .isEqualTo(alice);
        assertThat(
                        financeOn.requireUserId(
                                supabase(alice.toString(), USER, MFA, MEMBER, MFA_MET),
                                HubRouteGroup.FINANCE))
                .isEqualTo(alice);
    }

    // The rule's authority is granted only by the admission filter on Finance routes, so an aal2
    // token without it (e.g. a routing mistake that skipped the filter's check) is still denied.
    @Test
    void financeFlagOn_withoutTheFiltersMfaVerdict_isDenied_evenWithAal2() {
        assertDenied(
                financeOn, supabase(alice.toString(), USER, MFA, MEMBER), HubRouteGroup.FINANCE);
        assertDenied(financeOn, supabase(alice.toString(), USER, MEMBER), HubRouteGroup.FINANCE);
    }

    @Test
    void financeFlagOn_notAMember_orLegacy_orNoCaller_isDenied() {
        assertDenied(
                financeOn, supabase(alice.toString(), USER, MFA, MFA_MET), HubRouteGroup.FINANCE);
        assertDenied(financeOn, legacy(alice), HubRouteGroup.FINANCE);
        assertDenied(financeOn, null, HubRouteGroup.FINANCE);
    }

    @Test
    void financeFlagOn_leavesSessionAndInboxRulesUnchanged() {
        Authentication aal1 = supabase(alice.toString(), USER, MEMBER, MFA_MET);
        assertThat(financeOn.requireUserId(aal1, HubRouteGroup.SESSION)).isEqualTo(alice);
        assertDenied(financeOn, aal1, HubRouteGroup.INBOX); // MFA_MET is not aal2
    }

    @Test
    void financeFlagWithoutThePilot_refusesToStart() {
        assertThatThrownBy(() -> new HubCurrentUser(properties(false, true)))
                .isInstanceOf(IllegalStateException.class);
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

    private static HubSupabaseAuthProperties properties(boolean enabled, boolean finance) {
        return new HubSupabaseAuthProperties(
                enabled,
                "https://example-ref.supabase.co",
                "sb_publishable_synthetic_test_only",
                "authenticated",
                Duration.ofSeconds(3),
                finance);
    }
}
