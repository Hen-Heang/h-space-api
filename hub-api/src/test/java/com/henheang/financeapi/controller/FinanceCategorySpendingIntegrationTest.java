package com.henheang.financeapi.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.henheang.financeapi.support.FinanceApiIntegrationTest;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

// GET /api/finance/analytics/categories against the real Flyway schema. All
// rows are synthetic and are created through the public API, as a user would.
class FinanceCategorySpendingIntegrationTest extends FinanceApiIntegrationTest {

    private static final String BASE = "/api/finance/analytics/categories";
    private static final String TRANSACTIONS = "/api/finance/transactions";
    private static final String CATEGORIES = "/api/finance/categories";

    private String category(String token, String name, String type) throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("name", name);
        body.put("type", type);
        body.put("icon", "🧪");
        body.put("color", "#336699");
        body.put("spendingClass", "essential");
        return okData(post(CATEGORIES), token, body).path("id").asText();
    }

    private void spend(String token, String date, long amountKrw, String categoryId)
            throws Exception {
        add(token, "expense", date, amountKrw, categoryId);
    }

    private void add(String token, String type, String date, long amountKrw, String categoryId)
            throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("date", date);
        body.put("type", type);
        body.put("description", "Synthetic " + type);
        body.put("amountKrw", amountKrw);
        if (categoryId != null) {
            body.put("categoryId", categoryId);
        }
        okData(post(TRANSACTIONS), token, body);
    }

    private JsonNode summary(String token, String month) throws Exception {
        return okData(get(BASE + "?month=" + month), token, null);
    }

    private static List<String> fieldNames(JsonNode node) {
        List<String> names = new ArrayList<>();
        for (Iterator<String> it = node.fieldNames(); it.hasNext(); ) {
            names.add(it.next());
        }
        return names;
    }

    // ---- authentication and validation ------------------------------------

    @Test
    void requiresAuthentication() throws Exception {
        mockMvc.perform(get(BASE + "?month=2026-11")).andExpect(status().isUnauthorized());
    }

    @ParameterizedTest
    @ValueSource(
            strings = {"", "2026-13", "2026-00", "2026-1", "26-11", "2026-11-01", "0000-01", "abc"})
    void rejectsMalformedMonth(String month) throws Exception {
        send(get(BASE + "?month=" + month), aliceToken, null).andExpect(status().isBadRequest());
    }

    @Test
    void monthIsRequired() throws Exception {
        send(get(BASE), aliceToken, null).andExpect(status().isBadRequest());
    }

    // ---- contract ------------------------------------------------------------

    @Test
    void returnsLuyraCategoryAmountShape() throws Exception {
        String food = category(aliceToken, "Test Food", "expense");
        spend(aliceToken, "2026-11-10", 12_000, food);

        JsonNode data = summary(aliceToken, "2026-11");

        assertThat(fieldNames(data)).containsExactly("month", "totalExpenseKrw", "categories");
        assertThat(data.path("month").asText()).isEqualTo("2026-11");
        JsonNode entry = data.path("categories").get(0);
        assertThat(fieldNames(entry))
                .containsExactly(
                        "categoryId",
                        "categoryName",
                        "categoryIcon",
                        "categoryColor",
                        "spendingClass",
                        "amountKrw");
        assertThat(entry.path("categoryId").asText()).isEqualTo(food);
        assertThat(entry.path("categoryName").asText()).isEqualTo("Test Food");
        assertThat(entry.path("categoryIcon").asText()).isEqualTo("🧪");
        assertThat(entry.path("categoryColor").asText()).isEqualTo("#336699");
        assertThat(entry.path("spendingClass").asText()).isEqualTo("essential");
    }

    @Test
    void moneyIsAPlainJsonNumber() throws Exception {
        String food = category(aliceToken, "Test Food", "expense");
        spend(aliceToken, "2026-11-10", 1_000_000, food);
        spend(aliceToken, "2026-11-11", 2_000_000, food);

        String json =
                send(get(BASE + "?month=2026-11"), aliceToken, null)
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse()
                        .getContentAsString();

        assertThat(json).contains("\"amountKrw\":3000000").contains("\"totalExpenseKrw\":3000000");
        assertThat(json).doesNotContain("E+").doesNotContain("\"3000000\"");
    }

    // ---- aggregation -------------------------------------------------------

    @Test
    void sumsExpensesPerCategoryLargestFirstWithUncategorizedBucket() throws Exception {
        String food = category(aliceToken, "Test Food", "expense");
        String rent = category(aliceToken, "Test Rent", "expense");
        String salary = category(aliceToken, "Test Salary", "income");
        spend(aliceToken, "2026-11-02", 10_000, food);
        spend(aliceToken, "2026-11-20", 5_500, food);
        spend(aliceToken, "2026-11-01", 500_000, rent);
        spend(aliceToken, "2026-11-15", 3_000, null);
        spend(aliceToken, "2026-11-16", 4_000, null);
        add(aliceToken, "income", "2026-11-25", 3_000_000, salary); // never counted

        JsonNode data = summary(aliceToken, "2026-11");
        JsonNode categories = data.path("categories");

        assertThat(categories).hasSize(3);
        assertThat(categories.get(0).path("categoryId").asText()).isEqualTo(rent);
        assertThat(categories.get(0).path("amountKrw").decimalValue())
                .isEqualByComparingTo("500000");
        assertThat(categories.get(1).path("categoryId").asText()).isEqualTo(food);
        assertThat(categories.get(1).path("amountKrw").decimalValue())
                .isEqualByComparingTo("15500");
        JsonNode uncategorized = categories.get(2);
        assertThat(uncategorized.path("categoryId").isNull()).isTrue();
        assertThat(uncategorized.path("categoryName").asText()).isEqualTo("Uncategorized");
        assertThat(uncategorized.path("categoryIcon").isNull()).isTrue();
        assertThat(uncategorized.path("categoryColor").isNull()).isTrue();
        assertThat(uncategorized.path("spendingClass").isNull()).isTrue();
        assertThat(uncategorized.path("amountKrw").decimalValue()).isEqualByComparingTo("7000");
        assertThat(data.path("totalExpenseKrw").decimalValue()).isEqualByComparingTo("522500");
    }

    @Test
    void tiesAreOrderedByName() throws Exception {
        String b = category(aliceToken, "Test B", "expense");
        String a = category(aliceToken, "Test A", "expense");
        spend(aliceToken, "2026-11-05", 7_000, b);
        spend(aliceToken, "2026-11-05", 7_000, a);

        JsonNode categories = summary(aliceToken, "2026-11").path("categories");

        assertThat(categories.get(0).path("categoryId").asText()).isEqualTo(a);
        assertThat(categories.get(1).path("categoryId").asText()).isEqualTo(b);
    }

    @Test
    void emptyMonthIsAnEmptyListAndZeroTotal() throws Exception {
        JsonNode data = summary(aliceToken, "2026-11");

        assertThat(data.path("categories").isArray()).isTrue();
        assertThat(data.path("categories")).isEmpty();
        assertThat(data.path("totalExpenseKrw").decimalValue()).isEqualByComparingTo("0");
    }

    // ---- month boundaries: [first day, first day of next month) -------------

    @Test
    void includesFirstAndLastDayOfTheMonthOnly() throws Exception {
        String food = category(aliceToken, "Test Food", "expense");
        spend(aliceToken, "2026-10-31", 1, food); // previous month
        spend(aliceToken, "2026-11-01", 10, food);
        spend(aliceToken, "2026-11-30", 100, food);
        spend(aliceToken, "2026-12-01", 1_000, food); // next month

        assertThat(summary(aliceToken, "2026-11").path("totalExpenseKrw").decimalValue())
                .isEqualByComparingTo("110");
    }

    @Test
    void decemberRollsOverIntoTheNextYear() throws Exception {
        String food = category(aliceToken, "Test Food", "expense");
        spend(aliceToken, "2026-12-31", 20, food);
        spend(aliceToken, "2027-01-01", 300, food);

        assertThat(summary(aliceToken, "2026-12").path("totalExpenseKrw").decimalValue())
                .isEqualByComparingTo("20");
        assertThat(summary(aliceToken, "2027-01").path("totalExpenseKrw").decimalValue())
                .isEqualByComparingTo("300");
    }

    @Test
    void leapDayBelongsToFebruary() throws Exception {
        String food = category(aliceToken, "Test Food", "expense");
        spend(aliceToken, "2028-02-29", 40, food);
        spend(aliceToken, "2028-03-01", 500, food);

        assertThat(summary(aliceToken, "2028-02").path("totalExpenseKrw").decimalValue())
                .isEqualByComparingTo("40");
    }

    @Test
    void acceptsTheLastSupportedMonth() throws Exception {
        assertThat(summary(aliceToken, "9999-12").path("categories")).isEmpty();
    }

    // ---- isolation -----------------------------------------------------------

    @Test
    void neverIncludesAnotherUsersTransactions() throws Exception {
        String alicesFood = category(aliceToken, "Test Food", "expense");
        String bobsFood = category(bobToken, "Test Food", "expense");
        spend(aliceToken, "2026-11-10", 12_345, alicesFood);
        spend(bobToken, "2026-11-10", 99_999, bobsFood);
        spend(bobToken, "2026-11-11", 88_888, null);

        JsonNode alice = summary(aliceToken, "2026-11");
        JsonNode bob = summary(bobToken, "2026-11");

        assertThat(alice.path("categories")).hasSize(1);
        assertThat(alice.path("categories").get(0).path("categoryId").asText())
                .isEqualTo(alicesFood);
        assertThat(alice.path("totalExpenseKrw").decimalValue()).isEqualByComparingTo("12345");
        assertThat(bob.path("totalExpenseKrw").decimalValue()).isEqualByComparingTo("188887");
        assertThat(bob.toString()).doesNotContain(alicesFood);
    }

    // ---- reconciliation with the ledger --------------------------------------

    @Test
    void totalEqualsTheExpensesTheTransactionListReturns() throws Exception {
        String food = category(aliceToken, "Test Food", "expense");
        String rent = category(aliceToken, "Test Rent", "expense");
        long[] amounts = {1_200, 3_400, 56_000, 7_800, 910_000};
        for (int i = 0; i < amounts.length; i++) {
            spend(aliceToken, "2026-11-" + (10 + i), amounts[i], i % 2 == 0 ? food : rent);
        }
        spend(aliceToken, "2026-11-20", 2_500, null);

        BigDecimal listed = BigDecimal.ZERO;
        int page = 0;
        boolean more = true;
        while (more) {
            JsonNode result =
                    okData(
                            get(
                                    TRANSACTIONS
                                            + "?start=2026-11-01&end=2026-12-01&type=expense&page="
                                            + page),
                            aliceToken,
                            null);
            for (JsonNode t : result.path("transactions")) {
                listed = listed.add(t.path("amountKrw").decimalValue());
            }
            more = result.path("hasMore").asBoolean();
            page++;
        }

        JsonNode data = summary(aliceToken, "2026-11");
        BigDecimal categorySum = BigDecimal.ZERO;
        for (JsonNode c : data.path("categories")) {
            categorySum = categorySum.add(c.path("amountKrw").decimalValue());
        }

        assertThat(listed).isEqualByComparingTo("980900");
        assertThat(data.path("totalExpenseKrw").decimalValue()).isEqualByComparingTo(listed);
        assertThat(categorySum).isEqualByComparingTo(listed);
    }
}
