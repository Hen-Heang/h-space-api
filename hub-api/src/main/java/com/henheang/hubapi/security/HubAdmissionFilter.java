package com.henheang.hubapi.security;

import com.henheang.supabaseauth.SupabaseAuthenticationConverter;
import com.henheang.supabaseauth.SupabaseSession;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.NonNull;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.OrRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Second gate of the pilot chain, after the bearer token was verified: is this Supabase user an
 * admitted H-Space member <em>right now</em>? Runs on every request (no positive cache, H13).
 *
 * <ul>
 *   <li>approved: adds {@link HubAuthorities#MEMBER} and continues;
 *   <li>no row / suspended: 403 here, before any controller, profile or database write;
 *   <li>authority unavailable: 503 - never "admitted by default".
 * </ul>
 *
 * For a member on a route whose group needs "aal2 if enrolled" ({@link
 * HubRouteGroup.Assurance#AAL2_IF_ENROLLED}), it then settles that rule and adds {@link
 * HubAuthorities#MFA_REQUIREMENT_MET} when it holds: at once for an {@code aal2} token, otherwise
 * by asking Supabase ({@link MfaRequirementClient}). "Not met" adds nothing, so the authorization
 * rules answer 403 with the MFA message; no answer is a 503. A non-member is never asked about.
 *
 * <p>A request without a verified Supabase user (no token, or a token whose {@code sub} isn't a
 * UUID) isn't looked up at all; the authorization rules answer it with 401 / 403. Not a bean on
 * purpose: a {@code @Component} filter would also be registered for every request in the servlet
 * container.
 */
public class HubAdmissionFilter extends OncePerRequestFilter {

    private final AdmissionClient admissionClient;
    private final MfaRequirementClient mfaRequirementClient;
    private final RequestMatcher enrollmentCheckedRoutes;
    private final PilotErrorWriter errors;

    /**
     * @param ownedGroups the groups the chain owns; those with {@link
     *     HubRouteGroup.Assurance#AAL2_IF_ENROLLED} get the enrollment check
     */
    public HubAdmissionFilter(
            AdmissionClient admissionClient,
            MfaRequirementClient mfaRequirementClient,
            List<HubRouteGroup> ownedGroups,
            PilotErrorWriter errors) {
        this.admissionClient = admissionClient;
        this.mfaRequirementClient = mfaRequirementClient;
        this.enrollmentCheckedRoutes = enrollmentCheckedRoutes(ownedGroups);
        this.errors = errors;
    }

    private static RequestMatcher enrollmentCheckedRoutes(List<HubRouteGroup> ownedGroups) {
        List<RequestMatcher> matchers =
                ownedGroups.stream()
                        .filter(g -> g.assurance() == HubRouteGroup.Assurance.AAL2_IF_ENROLLED)
                        .flatMap(g -> Arrays.stream(g.paths()))
                        .map(
                                p ->
                                        (RequestMatcher)
                                                PathPatternRequestMatcher.withDefaults().matcher(p))
                        .toList();
        return matchers.isEmpty() ? request -> false : new OrRequestMatcher(matchers);
    }

    @Override
    protected void doFilterInternal(
            @NonNull HttpServletRequest request,
            @NonNull HttpServletResponse response,
            @NonNull FilterChain filterChain)
            throws ServletException, IOException {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (!(auth instanceof JwtAuthenticationToken token)
                || !hasAuthority(token, SupabaseAuthenticationConverter.USER)) {
            filterChain.doFilter(request, response);
            return;
        }
        UUID userId = SupabaseSession.userId(token.getToken());
        String bearer = token.getToken().getTokenValue();
        switch (admissionClient.check(userId, bearer)) {
            case APPROVED -> {
                List<GrantedAuthority> authorities = new ArrayList<>(token.getAuthorities());
                authorities.add(new SimpleGrantedAuthority(HubAuthorities.MEMBER));
                if (enrollmentCheckedRoutes.matches(request)) {
                    boolean aal2 = hasAuthority(token, SupabaseAuthenticationConverter.MFA);
                    switch (aal2
                            ? MfaRequirementClient.MfaRequirement.MET
                            : mfaRequirementClient.requirementFor(bearer)) {
                        case MET ->
                                authorities.add(
                                        new SimpleGrantedAuthority(
                                                HubAuthorities.MFA_REQUIREMENT_MET));
                        case NOT_MET -> {
                            // nothing: the rules answer 403 with the MFA message
                        }
                        case UNAVAILABLE -> {
                            errors.unavailable(response);
                            return;
                        }
                    }
                }
                JwtAuthenticationToken member =
                        new JwtAuthenticationToken(token.getToken(), authorities, token.getName());
                SecurityContext context = SecurityContextHolder.createEmptyContext();
                context.setAuthentication(member);
                SecurityContextHolder.setContext(context);
                filterChain.doFilter(request, response);
            }
            case DENIED -> errors.notAdmitted(response);
            case UNAVAILABLE -> errors.unavailable(response);
        }
    }

    private static boolean hasAuthority(Authentication auth, String authority) {
        return auth.getAuthorities().stream().anyMatch(a -> authority.equals(a.getAuthority()));
    }
}
