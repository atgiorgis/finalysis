package com.finalysis.transaction;

import com.finalysis.tax.TaxMarkService.MerchantUnmark;

/**
 * What {@code DELETE /api/transactions/merchant-tax-mark} did (see {@link MerchantUnmark}).
 *
 * @param ruleRemoved false when the merchant had no rule
 * @param unmarked    the txns the rule had marked, now unmarked
 * @param keptYours   the merchant's txns the user marked one by one, still marked
 */
public record MerchantTaxUnmarkResponse(String merchant, boolean ruleRemoved, int unmarked, int keptYours) {

    static MerchantTaxUnmarkResponse of(MerchantUnmark unmark) {
        return new MerchantTaxUnmarkResponse(unmark.merchant(), unmark.ruleRemoved(), unmark.unmarked(),
                unmark.keptYours());
    }
}
