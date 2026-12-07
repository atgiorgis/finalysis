package com.finalysis.transaction;

import com.finalysis.tax.TaxMarkService.MerchantMark;
import com.finalysis.tax.TaxMarkService.RuleAction;
import com.finalysis.tax.TaxType;

/**
 * What {@code PUT /api/transactions/merchant-tax-mark} did (see {@link MerchantMark}).
 *
 * @param marked    the merchant's txns its rule now marks
 * @param keptYours its txns the user had set one by one, left as they are
 * @param transfersSkipped its txns that are transfers between the user's own accounts, never marked
 */
public record MerchantTaxMarkResponse(String merchant, TaxType taxType, RuleAction ruleAction, int marked,
                                      int keptYours, int transfersSkipped) {

    static MerchantTaxMarkResponse of(MerchantMark mark) {
        return new MerchantTaxMarkResponse(mark.merchant(), mark.taxType(), mark.ruleAction(), mark.marked(),
                mark.keptYours(), mark.transfersSkipped());
    }
}
