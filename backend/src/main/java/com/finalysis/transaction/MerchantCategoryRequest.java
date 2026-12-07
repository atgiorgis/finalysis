package com.finalysis.transaction;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

/**
 * Body of {@code PUT /api/transactions/merchant-category}: the category for every uncategorized txn of the merchant.
 *
 * @param merchant the cleaned merchant, as the transaction API returns it; normalized as merchants are
 */
public record MerchantCategoryRequest(@NotBlank String merchant, @NotNull Long categoryId) {
}
