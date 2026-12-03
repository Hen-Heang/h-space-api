package com.henheang.hubapi;

import com.henheang.apicore.archtest.NoModelProviderRules;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * SEC-01A guard for the deployed app (MIN-04: no API-powered AI, no model keys, no paid inference).
 * Imports every production class hub-api runs - its own, plus embedded security-api, api-core and
 * supabase-auth - see {@link NoModelProviderRules}.
 *
 * <p>The outbound allowlist is the reviewed set of classes that talk to the network today. Adding
 * one is a security decision: say in a comment what it calls and why it is not a model provider.
 */
class NoModelProviderArchTest {

    private static final JavaClasses PRODUCTION =
            new ClassFileImporter()
                    .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                    .importPackages("com.henheang");

    private static final Set<String> OUTBOUND_ALLOWED =
            Set.of(
                    // Auth V2 pilot admission: GET <supabase>/rest/v1/kori_app_access, and the
                    // Finance MFA rule: POST <supabase>/rest/v1/rpc/kori_mfa_requirement_met,
                    // both with the caller's own token (off unless HUB_SUPABASE_AUTH_ENABLED=true).
                    "com.henheang.hubapi.security.SupabaseDataApiAdmissionClient",
                    // Supabase's published signing keys (JWKS), public keys only.
                    "com.henheang.supabaseauth.SupabaseJwtDecoders",
                    // Legacy Google ID-token sign-in: Google's public certificates.
                    "com.henheang.securityapi.security.oauth.GoogleTokenVerifier",
                    // Temporary Supabase bridge admin API; inert (503) without its secrets.
                    // Goes with the bridge in SEC-08.
                    "com.henheang.securityapi.security.supabase.SupabaseAdminClient");

    @Test
    void noModelProviderSdk_onTheClasspath() {
        NoModelProviderRules.assertAbsentFromClasspath(
                NoModelProviderRules.MODEL_PROVIDER_PACKAGES);
    }

    @Test
    void noCodeDependsOnAModelProvider() {
        NoModelProviderRules.noDependencyOnModelProviders(
                        NoModelProviderRules.MODEL_PROVIDER_PACKAGES)
                .check(PRODUCTION);
    }

    @Test
    void outboundNetworkCalls_onlyFromReviewedClasses() {
        NoModelProviderRules.outboundCallsOnlyFrom(OUTBOUND_ALLOWED).check(PRODUCTION);
    }
}
