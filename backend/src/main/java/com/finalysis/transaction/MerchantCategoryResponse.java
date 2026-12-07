package com.finalysis.transaction;

import com.finalysis.categorize.CorrectionService.MerchantCorrection;

/**
 * What {@code PUT /api/transactions/merchant-category} did (see {@link MerchantCorrection}).
 *
 * @param categorized the merchant's txns that had no category and now have one
 * @param left        its txns still without one: all of a direction marked not a transfer (no merchant rule is made
 *                    from those), or ones the rules don't categorize
 */
public record MerchantCategoryResponse(String merchant, long categoryId, int categorized, int left) {

    static MerchantCategoryResponse of(MerchantCorrection correction) {
        return new MerchantCategoryResponse(correction.merchant(), correction.categoryId(), correction.categorized(),
                correction.left());
    }
}
