package com.henheang.apicore.archtest.fixture;

import com.henheang.apicore.archtest.fixture.providersdk.StandInModelClient;

/** Violates the model-provider rule: calls the stand-in provider SDK. */
public class ProviderCaller {

    public String ask(String prompt) {
        return new StandInModelClient().complete(prompt);
    }
}
