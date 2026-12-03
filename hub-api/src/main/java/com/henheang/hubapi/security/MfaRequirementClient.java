package com.henheang.hubapi.security;

/**
 * Asks Supabase whether a verified session meets "aal2 if the account has a verified authenticator"
 * - the same rule as the web app's Finance gate and the RLS policy {@code
 * kori_require_mfa_when_enrolled}, answered by the same database function. Asked on every request
 * that needs it (no cache), so a newly added authenticator applies at once.
 */
public interface MfaRequirementClient {

    enum MfaRequirement {
        /** The session is {@code aal2}, or the account has no verified authenticator. */
        MET,
        /** The account has a verified authenticator and the session is only {@code aal1}. */
        NOT_MET,
        /** No usable answer (timeout, error, malformed reply): fail closed, 503. */
        UNAVAILABLE
    }

    /**
     * @param bearerToken the caller's own verified access token; the function evaluates the caller
     *     that token names ({@code auth.uid()}, {@code auth.jwt()}) and nobody else
     */
    MfaRequirement requirementFor(String bearerToken);
}
