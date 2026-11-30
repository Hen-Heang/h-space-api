package com.henheang.apicore.archtest.fixture.providersdk;

/**
 * Stands in for a model-provider SDK in {@code NoModelProviderRulesTest}: the real provider
 * packages are (and must stay) absent from the classpath, so a test can't compile against them.
 */
public class StandInModelClient {

    public String complete(String prompt) {
        return prompt;
    }
}
