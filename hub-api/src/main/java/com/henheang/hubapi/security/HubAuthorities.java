package com.henheang.hubapi.security;

/** Authorities the Auth V2 pilot chain grants, on top of supabase-auth's USER / MFA. */
public final class HubAuthorities {

    /**
     * The verified Supabase user has a current {@code approved} H-Space admission row - checked on
     * this request, never cached. A valid token alone (e.g. an Orbit-only user of the shared
     * project) does not get it.
     */
    public static final String MEMBER = "HSPACE_MEMBER";

    /**
     * This session meets "aal2 if the account has a verified authenticator": the token is {@code
     * aal2}, or Supabase answered {@code kori_mfa_requirement_met()} = true for it on this request.
     * Granted only by {@link HubAdmissionFilter}, only to a member, only on a route whose group
     * needs it, never cached.
     */
    public static final String MFA_REQUIREMENT_MET = "HSPACE_MFA_REQUIREMENT_MET";

    private HubAuthorities() {}
}
