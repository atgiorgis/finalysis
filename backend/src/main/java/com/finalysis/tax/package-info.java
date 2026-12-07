/**
 * The tax-deductible mark (Phase 10 step 10-13a, docs/plans/phase-10.md §18; ACC-02): the user's own judgment of a
 * transaction, with a type and a note, set one by one or by a merchant rule the user made, and the year's export.
 * The app records the mark; it never decides or suggests what is deductible. {@link com.finalysis.tax.TaxMarkService}
 * is the only writer of the mark's columns.
 */
package com.finalysis.tax;
