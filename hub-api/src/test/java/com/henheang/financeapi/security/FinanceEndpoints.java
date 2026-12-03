package com.henheang.financeapi.security;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** Every Finance endpoint, as a fresh request each time, for the auth-path tests (SEC-06). */
final class FinanceEndpoints {

    /** How many endpoints {@link #every()} returns: all four Finance controllers. */
    static final int COUNT = 15;

    private FinanceEndpoints() {}

    /**
     * Ids are random: a denial must come before any lookup, and a caller who gets through finds
     * nothing (404) rather than changing anything.
     */
    static List<Supplier<MockHttpServletRequestBuilder>> every() {
        String id = UUID.randomUUID().toString();
        return List.of(
                () -> get("/api/finance/categories"),
                () ->
                        json(
                                post("/api/finance/categories"),
                                Map.of("name", "Test", "type", "expense")),
                () -> json(patch("/api/finance/categories/" + id), Map.of("name", "Test")),
                () -> delete("/api/finance/categories/" + id),
                () -> get("/api/finance/payment-methods"),
                () -> json(post("/api/finance/payment-methods"), Map.of("name", "Test")),
                () -> json(patch("/api/finance/payment-methods/" + id), Map.of("name", "Test")),
                () -> delete("/api/finance/payment-methods/" + id),
                () -> get("/api/finance/transactions?start=2026-11-01&end=2026-12-01"),
                () -> json(post("/api/finance/transactions"), krw("2026-11-10", 1_000, null)),
                () ->
                        json(
                                patch("/api/finance/transactions/" + id),
                                krw("2026-11-10", 1_000, null)),
                () -> delete("/api/finance/transactions/" + id),
                () ->
                        json(
                                post("/api/finance/transactions/bulk"),
                                Map.of("action", "delete", "ids", List.of(id))),
                () -> get("/api/finance/transactions/suggestions?q=Te"),
                () -> get("/api/finance/analytics/categories?month=2026-11"));
    }

    static Map<String, Object> krw(String date, long amount, String categoryId) {
        Map<String, Object> body = new HashMap<>();
        body.put("date", date);
        body.put("type", "expense");
        body.put("description", "Synthetic expense");
        body.put("amountKrw", amount);
        if (categoryId != null) {
            body.put("categoryId", categoryId);
        }
        return body;
    }

    static MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder request, Object body) {
        try {
            return request.contentType(MediaType.APPLICATION_JSON)
                    .content(new ObjectMapper().writeValueAsString(body));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
