package com.henheang.engineeringapi;

import com.henheang.apicore.archtest.NoModelProviderRules;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * SEC-01A guard for engineering-api (MIN-04: no API-powered AI) - see {@link NoModelProviderRules}.
 * Imports its own production classes plus api-core and supabase-auth. Adding to the outbound
 * allowlist is a security decision: say what the class calls and why.
 */
class NoModelProviderArchTest {

    private static final JavaClasses PRODUCTION =
            new ClassFileImporter()
                    .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                    .importPackages("com.henheang");

    private static final Set<String> OUTBOUND_ALLOWED =
            Set.of(
                    // Supabase's published signing keys (JWKS), public keys only.
                    "com.henheang.supabaseauth.SupabaseJwtDecoders");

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
