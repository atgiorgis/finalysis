package com.finalysis.transaction;

import com.finalysis.tax.TaxMarkService;
import com.finalysis.tax.TaxType;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * Body of {@code PUT /api/transactions/{id}/tax-mark}: the type is required, the note optional (blank counts as
 * none).
 */
public record TaxMarkRequest(@NotNull TaxType taxType, @Size(max = TaxMarkService.MAX_NOTE) String note) {
}
