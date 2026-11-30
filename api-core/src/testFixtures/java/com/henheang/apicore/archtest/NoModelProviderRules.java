package com.henheang.apicore.archtest;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaMethodCall;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.lang.ArchRule;
import java.net.URL;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * SEC-01A guard: keeps the Spring side free of API-powered AI (owner decision MIN-04 - no model API
 * keys, no paid inference). As of 2026-11-30 no module calls a model provider; these rules make
 * adding one a failing build instead of a silent change.
 *
 * <ol>
 *   <li>{@link #assertAbsentFromClasspath}: no model-provider SDK is on the classpath at all. A
 *       Spring AI starter auto-configures a model client without any of our code naming it, so a
 *       dependency check on our classes alone would miss it.
 *   <li>{@link #noDependencyOnModelProviders}: no class depends on a provider SDK package.
 *   <li>{@link #outboundCallsOnlyFrom}: only reviewed classes open an outbound network client
 *       (JDK/Spring/Apache/OkHttp/Google HTTP clients, Nimbus remote key fetchers, {@code
 *       URL.openConnection}/{@code openStream}). This also catches a hand-written call to a
 *       provider's REST API, which needs no SDK.
 * </ol>
 *
 * <p>Known limitations: structural checks, not proof. Reflection, a client hidden inside another
 * library, and non-HTTP channels (SMTP via {@code JavaMailSender}) aren't seen. The provider list
 * is the well-known SDKs, not every possible one; rule 3 is the backstop for the rest.
 */
public final class NoModelProviderRules {

    /** Root packages of model-provider SDKs and AI frameworks (subpackages included). */
    public static final List<String> MODEL_PROVIDER_PACKAGES =
            List.of(
                    "org.springframework.ai",
                    "com.openai",
                    "com.theokanning.openai",
                    "com.anthropic",
                    "com.google.genai",
                    "com.google.cloud.vertexai",
                    "com.google.cloud.aiplatform",
                    "dev.langchain4j",
                    "io.github.ollama4j",
                    "software.amazon.awssdk.services.bedrock",
                    "software.amazon.awssdk.services.bedrockruntime",
                    "com.azure.ai",
                    "com.cohere",
                    "ai.djl");

    /** Package prefixes whose types open outbound network connections. */
    private static final List<String> OUTBOUND_PACKAGE_PREFIXES =
            List.of(
                    "java.net.http.",
                    "org.springframework.web.client.",
                    "org.springframework.web.reactive.function.client.",
                    "okhttp3.",
                    "org.apache.hc.client5.",
                    "org.apache.http.",
                    "com.google.api.client.http.");

    /** Individual types that fetch over the network. */
    private static final Set<String> OUTBOUND_TYPES =
            Set.of(
                    "java.net.HttpURLConnection",
                    "javax.net.ssl.HttpsURLConnection",
                    "java.net.Socket",
                    "com.nimbusds.jose.util.ResourceRetriever",
                    "com.nimbusds.jose.util.DefaultResourceRetriever",
                    "com.nimbusds.jose.jwk.source.JWKSourceBuilder",
                    "com.nimbusds.jose.jwk.source.RemoteJWKSet");

    private static final Set<String> URL_FETCH_METHODS = Set.of("openConnection", "openStream");

    private NoModelProviderRules() {}

    /**
     * Fails listing every class found in {@code packages} (or their subpackages) anywhere on the
     * current classpath, JARs included.
     */
    public static void assertAbsentFromClasspath(List<String> packages) {
        JavaClasses found = new ClassFileImporter().importPackages(packages);
        if (!found.isEmpty()) {
            Set<String> names = new TreeSet<>();
            found.forEach(type -> names.add(type.getName()));
            throw new AssertionError(
                    "Model-provider SDK classes are on the classpath (MIN-04: no API-powered AI): "
                            + names);
        }
    }

    /** No class depends on any of {@code providerPackages} (or their subpackages). */
    public static ArchRule noDependencyOnModelProviders(List<String> providerPackages) {
        String[] patterns = providerPackages.stream().map(p -> p + "..").toArray(String[]::new);
        return noClasses()
                .should()
                .dependOnClassesThat()
                .resideInAnyPackage(patterns)
                .because("MIN-04: no API-powered AI, no model API keys, no paid inference");
    }

    /**
     * Only the classes named in {@code allowedClassNames} (fully qualified; their nested and lambda
     * classes included) may open an outbound network client.
     */
    public static ArchRule outboundCallsOnlyFrom(Set<String> allowedClassNames) {
        DescribedPredicate<JavaClass> allowed =
                DescribedPredicate.describe(
                        "on the reviewed outbound allowlist",
                        type ->
                                allowedClassNames.contains(type.getName())
                                        || allowedClassNames.stream()
                                                .anyMatch(n -> type.getName().startsWith(n + "$")));
        DescribedPredicate<JavaClass> outboundClient =
                DescribedPredicate.describe(
                        "an outbound network client",
                        type ->
                                OUTBOUND_TYPES.contains(type.getName())
                                        || OUTBOUND_PACKAGE_PREFIXES.stream()
                                                .anyMatch(p -> type.getName().startsWith(p)));
        DescribedPredicate<JavaMethodCall> urlFetch =
                DescribedPredicate.describe(
                        "URL.openConnection / URL.openStream",
                        call ->
                                call.getTargetOwner().isEquivalentTo(URL.class)
                                        && URL_FETCH_METHODS.contains(call.getName()));
        return noClasses()
                .that(DescribedPredicate.not(allowed))
                .should()
                .dependOnClassesThat(outboundClient)
                .orShould()
                .callMethodWhere(urlFetch)
                .because(
                        "every outbound call is reviewed (SEC-01A: a model provider can be called"
                                + " over plain HTTP without any SDK)");
    }
}
