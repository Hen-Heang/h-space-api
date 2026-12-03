package com.henheang.hubapi.security;

import com.henheang.hubapi.config.HubSupabaseAuthProperties;
import com.henheang.securityapi.security.UserPrincipal;
import com.henheang.supabaseauth.SupabaseAuthenticationConverter;
import com.henheang.supabaseauth.SupabaseSession;
import java.util.UUID;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;

/**
 * The one current-user resolver for routes the Auth V2 chain can own ({@link HubRouteGroup}): the
 * verified caller's user id, or {@link AccessDeniedException} (403). Exactly one kind of caller is
 * accepted, decided by configuration - never "try one, then the other":
 *
 * <ul>
 *   <li>pilot off (default): security-api's {@link UserPrincipal}, as before;
 *   <li>pilot on: a Supabase token that passed the chain - an admitted member ({@link
 *       HubAuthorities#MEMBER}) with the group's assurance ({@code aal2} where {@link
 *       HubRouteGroup#requiresMfa()}). The chain already enforces both; checking them again here
 *       keeps a future routing mistake from turning into access.
 * </ul>
 *
 * The id never comes from a body, path or query parameter, and services scope every query by it. A
 * missing token, a failed admission read (503) and a bad token (401) are answered by the chain
 * before a controller runs; reaching here without a valid caller is a 403, never a 500.
 */
@Component
@EnableConfigurationProperties(HubSupabaseAuthProperties.class)
public class HubCurrentUser {

    private final boolean supabasePilot;

    public HubCurrentUser(HubSupabaseAuthProperties properties) {
        this.supabasePilot = properties.enabled();
    }

    public UUID requireUserId(Authentication authentication, HubRouteGroup group) {
        if (supabasePilot) {
            if (authentication instanceof JwtAuthenticationToken token
                    && has(token, HubAuthorities.MEMBER)
                    && (!group.requiresMfa() || has(token, SupabaseAuthenticationConverter.MFA))) {
                return SupabaseSession.tryUserId(token.getToken())
                        .orElseThrow(() -> new AccessDeniedException("No verified user id"));
            }
            throw new AccessDeniedException(
                    "Not an admitted H-Space member with the assurance this route needs");
        }
        if (authentication != null
                && authentication.getPrincipal() instanceof UserPrincipal principal) {
            return principal.getId();
        }
        throw new AccessDeniedException("Not a signed-in user");
    }

    private static boolean has(Authentication auth, String authority) {
        return auth.getAuthorities().stream().anyMatch(a -> authority.equals(a.getAuthority()));
    }
}
