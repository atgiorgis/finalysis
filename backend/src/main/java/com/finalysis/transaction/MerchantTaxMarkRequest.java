package com.finalysis.transaction;

import com.finalysis.tax.TaxMarkService;
import com.finalysis.tax.TaxType;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * Body of {@code PUT /api/transactions/merchant-tax-mark}: the mark for every txn of the merchant, and for its
 * future ones.
 *
 * @param merchant the cleaned merchant, as the transaction API returns it; normalized as merchants are
 */
public record MerchantTaxMarkRequest(@NotBlank String merchant, @NotNull TaxType taxType,
                                     @Size(max = TaxMarkService.MAX_NOTE) String note) {
}
