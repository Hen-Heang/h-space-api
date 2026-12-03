package com.henheang.financeapi.controller;

import com.henheang.financeapi.payload.IdResponse;
import com.henheang.financeapi.payload.lookup.CategoryPatchRequest;
import com.henheang.financeapi.payload.lookup.CategoryRequest;
import com.henheang.financeapi.service.FinanceCategoryService;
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

// Same paths and payloads as Luyra's app/api/finance/categories routes
// (docs/finance/API-CONTRACT.md #1-4). The owner always comes from the JWT,
// never the request; another user's category answers 404.
@RestController
@RequestMapping("/api/finance/categories")
@RequiredArgsConstructor
@Tag(name = "Finance categories", description = "Transaction categories (from Luyra)")
public class FinanceCategoryController extends BaseController {

    private final FinanceCategoryService categoryService;
    private final HubCurrentUser currentUser;

    @Operation(summary = "List categories", description = "The caller's categories, by name.")
    @GetMapping
    public Object list(Authentication caller) {
        return ok(categoryService.list(userId(caller)));
    }

    @Operation(
            summary = "Create a category",
            description =
                    "type defaults to expense; icon, color and spendingClass to null. A name the"
                            + " caller already uses (ignoring case) answers 409.")
    @PostMapping
    public Object create(Authentication caller, @Valid @RequestBody CategoryRequest request) {
        return ok(categoryService.create(userId(caller), request));
    }

    @Operation(
            summary = "Update a category",
            description =
                    "Partial update with at least one field: omitted fields are unchanged, an"
                            + " explicit null clears icon, color or spendingClass.")
    @PatchMapping("/{id}")
    public Object update(
            Authentication caller,
            @PathVariable UUID id,
            @Valid @RequestBody CategoryPatchRequest request) {
        return ok(categoryService.update(userId(caller), id, request));
    }

    @DeleteMapping("/{id}")
    public Object delete(Authentication caller, @PathVariable UUID id) {
        categoryService.delete(userId(caller), id);
        return ok(new IdResponse(id));
    }

    // The caller's id: security-api's JWT, or a Supabase session once Finance is on the
    // Auth V2 chain (HubRouteGroup.FINANCE) - one kind per configuration, never both.
    private UUID userId(Authentication caller) {
        return currentUser.requireUserId(caller, HubRouteGroup.FINANCE);
    }
}
