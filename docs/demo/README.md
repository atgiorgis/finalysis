# December 2026 demo pack

Fresh statements for hand-testing the whole app and recording it: the household of sample-data edition 2, continued
to 2026-12-31, the whole of December. Everything here is synthetic and generated; nothing but the generator, its lock
and the answer key is in the repo (`docs/plans/phase-10.md` §27 has the design, §31 the step that took the pack from
the 22nd to the end of the month).

| What | Where | How it gets into the app |
|---|---|---|
| Ten years, 2016-10 to 2026-09 (edition 2) | `sample-data/edition-2/` | `scripts/load-sample-data.sh --edition 2` |
| The catch-up: October and November 2026, seven statements | `sample-data/demo-december/catch-up/` | `scripts/load-sample-data.sh --catch-up` |
| December 1 to 31: six files for five accounts, one of them new | `sample-data/demo-december/december/` | by hand, dragged onto the Import tab |
| Three receipts | `sample-data/demo-december/receipts/` | by hand, attached to their transactions |
| What to expect | [december-answer-key.md](december-answer-key.md) | read beside the app |

The answers in the key are for **2026-12-31**. On a later day "this month" is another month; ask about December by
name.

**December is a complete month.** The app shows "December (partial)" while any account lacks a statement for some
day of the month. The six files leave no day out: each account's files begin on the 1st and end on the 31st (a CSV
file covers its first to its last printed date, so each has a row on both days; the new card's QFX file states the
whole month). Import all six: with one missing, December is partial again. The answer key's "A complete month" has
the rule in full.

## Prepare a vault

The backend must be stopped for step 1: Maven draws the receipts, and it uses `backend/target`.

1. Generate the pack and draw the receipts:

   ```sh
   python3 scripts/gen-demo-pack.py
   (cd backend && ./mvnw test -Dtest=DecemberDemoReceiptsTest -Ddemo.receipts=write)
   ```

   The first writes `sample-data/demo-december/` and stops unless the result matches
   `sample-data/demo-december.lock`. The second writes `electronics-receipt.jpg`, `grocery-receipt.jpg` and
   `pharmacy-receipt.png` into `sample-data/demo-december/receipts/`. Generating again leaves the receipts in place.
   A folder generated before step 10-25 is brought up to date by the first command: it replaces the `december/`
   folder, so the two files whose names ended in `2026-12-22` are gone.

2. Start the backend on a vault of its own, so your usual vault is never opened (leave `SPRING_PROFILES_ACTIVE=aws`
   out to start without Cloud):

   ```sh
   cd backend && SPRING_PROFILES_ACTIVE=aws \
     FINALYSIS_VAULT_DIR="$HOME/Library/Application Support/Finalysis/vault-demo" ./mvnw spring-boot:run
   ```

   Open the app and set the new vault up. A new vault selects Local for Corgi; choose the path you want in
   Settings → Corgi.

3. Load edition 2, then the catch-up (each asks for the vault password if the vault is locked):

   ```sh
   scripts/load-sample-data.sh --edition 2
   scripts/load-sample-data.sh --catch-up
   ```

   A vault that already holds edition 2 needs only the second command. The catch-up creates no account and refuses a
   vault without edition 2's four open accounts; run twice, it reports its seven files as already imported.

The vault now ends on 2026-11-30 (the Apex card on its statement of 2026-11-14), with no month missing.

## Import December by hand

Drag the six files of `sample-data/demo-december/december/` onto the Import tab together. Five are suggested an
account; `Meridian-Card-Activity.qfx` is not, because its account does not exist yet: add it on that screen as a
credit card, "Meridian Store Card", institution "Meridian", last four **6402**.

Keep the batch's own order (checking, savings, Apex, Summit, Meridian): the answer key's transfer links, and the one
rival in the review queue, are what that order gives. The key says what a different order does.

What each file should show (period, transaction count, money in and out, balances), every alert, transfer pair and
recurring change, the merchants the rules know and those left for Corgi, the receipts' transactions and the answers
to nine questions for Corgi are in [december-answer-key.md](december-answer-key.md).

Two things to know before recording:

- The three card CSV files and the new card's QFX file are imported with the balance **unverified**, not reconciled:
  a card's CSV prints no balance and the Import tab sends none, and a new account has no earlier statement to continue
  from. The two bank files reconcile. The key lists the balance each file would reconcile to.
- The key's totals and its Health, Dining and Transportation spikes assume the key's categories. The large purchase,
  the duplicate, the price increase and the Shopping spike are raised right after the import, before any Corgi run.
- Spotify, which does not charge in December, is listed under Recurring as **ended**, not active: the card's
  statements now run 49 days past its last charge, and a series is active for 45.
- A vault that already holds the six files of the earlier pack (to the 22nd) cannot take these on top: the periods
  overlap. Delete those six statements first ("December only" below), or start a new vault.

## Reset

- **December only.** On the Import tab, delete the six December statements (the app asks first when a statement's
  transactions have a tax mark set one by one or a receipt: those do not come back with a new import). The Meridian
  account stays, empty; the next batch suggests it for the QFX file. Then drag the files again.
- **Everything.** Stop the backend and start it with `FINALYSIS_VAULT_DIR` on a new folder (or remove the old
  `vault-demo` folder yourself while the backend is stopped), set the vault up and repeat step 3.
- **Your usual vault.** Start the backend without `FINALYSIS_VAULT_DIR`.

## After changing the generator

```sh
python3 scripts/gen-demo-pack.py --write-lock
```

rewrites the lock and the answer key together. `DecemberDemoPackTest` (fast build) holds the pack to the lock and the
key to the generator; `DecemberDemoImportTest` (tagged slow) imports edition 2, the catch-up and the December files and
holds the app to the key. Edition 1's files and edition 2's lock are not touched by any of this.
