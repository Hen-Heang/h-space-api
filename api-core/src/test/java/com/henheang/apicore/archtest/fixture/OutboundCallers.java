package com.henheang.apicore.archtest.fixture;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;

/** Fixtures for the outbound-call rule in {@code NoModelProviderRulesTest}. Never executed. */
public final class OutboundCallers {

    private OutboundCallers() {}

    /** Opens an HTTP client and is not on any allowlist. */
    public static class RogueHttpCaller {
        public HttpClient client() {
            return HttpClient.newHttpClient();
        }
    }

    /** Same code, but the test puts it on the allowlist. */
    public static class AllowedHttpCaller {
        public HttpClient client() {
            return HttpClient.newHttpClient();
        }
    }

    /** Reaches the network through {@code URL.openStream}, no client type involved. */
    public static class UrlStreamCaller {
        public InputStream fetch(String url) throws IOException {
            return URI.create(url).toURL().openStream();
        }
    }

    /** Makes no outbound call. */
    public static class PlainService {
        public String echo(String value) {
            return value;
        }
    }
}
