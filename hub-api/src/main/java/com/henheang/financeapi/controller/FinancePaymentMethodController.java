package com.henheang.financeapi.controller;

import com.henheang.financeapi.payload.IdResponse;
import com.henheang.financeapi.payload.lookup.PaymentMethodPatchRequest;
import com.henheang.financeapi.payload.lookup.PaymentMethodRequest;
import com.henheang.financeapi.service.FinancePaymentMethodService;
import com.henheang.hubapi.security.HubCurrentUser;
import com.henheang.hubapi.security.HubRouteGroup;
import com.henheang.securityapi.controller.BaseController;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

// Same paths and payloads as Luyra's app/api/finance/payment-methods routes
// (docs/finance/API-CONTRACT.md #5-8).
@RestController
@RequestMapping("/api/finance/payment-methods")
@RequiredArgsConstructor
@Tag(name = "Finance payment methods", description = "Payment-method labels (from Luyra)")
public class FinancePaymentMethodController extends BaseController {

    private final FinancePaymentMethodService paymentMethodService;
    private final HubCurrentUser currentUser;

    @Operation(summary = "List payment methods", description = "The caller's, by name.")
    @GetMapping
    public Object list(Authentication caller) {
        return ok(paymentMethodService.list(userId(caller)));
    }

    @Operation(
            summary = "Create a payment method",
            description = "A name the caller already uses (ignoring case) answers 409.")
    @PostMapping
    public Object create(Authentication caller, @Valid @RequestBody PaymentMethodRequest request) {
        return ok(paymentMethodService.create(userId(caller), request));
    }

    @Operation(
            summary = "Update a payment method",
            description =
                    "Partial update with at least one field; an explicit null icon clears it.")
    @PatchMapping("/{id}")
    public Object update(
            Authentication caller,
            @PathVariable UUID id,
            @Valid @RequestBody PaymentMethodPatchRequest request) {
        return ok(paymentMethodService.update(userId(caller), id, request));
    }

    @DeleteMapping("/{id}")
    public Object delete(Authentication caller, @PathVariable UUID id) {
        paymentMethodService.delete(userId(caller), id);
        return ok(new IdResponse(id));
    }

    // The caller's id: security-api's JWT, or a Supabase session once Finance is on the
    // Auth V2 chain (HubRouteGroup.FINANCE) - one kind per configuration, never both.
    private UUID userId(Authentication caller) {
        return currentUser.requireUserId(caller, HubRouteGroup.FINANCE);
    }
}
