package com.henheang.financeapi.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.henheang.financeapi.payload.lookup.CategoryRequest;
import com.henheang.financeapi.payload.lookup.PaymentMethodRequest;
import com.henheang.financeapi.payload.transaction.TransactionRequest;
import com.henheang.financeapi.service.FinanceCategoryService;
import com.henheang.financeapi.service.FinancePaymentMethodService;
import com.henheang.financeapi.service.FinanceTransactionService;
import com.henheang.hubapi.HubApiApplication;
import com.henheang.hubapi.repository.AppUserRepository;
import com.henheang.securityapi.exception.ResourceNotFoundException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * SEC-06 Phase B at the service layer: Finance owners are {@code app_users} rows, written by the
 * create services through {@link AppUserRepository#ensure} in the create's own transaction. Not
 * {@code @Transactional}: every call commits or rolls back for real, which is what this checks.
 * Owners here are random UUIDs with no security-api {@code users} row, as a Supabase-only member
 * has. Synthetic data only; each owner's {@code app_users} row is deleted afterwards, cascading to
 * their Finance rows.
 */
@SpringBootTest(classes = HubApiApplication.class)
class FinanceOwnerAnchorIntegrationTest {

    @Autowired private FinanceCategoryService categoryService;
    @Autowired private FinancePaymentMethodService paymentMethodService;
    @Autowired private FinanceTransactionService transactionService;
    @Autowired private AppUserRepository appUserRepository;
    @Autowired private TransactionTemplate transactionTemplate;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private ObjectMapper objectMapper;

    private final List<UUID> owners = new ArrayList<>();

    @AfterEach
    void deleteOwners() {
        owners.forEach(id -> jdbc.update("DELETE FROM app_users WHERE id = ?", id));
    }

    private UUID supabaseOnlyOwner() {
        UUID id = UUID.randomUUID();
        owners.add(id);
        return id;
    }

    @Test
    void aSupabaseOnlyOwner_createsAllThree_andGetsOneAnchorRow_withNoUsersRow() throws Exception {
        UUID carol = supabaseOnlyOwner();

        UUID category = categoryService.create(carol, category("Test Food")).id();
        UUID card = paymentMethodService.create(carol, paymentMethod("Test Card")).id();
        transactionService.create(carol, transaction(category, card));

        assertThat(count("SELECT count(*) FROM app_users WHERE id = ?", carol)).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM users WHERE id = ?", carol)).isZero();
        assertThat(count("SELECT count(*) FROM finance_categories WHERE user_id = ?", carol))
                .isEqualTo(1);
        assertThat(count("SELECT count(*) FROM finance_payment_methods WHERE user_id = ?", carol))
                .isEqualTo(1);
        assertThat(count("SELECT count(*) FROM finance_transactions WHERE user_id = ?", carol))
                .isEqualTo(1);
    }

    @Test
    void repeatedEnsureCalls_keepOneRow_andItsFirstTimestamp() throws Exception {
        UUID carol = supabaseOnlyOwner();
        categoryService.create(carol, category("Test A"));
        Object created =
                jdbc.queryForObject(
                        "SELECT created_at FROM app_users WHERE id = ?", Object.class, carol);

        // ensure() is @Modifying, so it needs a transaction, like the services give it.
        for (int i = 0; i < 3; i++) {
            Integer inserted = transactionTemplate.execute(s -> appUserRepository.ensure(carol));
            assertThat(inserted).isZero();
        }
        categoryService.create(carol, category("Test B"));
        paymentMethodService.create(carol, paymentMethod("Test Card"));

        assertThat(count("SELECT count(*) FROM app_users WHERE id = ?", carol)).isEqualTo(1);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT created_at FROM app_users WHERE id = ?",
                                Object.class,
                                carol))
                .isEqualTo(created);
    }

    // ensure() runs first, in the create's transaction. When the create is then
    // refused (another owner's category: 404), the anchor row rolls back with it.
    @Test
    void aRefusedFirstCreate_rollsBackItsAnchorRow() throws Exception {
        UUID bob = supabaseOnlyOwner();
        UUID bobsCategory = categoryService.create(bob, category("Test Food")).id();
        UUID dave = supabaseOnlyOwner();

        assertThatThrownBy(() -> transactionService.create(dave, transaction(bobsCategory, null)))
                .isInstanceOf(ResourceNotFoundException.class);
        assertThat(count("SELECT count(*) FROM app_users WHERE id = ?", dave)).isZero();
        assertThat(count("SELECT count(*) FROM finance_transactions WHERE user_id = ?", dave))
                .isZero();

        // The same when the database refuses the INSERT itself, after ensure()
        // ran: a name over VARCHAR(40). (The controller's @Size would stop it
        // first; called on the service directly, only the column does.)
        UUID erin = supabaseOnlyOwner();
        assertThatThrownBy(() -> categoryService.create(erin, category("x".repeat(41))))
                .isInstanceOf(RuntimeException.class);
        assertThat(count("SELECT count(*) FROM app_users WHERE id = ?", erin)).isZero();
    }

    private long count(String sql, UUID id) {
        Long n = jdbc.queryForObject(sql, Long.class, id);
        return n == null ? 0 : n;
    }

    private CategoryRequest category(String name) throws Exception {
        return objectMapper.readValue(
                "{\"name\":\"" + name + "\",\"type\":\"expense\"}", CategoryRequest.class);
    }

    private PaymentMethodRequest paymentMethod(String name) throws Exception {
        return objectMapper.readValue("{\"name\":\"" + name + "\"}", PaymentMethodRequest.class);
    }

    private TransactionRequest transaction(UUID categoryId, UUID paymentMethodId) throws Exception {
        StringBuilder json =
                new StringBuilder(
                        "{\"date\":\"2026-11-10\",\"type\":\"expense\","
                                + "\"description\":\"Synthetic expense\",\"amountKrw\":1000");
        if (categoryId != null) {
            json.append(",\"categoryId\":\"").append(categoryId).append('"');
        }
        if (paymentMethodId != null) {
            json.append(",\"paymentMethodId\":\"").append(paymentMethodId).append('"');
        }
        return objectMapper.readValue(json.append('}').toString(), TransactionRequest.class);
    }
}
