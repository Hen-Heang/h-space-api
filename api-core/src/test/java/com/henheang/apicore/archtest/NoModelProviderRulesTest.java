package com.henheang.apicore.archtest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.henheang.apicore.archtest.fixture.OutboundCallers.AllowedHttpCaller;
import com.henheang.apicore.archtest.fixture.OutboundCallers.PlainService;
import com.henheang.apicore.archtest.fixture.OutboundCallers.RogueHttpCaller;
import com.henheang.apicore.archtest.fixture.OutboundCallers.UrlStreamCaller;
import com.henheang.apicore.archtest.fixture.ProviderCaller;
import com.henheang.apicore.archtest.fixture.providersdk.StandInModelClient;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Tests the SEC-01A guard itself: a rule that silently stopped matching would let every module's
 * architecture test pass forever. Each rule must pass on clean fixtures and fail, naming the
 * offender, on violating ones. Real provider SDKs can't be on this classpath, so a fixture package
 * stands in for one.
 */
class NoModelProviderRulesTest {

    private static final String STAND_IN_SDK = "com.henheang.apicore.archtest.fixture.providersdk";

    private static JavaClasses importing(Class<?>... types) {
        return new ClassFileImporter().importClasses(types);
    }

    // ---- rule 1: no code depends on a model-provider SDK ----------------------------------

    @Test
    void providerDependency_isReported_withTheCaller() {
        JavaClasses classes = importing(ProviderCaller.class, StandInModelClient.class);

        assertThatThrownBy(
                        () ->
                                NoModelProviderRules.noDependencyOnModelProviders(
                                                List.of(STAND_IN_SDK))
                                        .check(classes))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining(ProviderCaller.class.getName());
    }

    @Test
    void codeWithoutProviderDependency_passes() {
        JavaClasses classes = importing(PlainService.class, StandInModelClient.class);

        assertThatCode(
                        () ->
                                NoModelProviderRules.noDependencyOnModelProviders(
                                                List.of(STAND_IN_SDK))
                                        .check(classes))
                .doesNotThrowAnyException();
    }

    @Test
    void productionProviderList_coversTheKnownSdks() {
        assertThat(NoModelProviderRules.MODEL_PROVIDER_PACKAGES)
                .contains(
                        "org.springframework.ai",
                        "com.openai",
                        "com.anthropic",
                        "com.google.genai",
                        "dev.langchain4j");
    }

    // ---- rule 2: no provider SDK is even on the classpath ---------------------------------
    // (A Spring AI starter auto-configures a model client without any of our code naming it,
    // so rule 1 alone can't see it.)

    @Test
    void packagePresentOnTheClasspath_isReported() {
        assertThatThrownBy(
                        () -> NoModelProviderRules.assertAbsentFromClasspath(List.of(STAND_IN_SDK)))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining(StandInModelClient.class.getName());
    }

    // Positive control: a package that lives only inside a dependency JAR is found too, so an
    // SDK arriving as a JAR can't slip past the directory-based lookup.
    @Test
    void packageInsideAJar_isReported() {
        assertThatThrownBy(
                        () ->
                                NoModelProviderRules.assertAbsentFromClasspath(
                                        List.of("com.tngtech.archunit.lang")))
                .isInstanceOf(AssertionError.class);
    }

    @Test
    void realProviderPackages_areAbsentFromApiCore() {
        assertThatCode(
                        () ->
                                NoModelProviderRules.assertAbsentFromClasspath(
                                        NoModelProviderRules.MODEL_PROVIDER_PACKAGES))
                .doesNotThrowAnyException();
    }

    // ---- rule 3: outbound network calls only from reviewed classes ------------------------

    @Test
    void outboundClient_outsideTheAllowlist_isReported_allowlistedOneIsNot() {
        JavaClasses classes = importing(RogueHttpCaller.class, AllowedHttpCaller.class);

        assertThatThrownBy(
                        () ->
                                NoModelProviderRules.outboundCallsOnlyFrom(
                                                Set.of(AllowedHttpCaller.class.getName()))
                                        .check(classes))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining(RogueHttpCaller.class.getName())
                .hasMessageNotContaining(AllowedHttpCaller.class.getName());
    }

    @Test
    void urlOpenStream_outsideTheAllowlist_isReported() {
        JavaClasses classes = importing(UrlStreamCaller.class);

        assertThatThrownBy(
                        () -> NoModelProviderRules.outboundCallsOnlyFrom(Set.of()).check(classes))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining(UrlStreamCaller.class.getName());
    }

    @Test
    void noOutboundCall_orAnAllowlistedOne_passes() {
        JavaClasses classes = importing(PlainService.class, AllowedHttpCaller.class);

        assertThatCode(
                        () ->
                                NoModelProviderRules.outboundCallsOnlyFrom(
                                                Set.of(AllowedHttpCaller.class.getName()))
                                        .check(classes))
                .doesNotThrowAnyException();
    }
}
