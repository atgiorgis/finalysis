/**
 * The product's name on screen (Phase 10 step 10-7, UI-09). Only a display name: the repo, the Java packages, the
 * config keys, the database and the infrastructure keep "finalysis". Change it here and every screen follows; no other
 * file under src/ or e2e/ spells the name (`pathNaming.test.ts`).
 *
 * `PRODUCT_NAME` is the name in full: the brand beside the logo, the page title, a new phone-access CA. `SHORT_NAME`
 * is the name in a sentence ("Finalysis is locked"), and all that is left of the brand in the top bar on a phone.
 */
export const PRODUCT_NAME = 'Finalysis Ledger'

export const SHORT_NAME = 'Finalysis'

/** What the full name adds to the short one ("Ledger"): set at regular weight beside it in the brand. */
export const NAME_REST = PRODUCT_NAME.slice(SHORT_NAME.length).trim()
