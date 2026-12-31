# Finalysis Ledger

Finalysis Ledger (Finalysis for short) is local-first personal financial analytics: import bank and card statements,
categorize spending, and ask questions about your own data. Spring Boot backend + React (Vite, TypeScript) frontend.
Features and their status are tracked in [docs/requirements.md](docs/requirements.md). "Finalysis Ledger" is the name
on screen; the repo, the Java packages, the `finalysis.*` settings and the infrastructure keep `finalysis`.

```
backend/      Spring Boot 4 REST API (Java 21, Maven wrapper) — runs on :8080
frontend/     React 19 + Vite app — runs on :5173, proxies /api to :8080
sample-data/  Synthetic bank and card statements (see "Sample data")
postman/      Postman collection and local environment for the API
scripts/      Developer scripts (dev database reset; scripts/vault/ for the encrypted vault; scripts/selfhost/)
infra/        CloudFormation for the self-hosted server (see "Self-hosted")
tools/        Sample data generator
compose.yaml  Postgres 17 + pgvector
```

## Local development

**Prerequisites:** JDK 21+, Node.js 22+, Docker (for the development database and for Testcontainers), and for
the encrypted vault, Postgres.app ([below](#the-vaults-postgres-phase-8)).

The backend keeps its data in the **encrypted vault** by default (Phase 8): it starts locked, and every endpoint but
the status answers 423 until the vault is set up or unlocked. The app opens on the vault's screens: setup (the
password twice, then the recovery key, shown once), unlock, and recovery with the key. For development with synthetic data, run it on the plain Docker database instead, unlocked from the start:

```sh
cp .env.example .env          # then set POSTGRES_PASSWORD
docker compose up -d db

# Terminal 1 — backend on the plain dev database (Flyway applies migrations at startup)
cd backend
FINALYSIS_VAULT_ENABLED=false ./mvnw spring-boot:run

# Terminal 2 — frontend
cd frontend
npm install
npm run dev
```

Open http://localhost:5173 for the app ([The app](#the-app)). The backend listens on 127.0.0.1 only.

### Tests

```sh
cd backend && ./mvnw verify
cd frontend && npm test              # Vitest; results also in frontend/test-reports/vitest.json (git-ignored)
cd frontend && npm run test:layout   # Playwright: every screen at 375 px and 1280 px, API from fixtures
```

Backend tests always run against a throwaway Testcontainers Postgres and never touch the dev
database. `DevDatabaseGuard` fails any test context whose datasource points at the compose database.
All test contexts share one container, so `backend/src/test/resources/application.properties` keeps
each context's connection pool at 3; Spring caches about ten contexts per run.

`MacVisionRecognitionTest` starts macOS's text recognition on generated images (the demo pack's three receipts among
them) and runs on a Mac only; elsewhere it is reported as skipped. Every other receipt-text test uses a stand-in reader and runs everywhere.

`CfnLintTest` runs [cfn-lint](https://github.com/aws-cloudformation/cfn-lint) on the self-hosted server's templates
and is reported as skipped when `cfn-lint` isn't on the PATH. To run it: `pip3 install --user cfn-lint`, then put
`~/Library/Python/3.9/bin` (or the folder pip names) on the PATH.

### Postman

`postman/` holds a collection with tests for every endpoint and a local environment
(`baseUrl` = `http://localhost:8080`). It runs top to bottom against an **empty** database (a new throwaway
vault, below): **1. Setup** creates the four sample accounts, saves the Apex mapping by hand and the
Summit mapping from the preview's suggestion, imports four statements (two `IMPORTED`, one
`RECONCILED`, one `NEEDS_REVIEW`), imports the April checking statement a second time into a
second checking account with the same last four at another institution (the "wrong account"
story), and uploads a PDF no parser recognizes.
Folders 2, 3 and 5 read accounts, mappings, previews and categories. **4. Statements, transfers and
review queue** reads statements, then resolves every item in the review queue through the API:
links a card payment by hand, confirms, unlinks and relinks it, marks one-sided transfers and joins
a possible match, accepts the statement needing review, dismisses the upload, deletes the wrong
statement and imports it again to produce a competing candidate. **6. Errors** sends a request for
each error the sample files can trigger. **8. Categorization** runs categorization with and without
`ai` and with `force`, reads a txn's category fields, corrects a category and undoes it with its rule
(`removeRule=true`), marks a CAT-08 suggestion not a transfer and undoes that, resolves another
suggestion as one-sided, reads the review queue by kind, and creates, deactivates and deletes a rule.
Its ids and expected counts come from the API, not from hard-coded descriptions. **9. Analytics**
imports the rest of the sample months (Apex May to October and Summit May to September with their
periods and balances, checking June to September as OFX), then reads coverage, closes, reopens and
closes again the "wrong account" copy so the later months can be complete, and checks the totals
against each other: the accounts add up to the household, the category rows to each month, every
drill-down to the cell it opens, the merchants to the month's spending, the trends to the months, and
each recurring series to its charges. It lists the alerts (every basis must satisfy observed ≥
threshold), checks the Safeway duplicate and Spotify's price increase to the cent, and dismisses and
restores the duplicate. Money is compared in whole cents.
Setup is strict, so a second run without a reset fails.

**Newman runs with AI off** (no `aws` profile: the backend is started without `SPRING_PROFILES_ACTIVE=aws`). Every AI request in the run asserts `status: OFF`
and 0 calls, so the run never reaches Bedrock. **12. Chat (AI off)** creates, reads and deletes a
conversation, checks that a turn returns the `ai-off` problem (503) and stores nothing, that a
question over 1,000 characters is a 400, and that no chat request changes data: six reads (months,
categories, a drill-down total, the transaction count, alerts, recurring charges) are saved before
the chat requests and compared field by field after them. Three folders are manual and left out of the run:
**7. Real-file test** (your own files, below), **10. Lookups** (a txn by id, coverage counts) and
**11. Live AI (aws profile)**, which makes live Bedrock calls and needs the backend started with
`SPRING_PROFILES_ACTIVE=aws`. In the Collection Runner, untick those three.

The run uses a **throwaway vault** (Phase 8): start the backend with the vault in a new temporary directory, so the run
begins with an empty database. **0. Vault setup** sets it up with a random password and stops the whole run unless the
backend reports a vault that is not set up; **14. Vault and login** (lock, the 423s, unlock, password change, recovery) leaves it unlocked, and
**15. Settings → Corgi** runs last: the path switches and their refusals (Cloud without the `aws` profile, `SPRING_PROFILES_ACTIVE=aws`, a
Self-hosted name that is a web address, a bad region), Local with no Ollama running and Self-hosted on a `.invalid`
name (never resolves, so nothing leaves the machine), the server's status, Start and Stop refused without the `aws`
profile (`SPRING_PROFILES_ACTIVE=aws`; `selfhost-unavailable`), Test naming the host it tried, and the 423s while locked. It expects no Ollama on
this machine, and leaves Corgi off. Postgres.app with PostgreSQL 17 is needed ([The vault's
Postgres](#the-vaults-postgres-phase-8)).

```sh
export FINALYSIS_VAULT_DIR="$(mktemp -d)/vault"          # a new, empty vault each run
(cd backend && ./mvnw spring-boot:run)                    # in another terminal, without the aws profile (no SPRING_PROFILES_ACTIVE=aws)
npx newman run postman/Finalysis.postman_collection.json \
    -e postman/Finalysis-Local.postman_environment.json --working-dir . \
    --folder "0. Vault setup" --folder "1. Setup" --folder "2. Accounts" --folder "3. CSV mappings and preview" \
    --folder "4. Statements, transfers and review queue" --folder "5. Categories" --folder "6. Errors" \
    --folder "8. Categorization" --folder "9. Analytics" --folder "12. Chat (AI off)" --folder "13. UI reads" \
    --folder "14. Vault and login" --folder "15. Settings → Corgi"
# then stop the backend (it locks the vault) and delete the temporary directory
```

The same folders without 0 and 14 still run against the plain dev database (`scripts/reset-dev-db.sh`, then the
backend with `FINALYSIS_VAULT_ENABLED=false`).

Run newman from the repo root: uploads use paths such as `sample-data/ofx/…`. In the Postman app,
import both files, select the **Finalysis Local** environment, set the working directory
(Settings → General) to the repo root, and run the collection with the **Collection Runner**.
`payload-too-large`, `unsupported-currency`, `ambiguous-format` and `mapping-changed` need files
or timing the sample data can't provide; the backend tests cover them.

The `--folder` flags leave out **7. Real-file test**, which is for manual runs with your own
statement: in the Postman app, select the file in **Preview real file** and **Import real file**,
send the first six requests in order, and read the results in the Postman console. **Create real
account** and **Create real card account** accept a `409 account-exists` and reuse the existing id, so
the folder can be sent again without a reset. To test transfers
between two of your own accounts, also select your card file in **Preview real card file** and
**Import real card file** and send the remaining seven requests: they create a second account
("Real Card"), import into it, run detection, and list the transfer links and the review queue. Those
three log counts, account ids and dates only, never amounts or descriptions. The folder asserts
nothing; untick it in the Collection Runner.
Real statements stay in `private-data/`; don't save a file selection or response into the collection.

### The vault's Postgres (Phase 8)

The encrypted vault (Phase 8, [docs/plans/phase-8.md](docs/plans/phase-8.md) §4) keeps its database in an encrypted
disk image, which Postgres in Docker can't use (§4.8), so the vault runs a native PostgreSQL from **Postgres.app**. The
Docker database above stays for development without the vault, with synthetic data. Its setup on macOS (Intel or Apple
silicon):

1. Install [Postgres.app](https://postgresapp.com) with **PostgreSQL 17** (its universal build). It bundles pgvector;
   Finalysis needs exactly **pgvector 0.8.6**, the version in Postgres.app's PostgreSQL 17 today.
2. Open it once. Adding its `bin` folder to your path is optional; Finalysis uses
   `/Applications/Postgres.app/Contents/Versions/17/bin` (`finalysis.vault.pg-bin` to change it).
3. **Don't add, start or auto-start a server for Finalysis in Postgres.app.** Finalysis creates, starts and stops its
   own cluster inside the vault. Postgres.app's default server (its own data directory, port 5432) is fine to keep;
   the vault's cluster uses port 55432.
4. **Turn off Postgres.app's automatic updates.** An update can change the bundled pgvector version; Finalysis then
   refuses to unlock and says which version it found and which it needs, until the pin is updated deliberately.

At startup Finalysis checks the PostgreSQL major version (17), the pgvector version (0.8.6), the port, and that
neither a launchd job nor a Postgres.app server points at the vault; each failure is reported in plain words.

**After a Postgres.app update.** At each unlock Finalysis compares the collation version the database recorded with
the one Postgres.app's ICU library reports. If they differ, `GET /api/status` shows `vault.collation` with the step to
take: with the vault unlocked, run `scripts/vault/db-refresh-collation.sh <vault dir>
/Applications/Postgres.app/Contents/Versions/17/bin 55432`, which rebuilds the indexes (`REINDEX DATABASE`) and
records the new version (`ALTER DATABASE finalysis REFRESH COLLATION VERSION`); lock and unlock to clear the notice.

**Layout.** The vault directory (`finalysis.vault.dir`, default `~/Library/Application Support/Finalysis/vault`)
holds three things: `finalysis.sparsebundle`, the encrypted disk image (APFS, AES-256, growing up to its maximum
size); `vault-key.json`, the password-wrapped recovery key; and `mnt/`, an empty folder while locked. Unlocked,
the image is mounted at `mnt/` and holds `pgdata/` (the cluster, with its logs in `pgdata/log/`), `pglog/` (initdb's and
pg_ctl's output), `secrets/` (the database password), `statements/` and `tls/`. A copy of the locked image is
ciphertext, so a backup of it is an encrypted backup.

**Scripts** (`scripts/vault/`, macOS; the backend calls them, and you can run them by hand). Keys and passwords go on
stdin only, never as an argument; output is fixed messages.

| Script | Does |
|---|---|
| `create.sh <dir> <max size>` | creates the image (key on stdin) and its folders; never over an existing one |
| `mount.sh <dir>` / `unmount.sh <dir>` | mounts at `<dir>/mnt` (key on stdin) / unmounts, plainly, forcing only after 10 s (exit 3); refuses while Postgres runs on it (exit 4) |
| `status.sh <dir>` | `MOUNTED`, `UNMOUNTED`, `ELSEWHERE` or `NO_IMAGE`, for this image only |
| `db-check.sh <dir> <pg bin> <port>` | the startup check: `OK` or `NOT_READY <reason>` |
| `db-init.sh <dir> <pg bin> <port>` | creates the cluster in the mounted vault (database password on stdin) |
| `db-start.sh <dir> <pg bin> <port>` / `db-stop.sh <dir> <pg bin>` | `pg_ctl start -w` / `pg_ctl stop -m fast -w` (immediate only as a reported fallback) |
| `migrate-plain-to-vault.sh <dir> <pg bin> <port>` | copies the Docker dev database into an unlocked, empty vault (below) |

**Moving the dev database into the vault.** With the vault set up and unlocked and
the Docker `db` running, `scripts/vault/migrate-plain-to-vault.sh <vault dir>
/Applications/Postgres.app/Contents/Versions/17/bin 55432` streams the data in (no file in between), in one
transaction, and prints row counts per table, never rows. It refuses if the schemas differ or the vault already holds
accounts. Afterwards the Docker database still holds a readable copy: delete it with `scripts/reset-dev-db.sh`, and
use the Docker database only with synthetic data from then on.

Vault tests: `VaultScriptsTest`, `VaultDbCheckTest` and `VaultClusterSettingsTest` run in `./mvnw verify` on macOS
(throwaway 64 MB images; skipped elsewhere). The tests on a real Postgres.app cluster are opt-in:
`cd backend && ./mvnw test -Pvault-it` (`VaultDatabaseIT`, `VaultMigrationIT`).

### Database client

To browse the dev database with DBeaver or a similar client, create a PostgreSQL connection with
host `localhost`, port `POSTGRES_PORT` (default 5432), database `POSTGRES_DB`, and user and password
from `.env`. The port is bound to 127.0.0.1 only. Tick **Read-only connection** (in DBeaver, on the
connection's General page): the schema belongs to Flyway and the data to the app.

### Resetting the dev database

> ⚠️ **`scripts/reset-dev-db.sh` permanently deletes all local data:** every account, statement,
> and transaction in the dev database. There is no undo.

```sh
scripts/reset-dev-db.sh
```

The script removes the compose `db` container and its `pgdata` volume, then starts a fresh empty
database. It removes only the database volume, which it resolves from `docker compose config` and
checks by its compose labels; other services and their volumes are never touched. Start the backend afterwards so Flyway re-applies the migrations. It asks you to type
`reset` to confirm. It refuses to run if it is given any arguments, if stdin is not a terminal, or
if anything suggests a non-local target: a remote `DOCKER_HOST` or Docker context, `DOCKER_CONTEXT`,
`COMPOSE_FILE`, `COMPOSE_PROJECT_NAME` or `SPRING_DATASOURCE_URL` set, or a `POSTGRES_HOST` other
than localhost.

### Loading the sample data

To try the app on known figures without importing every file by hand, load the synthetic sample data into a running
dev backend:

```sh
scripts/load-sample-data.sh            # add --categorize to run categorization with Corgi afterwards
```

It works through the API, as the Import tab does: it creates the four sample accounts (Northfield Bank Checking and
Savings, Apex Rewards Visa, Summit Cash Card), then imports every file of `sample-data/statements-manifest.csv` in
order, saving each account's suggested CSV mapping and sign on its first file. Each file is reported as imported, already
imported, or in the review queue with the reason; the broken June file of the Summit card is a deliberate review case,
listed as expected.

- It talks to `http://127.0.0.1` only, on port 8080 or `--port <port>`.
- A locked vault is unlocked with the password read from stdin (typed, or piped in); it is never an argument, an
  environment variable or a file, and never printed. An unlocked vault, or the plain dev database, is used as it is.
- It refuses a vault that already has any account, so sample data never mixes with real statements. There is no
  override; to load it again, start from an empty vault or reset the dev database.
- `--categorize` is off by default: on the Cloud path it sends merchant names and amounts to Amazon Bedrock (paid
  calls); on Self-hosted or Local it uses that server.
- `--edition 2` loads **edition 2** instead: ten years (2016-10 to 2026-09) in six accounts, 10,012 transactions, two of
  the accounts closed along the way. Its rows are not in the repo: the script first runs `scripts/gen-sample-data.py`
  (`python3`, standard library only), which writes `sample-data/edition-2/` (git-ignored) from the seed in
  `sample-data/edition-2.lock` and refuses a result whose checksum isn't the lock's. The last six months are edition 1
  byte for byte. Give it a vault of its own, so your usual vault's folder is never opened: stop the backend and start it
  on the new vault, with the `aws` profile if Corgi is to run on Cloud:

  ```sh
  cd backend && SPRING_PROFILES_ACTIVE=aws \
    FINALYSIS_VAULT_DIR="$HOME/Library/Application Support/Finalysis/vault-edition-2" ./mvnw spring-boot:run
  ```

  Leave `SPRING_PROFILES_ACTIVE=aws` out to start it without Cloud. Set that vault up in the app, then run
  `scripts/load-sample-data.sh --edition 2`. **A new vault selects Local**, whatever profile the backend runs with, so
  to use Cloud choose it in Settings → Corgi; nothing is categorized by Corgi until a path that can run is selected and
  you choose "Categorize now" (the Overview says how many transactions wait). Start the backend without
  `FINALYSIS_VAULT_DIR` to go back to your usual vault.
- `--catch-up` is a second run on a vault that holds edition 2: it imports October and November 2026 for the four
  open accounts (seven statements, generated by `scripts/gen-demo-pack.py` and checked against
  `sample-data/demo-december.lock`). It creates no account and refuses any other vault. It is the first half of the
  **December 2026 demo pack**; the other half, six December files and three receipts to import by hand, and the
  answer key for all of it, are in [docs/demo/](docs/demo/README.md).
- Each file's import time is printed, and the total at the end.
- It needs `curl` and macOS's `plutil`, nothing to install. `SampleDataLoaderScriptTest` runs it against a fake backend
  in `./mvnw verify`.

## The app

Eight tabs behind the menu button, dark by default with a light switch, one responsive layout from 375 px up (UI-01,
UI-02, UI-03, UI-05, UI-07). Every figure on screen comes from the API as a string: the frontend never computes a
total, average or percent (a test fails any screen file that parses a value into a number). Screenshots are from the
synthetic sample data. The month picker, the cloud-AI strip (whenever cloud AI is on, UI-05) and the menu are on every
tab. The picker is year first, then month, and reaches every month with data however many years there are
(`GET /api/analytics/coverage/months`); a month with no statements is listed and can't be chosen, a partial one is
marked. Dates in a list that can span more than one year show the year.

### Overview

![Overview, September 2026](docs/screenshots/overview.png)

The month's spending, income, net and savings rate with their change from last month, six months of cash flow, where
the money went by category, the newest alerts, recurring charges and the data-quality tile, all from one read
(`GET /api/dashboard`). A category, Other or Uncategorized opens its details: its trend, top merchants, and its
transactions with a ✓ when they add up to the figure clicked (`GET /api/dashboard/details`, UI-04). While a path is
selected and transactions wait for Corgi, a notice says how many and links to **Categorize now**; no model call starts
by itself.

<img src="docs/screenshots/overview-phone.png" alt="Overview at 375 px" width="240">

### Transactions

![Transactions, September 2026](docs/screenshots/transactions.png)

The month's transactions with category and account filters, or one statement's. **To review** lists what needs a
category, every month, one row per merchant with its count and dates: one action gives all of a merchant's
transactions a category (and future ones follow), and "Show transactions" opens them one by one, with why each
waits. **Categorize now** runs the rules and Corgi over them. A row opens its
sheet: the statement and the line it came from (UI-04), the category and who set it (a rule, you, or Corgi), and the
corrections (set a category, undo, not a transfer).

**Tax deductible (marked by you)** (ACC-02). You can mark a transaction you consider tax deductible, with a type
(charitable donation, medical, business expense, home and property, education, taxes paid, other) and a note, from
its row or its sheet; "Mark all from this merchant" marks the merchant's transactions and future imports, and can be
undone the same way. The filter (Transactions → More filters) lists the marked ones for the month or the whole year, and the Export menu
beside the Transactions heading downloads a year as a CSV (date, merchant, amount, account, type, note, statement), with totals per type at the end. The app
records your mark and never decides or suggests what is deductible; Corgi reports what you marked and nothing more.
This is not tax software. Check IRS guidance or a tax professional about what qualifies and how long to keep
records; that goes for the receipts too.

**Receipts** (ACC-03). From a transaction's sheet you can attach receipts to it: JPEG, PNG, HEIC or PDF, up to 10 MB
each and 10 per transaction, from files or, on a phone, the camera. A transaction with receipts shows a paperclip on
its row; the sheet lists them, shows an image in its own viewer (a HEIC through a JPEG preview made on this
computer), offers a PDF as a download, and deletes one with its file. Under each image receipt the sheet says where
reading its text stands (reading, read, no text found, or failed with the reason and "Try again"), and "Show text"
opens what was read, which you can copy. The text is read on this computer by macOS's own text recognition, so it
needs a Mac; a PDF receipt is not read yet.
**Receipt search.** The Transactions tab's "More filters" panel has a "Receipt words" field and a "Receipts" choice
(with a receipt, without one). Type an item or a shop as the receipt prints it and the list becomes the transactions whose
receipts have those words, best match first, each with the line of its receipt that matched. Close spellings match
too, so a misread or abbreviated word is still found ("dishwsr" finds DISHWASHER, and a line misread as
"A BATTERIES" is found by "AA batteries"); weaker matches are listed last. The search works together with the
month or whole year, the category, the account and the tax mark, so "marked tax deductible, without a receipt, all
of 2026" is three choices. You can also ask Corgi ("find my receipt for the dishwasher", "which 2026 tax-deductible
expenses have no receipt?"): it answers with the transactions and never with what is on a receipt. Any transaction can have receipts, marked tax deductible or not. The Export menu also offers the tax export
as a ZIP: the CSV with a column naming each row's receipt files, and a folder with the files.
**The receipts are files in the vault and exist nowhere else. Losing the vault loses them, so the vault needs a
backup:** copy the vault folder while the app is locked. Settings shows how much room the vault has left, and an
upload that would not fit is refused. Receipts need the vault: with it off (the development database) they are
refused. Deleting a statement that has receipts, or tax marks you set one by one, asks first and says what would be
lost, since importing the file again brings back neither. A transfer between your own accounts can't be marked tax
deductible.

### Import

![Import](docs/screenshots/import.png)

Choose an account (or add one), drop one statement file, and see the import's result as the API returns it. A CSV
without a mapping shows its first rows and the suggested mapping; when the sign is a guess, you say which way the file
prints purchases. Below: the review queue (statements to review, uploads not recognized, transfer matches) and the
statements by account, each with delete (UI-02). Under an account's name is its closing date: "Mark as closed" with a
date, or on a closed account its date with "Change date" and "Reopen". Months after it don't wait for that account's
statements.

### Alerts and Recurring

![Alerts](docs/screenshots/alerts.png)

Alerts for the picked month and the two before it, each with its basis (observed, baseline, threshold) and its
transactions; dismiss and restore. Recurring lists monthly charges, active and ended, with their typical and last
amounts and the next expected date.

![Recurring](docs/screenshots/recurring.png)

### Chat with Corgi

![Chat with Corgi](docs/screenshots/chat.png)

Questions about your own data, answered by **Corgi** (see [Chat](#chat)). Citations link to the transactions,
totals, alerts and recurring series behind the figures; each answer says how many figures Finalysis checked and what
the turn cost. The left column lists conversations with their cost and today's chat budget. *The screenshot's answer
is the tests' hand-written fixture with cloud AI shown on; the sample-data backend runs with AI off, and no model was
called for it.*

### Goals and Settings

![Goals](docs/screenshots/goals.png)

Goals is the tab's shell (GOAL-06): its empty state; goal records come with Layer 2. Settings starts with the vault
(Phase 8): auto-lock minutes, change password and Lock now (with the vault off it only says the data is in the plain
dev database). The rest is read-only: Corgi's mode and the model behind each role, today's and this month's chat
spend, and the cost limits.

### The vault's screens (Phase 8)

Before the app, and instead of it while locked: **setup** (what the vault is in two sentences, the password twice),
the **recovery key** once (13 groups of four, Copy, the warning, and the last group typed back before the app opens),
**unlock** with the password (a wrong one said plainly, the time to try again after too many), and **recovery** with
the key and a new password twice. A plain full-page message covers a vault that isn't ready (the startup check's
sentence, above the form), one whose files don't match, and a lock that didn't finish. The Lock button is in the top
bar (its label shows from tablet width) and in the menu. Nothing of the app is mounted behind these screens.

![Settings](docs/screenshots/settings.png)

### Phone access (UI-08)

Off by default: the backend answers on `127.0.0.1` only. With the vault unlocked, **Settings → Phone access** lets a
phone on your home network in:

1. On the computer, `npm run build` in `frontend/` once (the phone loads the built app from the backend).
2. Tick **Allow phones on this network**, pick this computer's home-network address (only private addresses,
   192.168/16, 10/8 or 172.16/12, are offered) and a port (8443 by default), and Save. The backend opens a second,
   HTTPS-only listener there; `127.0.0.1:8080` is unchanged.
3. **Save the certificate** (`finalysis-local-ca.cer`, the app's own CA, made for this and kept in the vault) and send
   it to the phone (Nearby Share or AirDrop, a USB cable, or a message to yourself). Install it as a CA, and check that
   the phone shows the same SHA-256 fingerprint as Settings:
   - **Android:** Settings → Security & privacy → More security settings → Encryption & credentials → Install a
     certificate → **CA certificate** (the wording varies by maker; search Settings for "CA certificate"). Android warns
     that a network may be monitored: that is the point of a CA you installed yourself. Chrome then trusts it for
     websites. To remove it: Encryption & credentials → User credentials (or Trusted credentials → User).
   - **iPhone:** open the file (from AirDrop or Files) to download the profile, install it in Settings → General →
     VPN & Device Management, then turn on **full trust** for it in Settings → General → About → Certificate Trust
     Settings. To remove it: delete the profile.

   The CA can only vouch for addresses in your home network's range (a name constraint), so even if its key leaked it
   couldn't impersonate another site. The phone lists it as "Finalysis Ledger local CA (your range)". A CA made before
   the app was renamed is listed as "Finalysis local CA (your range)": it stays in use and stays trusted, and there is
   nothing to install again until the app makes a new one (the range changed, or the CA is within 30 days of its end).
4. On the phone, open the address Settings shows (`https://<address>:<port>`) and log in with the vault's password.
   macOS may ask once whether Java may accept incoming connections: allow it, or the phone can't reach the listener.

The phone can only log in while the vault is unlocked on the computer; it never unlocks it. A session lasts as long as
the auto-lock minutes while idle. **Lock** on the phone locks Finalysis everywhere; any lock (idle, wake, the button,
shutdown) logs every phone out and closes the listener until the next unlock. After 5 wrong passwords from one
address each attempt waits (30 s doubling to 15 minutes); after 20 in an hour the listener stays closed until you
unlock on the computer. The session cookie is `__Host-`, `Secure`, `HttpOnly` and `SameSite=Strict`, and every write
from the phone must come from the app's own origin. If the computer moves to another network, the listener stays
closed and Settings says why; choose the new address. Every screen is checked at 375 px with 44 px touch targets.

On localhost too, a request whose `Host` isn't `localhost`, `127.0.0.1` or `::1` gets 421 (a web page that points its
own name at 127.0.0.1 can't reach the API), and a write from another web origin gets 403; the app's own (Vite on
5173) and tools that send no `Origin` (curl, newman) are fine.

## Data model

Postgres 17 with pgvector. The schema is owned by Flyway (`backend/src/main/resources/db/migration`).
Hibernate only validates it. Requirements: DAT-01 to DAT-08 in [docs/requirements.md](docs/requirements.md).
Columns and tables added after V1 are marked with the migration that added them (V5 to V24).

```mermaid
erDiagram
    account ||--o{ statement : has
    account ||--o{ txn : has
    account ||--o| csv_mapping : "reads CSV with"
    statement ||--o{ txn : contains
    category ||--o{ txn : categorizes
    category ||--o{ categorization_rule : "assigned by"
    category |o--o{ category : parent
    txn |o--o| transfer_link : "out side"
    txn |o--o| transfer_link : "in side"
    txn ||--o{ transfer_rejection : "rejected pair"
    account ||--o{ unparsed_upload : "unrecognized PDFs"
    statement |o--o{ unparsed_upload : "resolved by"
    txn }o..o| merchant_embedding : "cleaned merchant (no FK)"
    txn }o..o| search_embedding : "merchant or category (no FK)"
    chat_conversation ||--o{ chat_turn : has
    chat_turn ||--o{ chat_tool_call : ran

    account {
        bigint id PK
        text name
        text institution
        text type "CHECKING, SAVINGS, CREDIT_CARD"
        char4 last_four
        date closed_on "V19: last open day, null while open"
    }
    statement {
        bigint id PK
        bigint account_id FK
        date period_start
        date period_end
        numeric opening_balance
        numeric closing_balance
        text status "IMPORTED, NEEDS_REVIEW, RECONCILED"
        text balance_check "V7: PASSED, FAILED, UNVERIFIED"
        int parsed_count "V7: rows in the file"
        numeric parsed_amount_total "V7: their sum"
        text parser "V5: ofx, csv, ..."
        jsonb import_warnings "V5"
        text source_file_name
        text file_hash UK
        jsonb section_totals
        timestamptz imported_at
        timestamptz reviewed_at "V10: user accepted NEEDS_REVIEW"
    }
    csv_mapping {
        bigint account_id PK,FK "V6"
        text delimiter
        text encoding
        boolean header_row
        int skip_rows
        text header_signature
        text date_column
        text date_format
        text post_date_column
        text_array description_columns
        text amount_mode "SINGLE, DEBIT_CREDIT"
        text amount_column
        text debit_column
        text credit_column
        text sign "AS_IS, INVERTED"
        text balance_column
        text check_number_column
        timestamptz used_at "locks fingerprint fields"
        timestamptz updated_at
    }
    category {
        bigint id PK
        text name UK
        text kind "EXPENSE, INCOME, TRANSFER"
        bigint parent_id FK
    }
    txn {
        bigint id PK
        bigint account_id FK
        bigint statement_id FK
        date txn_date
        date post_date
        text raw_description
        text merchant
        numeric amount "negative = money out"
        text source_section
        varchar check_number
        text counterparty "local only"
        text external_id "V5: OFX FITID"
        text printed_amount "V5: as printed"
        bigint category_id FK
        text category_source "RULE, AI, USER"
        boolean is_transfer "on a transfer link (V9 trigger)"
        boolean transfer_excluded "V9: user said not a transfer"
        text fingerprint UK
        int source_line_number
        text source_line_text
    }
    categorization_rule {
        bigint id PK
        text pattern
        text match_type "CONTAINS, REGEX"
        bigint category_id FK
        text source "SEED, USER_CORRECTION"
        int priority
        boolean active
    }
    transfer_link {
        bigint id PK
        bigint out_txn_id FK,UK "V9: null for a one-sided in"
        bigint in_txn_id FK,UK "null for a one-sided out"
        text method "AUTO, USER"
        text status "MATCHED, UNMATCHED"
        timestamptz confirmed_at "V9: user looked at it"
        timestamptz created_at
    }
    transfer_rejection {
        bigint out_txn_id PK,FK "V9"
        bigint in_txn_id PK,FK
        timestamptz created_at
    }
    unparsed_upload {
        bigint id PK "V8"
        bigint account_id FK
        text file_sha256
        text file_name
        text reason "UNRECOGNIZED_LAYOUT, NO_TEXT_LAYER"
        timestamptz created_at
        timestamptz resolved_at
        text resolution "V11: RESOLVED, DISMISSED"
        bigint resolved_statement_id FK
    }
    merchant_embedding {
        text merchant PK
        vector1024 embedding
        text model
    }
    alert_dismissal {
        text alert_key PK "V20: no FK, survives a re-import"
        text alert_type
        text note
        timestamptz dismissed_at
    }
    search_embedding {
        text kind PK "V23: MERCHANT, CATEGORY"
        text subject PK
        text model PK
        text input_sha256
        vector1024 embedding
    }
    chat_conversation {
        bigint id PK "V21"
        text title "first question, 80 characters"
        text summary "older turns, figures stripped"
        int summary_through
        timestamptz updated_at
    }
    chat_turn {
        bigint id PK "V21"
        bigint conversation_id FK
        int seq
        text question "as typed"
        text outbound_question "as sent"
        text answer "as shown"
        text answer_source "MODEL, FALLBACK, ERROR"
        text grounding_status
        text limit_hit
        jsonb citations
        numeric estimated_cost
        int cache_read_tokens "V24"
        int cache_write_tokens "V24"
    }
    chat_tool_call {
        bigint id PK "V21"
        bigint turn_id FK
        text tool
        jsonb arguments
        text status
    }
    chat_usage {
        bigint id PK "V22: counts only, no FK"
        text kind "TURN, CONVERSATION_SUMMARY, MONTHLY_SUMMARY"
        text model
        numeric estimated_cost
        int cache_read_tokens "V24"
        int cache_write_tokens "V24"
    }
```

| Table | Purpose |
|---|---|
| `account` | A checking, savings, or credit card account. Only the last four digits of the account number are stored. |
| `statement` | One imported statement file for one account and period, with its opening and closing balances, printed section totals, status and balance-check outcome, and the parsed row count and total (duplicates included) that reconciliation uses. A file hash blocks importing the same file twice; a re-imported period is deduplicated row by row. `parser` records which parser read the file. |
| `category` | Seeded spending and income categories, each with a kind. `TRANSFER` covers all movement between the user's own accounts. `spending_offset` (V18, set for Refunds & Rebates only) makes analytics count the category in spending, as money back, instead of as income. |
| `txn` | One statement row: dates, raw description, cleaned merchant, signed amount, category and who set it, and where it came from in the source file. |
| `csv_mapping` | How to read one account's CSV exports: delimiter, encoding, table start, which columns hold the date, description, amount (single or debit/credit), balance and check number, and the sign. `used_at` is set by the first import that uses it, which locks the fields that feed fingerprints. |
| `txn_receipt` | The metadata of a receipt attached to a transaction: the generated name its file has in the vault's `receipts` folder, the uploaded file's name (for display only), its kind, size and SHA-256. The file itself is never in the database. Rows go with their transaction. `has_preview` says a HEIC has its JPEG preview beside it. |
| `txn_receipt_text` | The text read from a receipt image on this computer (step 10-19), one row per receipt, going with it: the state (`PENDING`, `READ`, `NO_TEXT`, `FAILED`, `NOT_READ`), a reason code for the last two, the text, when it was read and by what, and how many readings were made. A table of its own so that no query on `txn_receipt` returns the text; the pending rows are the reading queue. Never sent to a model or a server, never in a tool result or an export, never logged. |
| `txn_receipt_line` | A receipt's text one row per line as read (step 10-20), written with the text and going with it: what receipt search matches, and where the Transactions tab gets the line it shows. Local only, like the text. Outside the receipt code the app's SQL never names this table: it calls `receipt_matches()`. |
| `mcp_call` | One row per tool call an outside AI client made through the [MCP server](#mcp-server): when, the client's `User-Agent` (cut to 100 characters; self-reported, not a checked identity), the tool, its arguments as JSON text (cut to 4,000 characters), the outcome, the size of the result in bytes, and whether the call asked the embedding model for a vector. The result itself is not stored. Deleted after `finalysis.chat.retention-days`, as chat history is, or by "Clear log". |
| `mcp_refusal` | One row per request the MCP server refused before any tool ran: when, the reason (`WRONG_TOKEN`, `NOT_LOCAL`, `ORIGIN`, `HOST`, `LOCKED`, `OFF`) and the client's `User-Agent` (cut to 100 characters; self-reported). No argument, no address and no part of a token: the table has no column for them. The newest 1,000 rows are kept, and the same retention applies. |
| `tax_mark_rule` | One rule per merchant, made only by "Mark all from this merchant": its transactions are marked tax deductible with the rule's type and note, now and at later imports. The mark itself is on `txn` (`tax_deductible`, `tax_type`, `tax_note`, and `tax_source`: you on that row, or your rule). |
| `categorization_rule` | Merchant pattern → category rules. Rules run before any AI, and user corrections become new rules. |
| `transfer_link` | Pairs the outgoing and incoming side of a transfer between the user's own accounts, such as a card payment, or marks one side alone as a transfer to or from an account that isn't in the app. See [Transfers](#transfers-and-the-review-queue). |
| `transfer_rejection` | A pair the user unlinked or dismissed: detection never proposes it again. |
| `unparsed_upload` | A PDF that no layout parser recognized: account, file hash and name, reason, and how it was resolved. No bytes or text are kept. |
| `merchant_embedding` | One embedding per cleaned merchant name, used to find similar merchants for categorization. |
| `search_embedding` | The chat search index: one embedding per merchant (its redacted name plus its category name) and per category name, per embedding model. |
| `chat_conversation` | One chat conversation: a title (the first question), and the summary of older turns with every figure stripped. Deleted by the user or after 90 idle days. |
| `chat_turn` | One question as typed and as sent, the answer as shown, its grounding, citations, limits and usage. Tool results are never stored. |
| `chat_tool_call` | The tool calls of a turn: tool name, arguments, status, row count and time. |
| `chat_usage` | The usage ledger: tokens and estimated cost of every chat turn and summary, counts only. The daily cost cap sums it, so deleting a conversation doesn't reset it. |
| `alert_dismissal` | Alerts the user dismissed, by stable alert key, with an optional note. Alerts themselves are computed on demand and never stored. See [Alerts](#alerts). |

### Design decisions

- **`txn_date` vs `post_date`.** `post_date` is the date printed in the statement's date column.
  `txn_date` is when the purchase happened: a date embedded in the description
  (`CHECKCARD 0704 …`) if there is one, otherwise the posting date. Analytics group by `txn_date`.
- **Two-level reconciliation.** Each row records the statement section it was printed in
  (`source_section`: deposit, withdrawal, check, fee, …), and `statement.section_totals` stores the
  printed total per section. Import first checks each section's rows against its printed total,
  then checks opening balance + all rows = closing balance. A missing row shows up in a specific
  section, not just as an overall mismatch.
- **Fingerprint.** `txn.fingerprint` is a SHA-256 of raw printed values only (account, printed
  date, amount, description, section) plus an occurrence number. Re-importing a statement
  reproduces the same fingerprints, so its rows are skipped, while two genuinely identical charges
  get occurrence 1 and 2 and are both kept. The OFX transaction id (`FITID`) is deliberately not
  hashed, because some institutions reissue ids on later downloads; it is kept in
  `txn.external_id` to flag possible duplicates. Derived values (merchant, category, embedded
  `txn_date`, counterparty) are excluded because they change as parsing improves. If they were
  hashed, a better parser would re-insert every old row.
- **Source tracing.** `source_line_number` and `source_line_text` record where each row came from
  in the original file, so any total can be traced back to statement lines.
- **`counterparty` is local only.** Person-to-person payees and payers (e.g. Zelle) are stored for
  the user's own use and are never sent to a cloud model.
- **`transfer_link`.** A MATCHED link has both sides; an UNMATCHED link has exactly one, either
  side (V9), for a transfer to or from an account that isn't in the app. CHECK constraints tie
  `MATCHED` to both sides and require a USER link to be confirmed. The unique constraints stop a txn
  from appearing twice on the same side, and the V3 trigger also stops it from being the out side
  of one link and the in side of another, so a txn belongs to at most one link.
- **`is_transfer` is derived.** It is true exactly when the txn is on a link, either side, whatever
  the link's status. A V9 trigger keeps it in step on every insert, update and delete, cascades
  included, so a statement delete can't leave a stale flag. Nothing else writes it; JPA maps it
  read-only. A CHECK makes `is_transfer AND transfer_excluded` impossible.
- **`unparsed_upload.resolution`** (V11) records how an upload left the review queue: RESOLVED
  (uploaded again and imported) or DISMISSED. It is null exactly while `resolved_at` is null, and only
  a RESOLVED upload has a statement. Deleting that statement later nulls `resolved_statement_id`
  but keeps RESOLVED.
- **`merchant_embedding`.** One row per cleaned merchant name, not per transaction. Merchants repeat,
  so each is embedded once. `vector(1024)` is a dimension that both the cloud and the local
  embedding models produce, so both share one schema. A cosine HNSW index serves nearest-neighbour
  search. The `model` column records which model produced each vector, so rows can be re-embedded
  when the model changes.
- **One account per institution, type and last four** (V12). Institution is compared ignoring
  case and surrounding spaces; the name is free, so two accounts may share one and a rename never
  conflicts. The API inserts with `ON CONFLICT DO NOTHING` on the unique index and then looks up the
  existing id, so the index, not a prior read, decides, and concurrent creates give one 201 and one
  `409 account-exists`.
- **Categories are bank-agnostic.** They describe the kind of spending, not any institution's own
  category labels, so one set applies to every account.

### Migrations

| Version | Purpose |
|---|---|
| V1 `init` | Initial schema: all seven tables, constraints, indexes, and the pgvector extension. |
| V2 `seed_categories` | Seeds the categories: the sample-data answer key's categories plus general-purpose ones. |
| V3 `transfer_link_txn_once` | Trigger ensuring a txn belongs to at most one transfer link, on either side. |
| V4 `account_name_lengths` | CHECK constraints limiting account name and institution to 1–100 characters. |
| V5 `statement_import` | `txn.external_id` and `printed_amount`, `statement.parser` and `import_warnings`; drops the unique (account, period) constraint so periods can be re-imported. |
| V6 `csv_mapping` | `csv_mapping`: one CSV column mapping per account, with CHECK constraints for its enums, amount columns and column indexes. |
| V7 `statement_reconciliation` | `statement.balance_check` (PASSED, FAILED, UNVERIFIED), `parsed_count` and `parsed_amount_total`, for reconciliation and late-arrival re-checks. |
| V8 `unparsed_upload` | `unparsed_upload`: PDFs no parser recognized, at most one open row per account and file; a resolving statement's deletion sets its id to null. |
| V9 `transfer_detection` | `transfer_link` sides both nullable (never both null; MATCHED means both), `confirmed_at`, USER implies confirmed; `txn.transfer_excluded`; `transfer_rejection`; the trigger that keeps `txn.is_transfer` equal to "on a link". |
| V10 `statement_review` | `statement.reviewed_at`, allowed only on NEEDS_REVIEW statements. |
| V11 `unparsed_upload_resolution` | `unparsed_upload.resolution` (RESOLVED, DISMISSED), tied to `resolved_at`, backfilled from V8's rule. |
| V12 `account_unique` | Unique index `uq_account_identity` on (lower(btrim(institution)), type, last_four). Fails, naming the account ids, if duplicates already exist. |
| V13 `merchant_cleaning` | `ix_txn_merchant` on `txn (merchant)`; `app_setting`, a small key-value table whose first use is the merchant-cleaning rules' fingerprint, so a changed rules file re-cleans every txn at startup. |
| V14 `categorization_rules` | `categorization_rule.field` (MERCHANT, DESCRIPTION), `direction` (ANY, OUT, IN) and `updated_at`; match types EXACT, PREFIX, CONTAINS, REGEX; source USER; priority 0–1000; patterns 1–200 characters, upper case unless REGEX; one active user rule per field, match type, pattern and direction. `txn.category_rule_id` (only on a RULE category) and `categorized_at`. |
| V15 `seed_categorization_rules` | The 95 seeded rules: national brands, payment services and generic category words, never a sample-data name. |
| V16 `ai_categorization` | AI provenance on `txn` (`category_model`, `category_confidence` 0–1, `category_prompt_version`, only on an AI category) and `ai_review_reason` (LOW_CONFIDENCE, INVALID_ANSWER) with `ai_review_at`, only on an uncategorized txn; `ix_txn_ai_review`. |
| V17 `merchant_embedding_by_model` | Replaces V1's `merchant_embedding`: one vector per merchant and model, with `dimensions` (1024) and the SHA-256 of the redacted text embedded; HNSW cosine index. |
| V18 `analytics` | `category.spending_offset`, set for Refunds & Rebates; `ix_txn_date` on `txn (txn_date)` for month-range totals across accounts. |
| V19 `account_closed_on` | `account.closed_on`: the last day an account was open; coverage expects no statement after it. |
| V20 `alert_dismissal` | `alert_dismissal`: dismissed alerts by key, with CHECK constraints on the key format, the alert type and a 1–200 character note. |
| V21 `chat` | `chat_conversation`, `chat_turn` and `chat_tool_call` (turns and tool calls cascade with their conversation), with CHECK constraints on question length (1–1,000), answer source, grounding status, limits and tool-call status. Written only by `ChatConversationStore`. |
| V22 `chat_usage` | `chat_usage`: one row per chat turn, conversation summary and monthly summary with its tokens and estimated cost, no conversation id or text; backfilled from existing turns. The daily cost cap sums it. |
| V23 `search_embedding` | `search_embedding`: chat's search index, one 1024-dimension vector per merchant document (redacted text plus category) or category name and embedding model, with the SHA-256 of what was embedded; HNSW cosine index. Categorization's `merchant_embedding` is unchanged. |
| V24 `chat_cache_tokens` | `cache_read_tokens` and `cache_write_tokens` on `chat_turn` and `chat_usage`, for prompt caching; null on older rows. |
| V27 `tax_mark` | The tax-deductible mark on `txn` (`tax_deductible`, default false; `tax_type`, set exactly when marked; `tax_note`, 1–200 characters; `tax_source` USER or RULE; `tax_rule_id`), `tax_mark_rule` (one per merchant), and a partial index on marked rows by date. Every existing row is unmarked. |
| V28 `txn_receipt` | `txn_receipt`: one row per receipt file, cascading with its txn, with CHECK constraints on the generated stored name, the kind (JPEG, PNG, HEIC, PDF), the size (1 byte to 10 MB) and the hash. |
| V29 `mcp_call` | `mcp_call`: the MCP server's call log, with CHECK constraints on the lengths of the client name (100) and the arguments (4,000) and on the tool's name; indexed by time for the retention delete. |
| V30 `mcp_refusal` | `mcp_refusal`: the MCP server's refused requests, with CHECK constraints on the reason (six values) and the length of the client name (100); indexed by time. |
| V31 `txn_receipt_text` | `txn_receipt_text`: one row per receipt, cascading with it, with CHECK constraints tying the reason, the text and the read time to the state, and a partial index on the pending rows. `txn_receipt.has_preview` (false for existing rows), allowed only on a HEIC. Existing receipts get their text row the next time the vault opens. |
| V32 `receipt_search` | `CREATE EXTENSION pg_trgm`; `txn_receipt_line` (a receipt's text one row per line, cascading with it, filled from the text already read); and the SQL function `receipt_matches(receipt, words, phrase, floor)`, which answers true or false and returns nothing of a receipt. |

Applied migrations are never edited. Every schema change is a new migration.

> **V12 on an existing dev database:** if the backend fails to start with `V12: duplicate accounts
> (same institution, type and last four), account ids: …`, the dev database holds accounts created
> twice before V12. V12 never merges or deletes them, since statements may hang off either copy.
> Reset the dev database with `scripts/reset-dev-db.sh` (this deletes all local data) and start the
> backend again.

## API

| Method | Path | Purpose | Success | Problem types (besides 400/404) |
|---|---|---|---|---|
| `GET` | `/api/status` | Backend health, shown by the frontend, where Corgi runs (`ai.path`: `OFF`, `CLOUD`, `SELF_HOSTED` or `LOCAL`; `available`, `reachable` and `reason`; `provider`, `models` and on Self-hosted `server`, the Tailscale name; `pathModels` per path) for the badge and banner, and the vault (`vault.state`, `storage` `VAULT` or `PLAIN`, `setUp`, `reason` and `message` when not ready or failed, `idleLockMinutes`, `lastLockForced`, `collation` when the ICU version changed). Answers while locked; never a path | 200 | — |
| `GET` | `/actuator/health` | Liveness for tooling: `{"status": "UP"}`, no details; answers while locked | 200 | — |
| `POST` | `/api/vault/setup` | `{password}` (12+ characters, not a common one): create the vault in state `NOT_SET_UP` and unlock it. The recovery key is in the response **once**, with `Cache-Control: no-store` | 201 `{recoveryKey}` | `password-rejected`, `vault-state`, `vault-not-ready`, `setup-failed` |
| `POST` | `/api/vault/unlock` | `{password}`: mount, start the database, migrate, check the schema | 204 | `wrong-password`, `too-many-attempts`, `vault-state`, `vault-not-ready`, `vault-file-damaged`, `mount-failed`, `database-failed` |
| `POST` | `/api/vault/recover` | `{recoveryKey, newPassword}`: unlock with the recovery key (forgotten password, damaged key file) and set a new password | 204 | `wrong-recovery-key`, `password-rejected`, `too-many-attempts`, `vault-state`, `vault-not-ready`, `mount-failed`, `database-failed` |
| `POST` | `/api/vault/lock` | Lock now; any state, a no-op when nothing is open (and with the vault off) | 204 | — |
| `POST` | `/api/vault/password` | `{currentPassword, newPassword}` while unlocked: rewrap the key; the image isn't touched | 204 | `wrong-password`, `password-rejected`, `too-many-attempts`, `vault-file-damaged` |
| `POST` | `/api/vault/activity` | The UI's "user is here" signal (at most once a minute) for the idle lock | 204 | — |
| `GET` | `/api/access` | Phone access, from the computer only: `enabled`, `address`, `port`, `open`, `reason` when closed, `url`, `caFingerprint`, `availableAddresses` (this machine's private IPv4 addresses), `sessions` | 200 | `local-only` |
| `PUT` | `/api/access` | `{enabled, address, port}` from the computer: saved, and the listener opens or closes at once | 200 (the status) | `setting-invalid`, `local-only` |
| `GET` | `/api/access/ca.cer` | The local CA to install on the phone (`application/pkix-cert`, a download) | 200 | `no-certificate`, `local-only` |
| `POST` | `/api/access/login` | `{password}` on the phone's HTTPS listener only: the vault's password; a new session cookie | 204 | `wrong-password`, `too-many-attempts`, `lan-only` |
| `GET` | `/api/access/session` | `{authenticated, lan}`: whether this browser needs to log in | 200 | — |
| `PUT` | `/api/vault/settings` | `{idleLockMinutes}` (1 to 240) while unlocked: saved in `app_setting`, in force at once | 204 | `setting-invalid` |
| `PUT` | `/api/settings/ai` | `{path, selfhostName, selfhostRegion}` while unlocked: switch where Corgi runs, without a restart. A path that isn't available (Cloud without the `aws` profile, `SPRING_PROFILES_ACTIVE=aws`), Self-hosted without a valid Tailscale name, or a malformed region is a 400; the name and region are kept across switches. Waits up to 60 s for a running categorization or chat answer | 200 (the `ai` block, as in `/api/status`) | `ai-busy` |
| `GET` | `/api/selfhost` | The Self-hosted server found by its tag in the saved region: `controls` and `reason` (why Start and Stop can't be used), `state`, `progress` while starting (naming the host it tried), `instanceType`, `minutesRunning`, `hourlyRate`, `estimatedCost`, `line`, `storageNote`, `note`. Never fails: what can't be read is the `reason` | 200 | — |
| `POST` | `/api/selfhost/start` | Start the server when it's stopped (needs the `aws` profile, `SPRING_PROFILES_ACTIVE=aws`); a no-op while starting or running | 202 (the status) | `selfhost-unavailable` |
| `POST` | `/api/selfhost/stop` | Stop it when it's starting or running; a no-op otherwise | 202 (the status) | `selfhost-unavailable` |
| `POST` | `/api/selfhost/test` | `{name}`: Ollama's version on that Tailscale name. A status check the watchdog doesn't count; the message names the host tried | 200 `{reachable, version, message}` | — |
| `POST` | `/api/accounts` | Register an account (DAT-01); one per institution, type and last four | 201, `Location` | `account-exists` |
| `GET` | `/api/accounts` | List accounts, sorted by name | 200 | — |
| `GET` | `/api/accounts/{id}` | Get one account | 200 | — |
| `PATCH` | `/api/accounts/{id}` | Rename an account (only `name`) | 200 | — |
| `GET` | `/api/categories` | List the seeded categories (DAT-02) | 200 | — |
| `GET` | `/api/accounts/{id}/csv-mapping` | Get the account's CSV mapping; 404 when it has none | 200 | — |
| `PUT` | `/api/accounts/{id}/csv-mapping` | Create or replace the CSV mapping; `?confirmFingerprintChange=true` accepts a change to a locked field. See [CSV mappings](#csv-mappings) | 201 created, 200 replaced | `mapping-locked` |
| `POST` | `/api/accounts/{id}/imports/preview` | Read a file as an import would and write nothing; CSV gets a suggested mapping. See [Preview](#preview) | 200 | `payload-too-large`, `unsupported-format`, `ambiguous-format`, `parse-error`, `account-mismatch`, `unsupported-currency` |
| `POST` | `/api/accounts/{id}/imports` | Import a statement file (multipart `file`; optional `periodStart`, `periodEnd`, `openingBalance`, `closingBalance`). See [Importing statements](#importing-statements) | 201, `Location`; 202 + `Location` for an unrecognized PDF | all import types: see the [error catalogue](#error-catalogue) |
| `GET` | `/api/accounts/{id}/statements` | List the account's statements, newest period first; `?status=IMPORTED\|RECONCILED\|NEEDS_REVIEW` filters | 200 | — |
| `GET` | `/api/statements/{id}` | Get one imported statement with its warnings and `reviewedAt` | 200 | — |
| `POST` | `/api/statements/{id}/review` | Accept a NEEDS_REVIEW statement: sets `reviewedAt`, keeps status and warnings | 200 | `not-reviewable` |
| `DELETE` | `/api/statements/{id}` | Delete a statement of any status with its rows; their transfer links go too, then detection re-runs; a kept copy of its file goes too | 200 `{statementId, transactionsDeleted, transferLinksRemoved}` | — |
| `PUT` | `/api/statements/{id}/file` | Keep a copy of the statement's file in the vault (multipart `file`): the same file again, checked by its SHA-256; stored as `<id>-<hash>.<ext>`, never under its original name | 200 `{statementId, fileKept}` | `file-mismatch`, `no-vault`, `payload-too-large` |
| `GET` | `/api/statements/{id}/file` | Whether a copy is kept | 200 `{statementId, fileKept}` | — |
| `GET` | `/api/imports/settings` | What the Import tab does after a successful import: `afterImport` `ASK` (the default), `KEEP`, `DELETE`, `BOTH` or `LEAVE` | 200 | — |
| `PUT` | `/api/imports/settings` | `{afterImport}` | 204 | — |
| `GET` | `/api/unparsed-uploads/{id}` | One unparsed upload with its `state` (OPEN, RESOLVED, DISMISSED) | 200 | — |
| `POST` | `/api/unparsed-uploads/{id}/dismiss` | Dismiss an open unparsed upload | 200 | `already-resolved` |
| `GET` | `/api/transfers` | List transfer links, newest first; `?status=MATCHED\|UNMATCHED`, `?confirmed=true\|false`, `?accountId=` filter | 200 | — |
| `GET` | `/api/transfers/{id}` | One link with both sides | 200 | — |
| `POST` | `/api/transfers` | `{outTxnId, inTxnId}` links two txns by hand; one of them marks a one-sided transfer | 201, `Location` | `transfer-invalid`, `transfer-conflict` |
| `POST` | `/api/transfers/{id}/confirm` | Mark a link as looked at (idempotent) | 200 | — |
| `DELETE` | `/api/transfers/{id}` | Unlink; a MATCHED pair is remembered as rejected | 204 | — |
| `POST` | `/api/transfers/join` | `{outLinkId, inLinkId}`: join two one-sided links into one confirmed link | 201, `Location` | `transfer-invalid`, `transfer-conflict` |
| `POST` | `/api/transfers/join/dismiss` | `{outLinkId, inLinkId}`: dismiss that possible match (records the pair as rejected) | 204 | `transfer-invalid`, `transfer-conflict` |
| `POST` | `/api/transfers/detect` | Run detection now | 200 `{linksCreated, unmatchedCompleted, groupsForReview}` | — |
| `POST` | `/api/transactions/{id}/not-transfer` | Mark a txn not a transfer: removes its link (rejecting a MATCHED pair), excludes it from detection, and clears a rule or AI category of Transfer kind (a category you set stays) | 200 `{txnId, transferExcluded, removedLinkId}` | — |
| `DELETE` | `/api/transactions/{id}/not-transfer` | Undo it; the next detection run may link the txn, and the next rules pass may categorize it | 204 | — |
| `GET` | `/api/review-queue` | Everything waiting for the user, across accounts; `?kind=`, `?accountId=` filter. See [Review queue](#review-queue) | 200 | — |
| `GET` | `/api/transactions` | List txns, newest first, paged (`?page=`, `?size=` up to 200); filters `accountId`, `statementId`, `categoryId`, `uncategorized`, `source=RULE\|AI\|USER`, `isTransfer`, `from`, `to`, `merchant`, `noMerchant` (only txns without a merchant), `taxDeductible`, `taxType`, `hasReceipt` (with or without a receipt), `receiptWords` (only txns whose receipt text matches these words, at most 60 characters: every word on some line as a whole word or a close spelling; the list is then best match first and each item carries `receiptLine`, the line that matched; not with `hasReceipt=false`) | 200 `{items, page, size, total}` | — |
| `GET` | `/api/transactions/uncategorized-merchants` | The txns without a category, one row per merchant (`merchant`, null for those without one; `count`, `firstDate`, `lastDate`), most txns first, paged (`?page=`, `?size=` up to 200): the review list on years of data | 200 `{items, page, size, total, transactions}` | — |
| `PUT` | `/api/transactions/merchant-category` | `{merchant, categoryId}`: one category for every uncategorized txn of a merchant. It is the correction below, once for each direction the merchant has uncategorized txns in: your category on the newest one, the merchant's correction rule, and the rules run, so the rest and future ones follow. The rule is never made from a txn marked not a transfer | 200 `{merchant, categoryId, categorized, left}` | `category-invalid` |
| `PUT` | `/api/transactions/{id}/tax-mark` | `{taxType, note?}`: mark the txn tax deductible (ACC-02), your own judgment; answers the txn. `taxType` is one of `CHARITABLE_DONATION`, `MEDICAL`, `BUSINESS_EXPENSE`, `HOME_AND_PROPERTY`, `EDUCATION`, `TAXES_PAID`, `OTHER`; the note is at most 200 characters. |
| `DELETE` | `/api/transactions/{id}/tax-mark` | Remove the txn's mark; under a rule for its merchant it stays unmarked. Answers the txn. |
| `PUT` | `/api/transactions/merchant-tax-mark` | `{merchant, taxType, note?}`: mark every txn of the merchant, in both directions, and make the rule that marks its future imports. Txns you set one by one are kept. Answers `ruleAction`, `marked`, `keptYours`. |
| `DELETE` | `/api/transactions/merchant-tax-mark?merchant=` | The undo: deletes the merchant's rule and the marks it made; marks you set one by one stay. Answers `ruleRemoved`, `unmarked`, `keptYours`. |
| `GET` | `/api/tax/export?year=` | The year's marked txns as `tax-deductible-<year>.csv`: date, merchant, amount (signed), account, type, note, statement; then the totals per type and for all types, summed in SQL. With `&format=zip`, `tax-deductible-<year>.zip`: that CSV with a `Receipts` column naming each row's files, and a `receipts/` folder with them, each named `<date>_<merchant>_<amount>.<ext>`. |
| `POST` | `/api/transactions/{id}/receipts` | Multipart `file`: attach one receipt (ACC-03). 201 with its metadata. The kind is decided from the bytes (JPEG, PNG, HEIC or PDF; anything else 415 `unsupported-receipt`), images lose their embedded metadata, and the file is stored in the vault under a generated name. 409 `too-many-receipts` past 10, 413 over 10 MB, 507 `vault-full` when it would not fit, 409 `no-vault` with the vault off. |
| `GET` | `/api/transactions/{id}/receipts` | The txn's receipts, oldest first: `id`, `name` (the uploaded name, for display), `kind`, `sizeBytes`, `size` (as text), `shownInline` (an image, or a HEIC with a preview), `createdAt`, `hasPreview`, and where reading its text stands: `textState`, `textNote` (why it failed or was not read, as a sentence), `textRetryable`, `textReadAt`, `textReader`. Never the text. |
| `GET` | `/api/transactions/{id}/receipts/{receiptId}/file` | The stored bytes, always `Content-Disposition: attachment` with a generated name, one of four fixed content types, `nosniff` and `Content-Security-Policy: default-src 'none'; sandbox`. 404 for a receipt of another txn. `?preview=true`: a HEIC's JPEG preview instead (`image/jpeg`), 404 when it has none. |
| `GET` | `/api/transactions/{id}/receipts/{receiptId}/text` | The text read from the receipt on this computer: `state`, `text` (the lines as read, one per line; null unless `READ`), `readAt`, `reader`. `Cache-Control: no-store`. The only response that carries receipt text. |
| `POST` | `/api/transactions/{id}/receipts/{receiptId}/text/retry` | Queues a failed reading again and answers the receipt as it now stands. A receipt in any other state is left as it is. |
| `DELETE` | `/api/transactions/{id}/receipts/{receiptId}` | Deletes the receipt and its file. 204. |
| `GET` | `/api/receipts/storage` | Room in the vault: `totalBytes`, `usedBytes`, `freeBytes`, the receipts' `receiptCount` and `receiptsBytes`, each also as text; `vault: false` with the vault off. |
| `GET` | `/api/mcp/status` | The MCP server's switch, from the computer only: `allowed` (`finalysis.mcp.allowed`), `enabled`, `enabledAt`, `endpoint`, `address` (where a client on this computer finds it), `lastCallAt`, `refusedSinceSeen`. Never the token | 200 | `local-only` |
| `POST` | `/api/mcp/enable` | Turn the MCP server on, from the computer only. Makes a new token and returns it **once**, with `Cache-Control: no-store`; only its SHA-256 is stored, and a token made earlier stops working. Settings' "New token" is this request | 200 `{enabled, enabledAt, endpoint, address, token}` | `local-only`, `mcp-not-allowed` |
| `POST` | `/api/mcp/disable` | Turn it off and forget the token | 200 (the status) | `local-only` |
| `GET` | `/api/mcp/calls?client=&unnamed=&tool=&page=&size=` | The MCP call log, newest first, a page at a time (`page` from 1; `size` 1 to 200, default 50), filtered by a client's exact name (`unnamed=true` for clients that sent none) and by tool: `calledAt`, `clientName` (the client's `User-Agent`; `clientNameIs` is `SELF_REPORTED`), `tool`, `arguments` (cut to 4,000 characters, `argumentsCut`), `status`, `resultBytes`, `embeddingRequest` | 200 `{clientNameIs, calls, page, pages, size, total, previousPage, nextPage}` | `local-only` |
| `GET` | `/api/mcp/calls/summary` | The counts above the log, from SQL: `callsToday` (`day`, since midnight here) and `callsLast30Days`, in all and per client; the tools in the log; `lastCallAt` | 200 | `local-only` |
| `DELETE` | `/api/mcp/calls` | "Clear log": deletes every recorded call. The refused requests stay | 204 | `local-only` |
| `GET` | `/api/mcp/refusals?page=&size=` | The requests the MCP server refused, newest first: `refusedAt`, `reason`, `clientName`; `kept` is the most the app keeps (1,000) | 200 `{clientNameIs, refusals, page, pages, size, total, previousPage, nextPage, kept}` | `local-only` |
| `POST` | `/api/mcp/refusals/seen` | The list was opened: `refusedSinceSeen` counts from now | 204 | `local-only` |
| `DELETE` | `/api/mcp/refusals` | Deletes every refused request | 204 | `local-only` |
| `POST` | `/mcp` | The MCP server itself (JSON-RPC, stateless streamable HTTP), not part of the app's API: see [MCP server](#mcp-server). `GET` and `DELETE` answer 405 | 200 (JSON-RPC), 202 (a notification) | `local-only`, `origin-refused`, `mcp-off`, `token-refused`, `method-not-allowed`, `vault-locked` |
| `GET` | `/api/transactions/{id}` | One txn: merchant, category (`id`, `name`, `kind`), `categorySource`, the rule behind a RULE category, the model and confidence behind an AI one, `aiReviewReason`, `isTransfer`, `transferExcluded`, its `statement` (`{id, periodStart, periodEnd}`) and `sourceLine` (`{number, text}`) | 200 | — |
| `PUT` | `/api/transactions/{id}/category` | `{categoryId, applyToMerchant}`: set your category (USER). By default also creates or updates a correction rule for the merchant and direction, so its other txns follow (CAT-04) | 200 `{txn, ruleId, ruleAction, otherTxnsUpdated, otherTxnsKeptUser, otherTxnsKeptOtherRule}` | `category-invalid` |
| `DELETE` | `/api/transactions/{id}/category` | Clear your category; the rules run for the txn. `?removeRule=true` also deletes the merchant's correction rule and re-runs its rules | 200 `{txn, ruleId, ruleAction, otherTxnsUpdated}` | — |
| `GET` | `/api/categorization/rules` | Rules in winning order; `?source=SEED\|USER\|USER_CORRECTION`, `?active=`, `?categoryId=` filter | 200 | — |
| `GET` | `/api/categorization/rules/{id}` | One rule | 200 | — |
| `POST` | `/api/categorization/rules` | Create a USER rule, applied at once; `matchCount`, `winCount` and `shadowedBy` say what it does | 201, `Location` | `rule-invalid`, `category-invalid`, `rule-exists` |
| `PATCH` | `/api/categorization/rules/{id}` | Change a user rule; a seeded rule accepts only `active` | 200 | `rule-invalid`, `category-invalid`, `rule-exists`, `rule-seeded` |
| `DELETE` | `/api/categorization/rules/{id}` | Delete a user rule; its txns are re-evaluated | 204 | `rule-seeded` |
| `GET` | `/api/categorization/pending` | Counts only, nothing runs: `uncategorized` (txns without a category) and `waitingForAi` (those the next AI run would send: a merchant, not a transfer, not already left for review, not a person-to-person payment or held back by redaction). The Overview's notice reads it | 200 `{uncategorized, waitingForAi}` | — |
| `POST` | `/api/categorization/run` | Run every stage now. `?reclean=true` re-cleans merchants first, `?ai=false` skips the AI, `?force=true` asks the AI again for txns it answered or left for review | 200: rules-stage counts, an `ai` block (`status` `OFF` when AI is off), the chat search index refresh (`searchIndex`) and a `summary` counted in Java: `{categorized, toReview, heldBack, modelCalls, merchantsIndexed}` | — |
| `PUT` | `/api/accounts/{id}/closure` | `{closedOn}`: the account's last open day; coverage expects no statement after it (idempotent) | 200 | — |
| `DELETE` | `/api/accounts/{id}/closure` | Reopen the account (idempotent) | 200 | — |
| `GET` | `/api/analytics/months` | Month totals with coverage and data quality; `?from=&to=` (`yyyy-MM`), `?accountId=`. See [Analytics](#analytics) | 200 | — |
| `GET` | `/api/analytics/categories` | Money per bucket and category per month; `?from=&to=&accountId=&categoryId=&uncategorized=` | 200 | — |
| `GET` | `/api/analytics/accounts` | Each account's month totals; `?from=&to=` | 200 | — |
| `GET` | `/api/analytics/merchants` | Top merchants by `spent`, with the rest summed; `?from=&to=&accountId=&categoryId=&limit=` (10, at most 50) | 200 | — |
| `GET` | `/api/analytics/trends` | Month over month, trailing 3 and 6 complete months, year over year; `?month=&accountId=&categoryId=` | 200 | — |
| `GET` | `/api/analytics/transactions` | The txns behind any total, newest first, paged (`?size=` up to 200); `?month=` or `?from=&to=`, `bucket`, `measure=SPENT\|RECEIVED`, `accountId`, `categoryId`, `merchant`, `noMerchant`, `taxDeductible`, `taxType`, `hasReceipt`, `receiptWords` (what `list_transactions` and a citation filter by: matched more strictly than the Transactions tab's search, still newest first, and each item then carries `hasReceipt` and nothing else of a receipt) | 200 | — |
| `GET` | `/api/analytics/coverage` | Covered spans, gaps and flagged statements per account | 200 | — |
| `GET` | `/api/analytics/coverage/months` | Every month from the first covered day to the last with its coverage (`COMPLETE`, `PARTIAL`, `NONE`), oldest first; no totals, so it is not under the 24-month range limit. The month picker's list | 200 `{latestMonth, latestCompleteMonth, months}` | — |
| `GET` | `/api/analytics/recurring` | Monthly recurring charges; `?status=ACTIVE\|ENDED\|ALL&accountId=&limit=` (50, at most 100) | 200 | — |
| `GET` | `/api/dashboard` | The Overview in one read: `?month=` (default the latest); totals, changes from last month, six months of cash flow, spending slices (Other and Uncategorized included), newest alerts, recurring charges. Every figure equals its own endpoint's | 200 | — |
| `GET` | `/api/dashboard/details` | One Overview figure's panel: `?month=` with `categoryId`, `uncategorized=true` or `line=INCOME`; total, share, trailing average, six-month trend, top merchants, and the drill-down whose rows add up to it | 200 | — |
| `GET` | `/api/alerts` | Alerts with their basis, newest month first; `?from=&to=` (default the last 3 months), `type`, `accountId`, `includeDismissed`, `limit` (at most 100) | 200 `{items, counts, truncated, …}` | — |
| `GET` | `/api/alerts/{key}` | One alert, computed for its key's month | 200 | — |
| `PUT` | `/api/alerts/{key}/dismissal` | `{note?}`: dismiss a current alert (idempotent; the first time is kept, the note replaced) | 200 with the alert | — |
| `DELETE` | `/api/alerts/{key}/dismissal` | Undo a dismissal (idempotent) | 204 | — |
| `POST` | `/api/chat/conversations` | Start an empty conversation. See [Chat](#chat) | 201 `{id, createdAt}`, `Location` | — |
| `GET` | `/api/chat/conversations` | Conversations, newest activity first; `?page=&size=` (default 20) | 200 `{items: [{id, title, turns, totalCost, updatedAt}], page, size, totalPages}`; `totalCost` is the sum of its turns' estimated costs, null when none has a price | — |
| `GET` | `/api/chat/conversations/{id}` | One conversation with its turns (question, answer, grounding, citations re-resolved, limit, usage) | 200 `{id, title, totalCost, createdAt, updatedAt, turns}` | — |
| `DELETE` | `/api/chat/conversations/{id}` | Delete it with its turns and summary | 204 | — |
| `POST` | `/api/chat/conversations/{id}/turns` | `{message}` (1–1,000 characters): ask a question. With AI off, 503 before the conversation is looked up | 200 `{conversationId, turn, answer, answerSource, grounding, citations, dataNotes, tools, usage, limitHit, redactions}` | `ai-off`, `turn-in-progress`, `chat-budget`, `chat-busy`, `ai-unavailable` |
| `GET` | `/api/chat/usage` | Today's estimated chat spend (the figure the daily cap checks), the caps, the next reset, and this month's spend and question count | 200 `{day, spentToday, maxTurnCost, maxDailyCost, resetsAt, month, spentThisMonth, questionsThisMonth}` | — |
| `POST` | `/api/chat/summaries` | `{month?}` (`yyyy-MM`, default the latest complete month): the plain-English monthly summary (ANA-05); a Java template with AI off | 200 `{month, source: MODEL\|TEMPLATE, text, grounding, citations, dataNotes, usage}` | `chat-budget`, `ai-unavailable` |
| `POST` | `/api/chat/search-index/refresh` | Embed merchants and categories missing from the chat search index (capped per run) | 200 `{status, merchants, cached, embedded, calls, callsWithoutUsage, inputTokens, remaining}`; `status: OFF` with AI off | — |

- **Money is a string.** Every money field in a response is a JSON string with exactly two
  decimals (`"closingBalance": "4066.58"`), and money in a request must be such a string; a JSON
  number gets a 400 naming the field. JavaScript reads JSON numbers as binary floating point, which
  can lose cents.
- **Descriptions in responses.** Transfer and review-queue responses include each txn's
  `rawDescription`, because the user needs it to decide. It's the user's own data on a local API;
  logs and problem responses still never carry descriptions or amounts (SEC-10).
- **Strict bodies.** Request bodies reject unknown fields. `PATCH /api/accounts/{id}` accepts only
  `name`, so trying to change the type or last four digits returns a 400 that names the field.
  Accounts cannot be deleted.
- **Errors** are RFC 9457 problem details (`application/problem+json`). Validation errors add an
  `errors` list of `{field, message}`:

  ```json
  {
    "title": "Invalid request",
    "status": 400,
    "detail": "One or more fields are invalid",
    "instance": "/api/accounts",
    "errors": [
      { "field": "lastFour", "message": "must be exactly 4 digits" },
      { "field": "name", "message": "must not be blank" }
    ]
  }
  ```

### Error catalogue

Typed problems have a `type` of `urn:finalysis:problem:<name>`; the others use the default
`about:blank`. No problem response quotes file contents, descriptions, file names or account
numbers (SEC-10). Constraint names, SQL and stack traces are logged on the server and never
returned.

| Status | `type` | Meaning | What to do |
|---|---|---|---|
| 423 | `vault-locked` | The vault isn't unlocked: every endpoint answers this except `GET /api/status`, `/actuator/health` and the vault's setup, unlock, recover and lock. No `detail`, except on `/mcp`, where it tells an MCP client to unlock in the app | Unlock (`POST /api/vault/unlock`), or set up a new vault |
| 401 | `login-required` | On the phone's listener, without a session (or after it ended) | Log in (`POST /api/access/login`) |
| 403 | `lan-only` | Logging in from the computer: it needs no login | — |
| 403 | `local-only` | Changing phone access, or downloading its CA, from the phone; anything of the MCP server (`/api/mcp/*`, `/mcp`) from the phone or another address | Do it on the computer |
| 403 | `origin-refused` | A write from another web page's origin (on the phone: any but the listener's own); on `/mcp`, any request with an `Origin` header, the app's own page included | — |
| 404 | `no-certificate` | The CA before phone access was first turned on | Turn it on in Settings |
| 421 | `host-refused` | A `Host` header that isn't this machine's (DNS rebinding) | Use `localhost` or `127.0.0.1` |
| 404 | `mcp-off` | `/mcp` while the MCP server is off (the default) or forbidden by `finalysis.mcp.allowed=false` | Turn it on (`POST /api/mcp/enable`) |
| 401 | `token-refused` | `/mcp` without `Authorization: Bearer <token>`, or with a token that isn't the current one | Use the token `POST /api/mcp/enable` showed; turning it on again makes a new one |
| 405 | `method-not-allowed` | `GET` or `DELETE` on `/mcp`: the server is stateless, with no event stream and no session (`Allow: POST`) | Nothing: a client carries on with `POST` |
| 409 | `mcp-not-allowed` | Turning the MCP server on while `finalysis.mcp.allowed` is false | Remove the property |
| 401 | `wrong-password` | The vault password is wrong (unlock, password change) | Try again; after five wrong attempts in a row each attempt waits |
| 401 | `wrong-recovery-key` | The recovery key doesn't open this vault, or isn't a recovery key | Check the 13 groups; `O`/`0`, `I`/`L`/`1`, case and spaces don't matter |
| 429 | `too-many-attempts` | Five or more wrong passwords or recovery keys in a row; `Retry-After` gives the seconds to wait (30 s, doubling to 15 minutes; a success resets) | Wait, then try again |
| 409 | `file-mismatch` | The file sent to keep isn't the one the statement was imported from; nothing is stored | Choose the statement's own file |
| 409 | `no-vault` | Keeping a copy with the vault off (the plain dev database): there is no encrypted volume | Turn the vault on, or leave the file |
| 409 | `ai-busy` | Switching paths while a categorization run or a chat answer is still running after 60 s; nothing changed | Try again when it has finished |
| 409 | `selfhost-unavailable` | Start or Stop can't be done; `detail` says why: no `aws` profile (`SPRING_PROFILES_ACTIVE=aws`), no region, no server or two tagged, still stopping, the zone has no free capacity of its type (a stopped instance stays in its zone), or an IAM refusal | Follow the detail: wait and retry, recreate the server in another zone, or fix the IAM statements |
| 422 | `setting-invalid` | An auto-lock setting outside 1 to 240 minutes | Send a value in range |
| 422 | `password-rejected` | A new vault password under 12 or over 256 characters; one of the 1,000 most common passwords, once or repeated, with only digits or symbols added before or after (`dragondragon`, `!!monkey2024`); or, at password change, one containing an account's name or institution (four letters or more, ignoring case, spaces and punctuation). Never quotes the password | Choose another password |
| 409 | `vault-state` | Setup on a vault that exists, unlock or recovery on one that isn't locked, password change while locked, or anything with the vault off | Read `GET /api/status` for the state |
| 503 | `vault-not-ready` | The startup check failed (`reason`: `postgres-missing`, `postgres-wrong-version`, `pgvector-missing`, `pgtrgm-missing`, `pgvector-wrong-version`, `launchd-conflict`, `postgresapp-conflict`, `port-in-use`); `detail` says what to do and names the installed and required versions | Fix it as the message says (see [The vault's Postgres](#the-vaults-postgres-phase-8)) and try again |
| 500 | `vault-file-damaged` | `vault-key.json` doesn't parse or names parameters outside the allowed range | Unlock with the recovery key (`POST /api/vault/recover`); it writes a new key file |
| 500 | `mount-failed` | The disk image didn't open; nothing changed | Check that the image is in the vault folder and not open elsewhere |
| 500 | `database-failed` | The image opened but the database didn't start, migrate or pass the schema check; the vault was locked again | Check the server log (step and exception class only) |
| 500 | `setup-failed` | Setup stopped partway; what it had made was removed | Try again; check the server log |
| 400 | — | Invalid field, unknown field (`"is not allowed"`), bad enum value (lists the allowed values), a JSON number for money, a balance form field with more than two decimals, an inverted period. `errors[]` names each field | Fix the named fields and resend |
| 400 | — | Malformed JSON, or a non-numeric id | Send valid JSON and numeric ids |
| 404 | — | Unknown id (`Account 42 not found`), or an account without a CSV mapping on `GET …/csv-mapping` | Check the id with `GET /api/accounts`; save a mapping first |
| 405, 415 | — | Wrong HTTP method, or a JSON/multipart body sent where the other is expected (Spring's own errors, same format) | Use the method and body type from the API table |
| 409 | — | A database constraint was violated; generic `detail` | Should not happen through the API; check the server log and report it |
| 409 | `account-exists` | `POST /api/accounts` for an account that exists: same institution (ignoring case and surrounding spaces), type and last four. `accountId` names it; no other account data is returned | Use that account (`GET /api/accounts/{accountId}`); rename it if the name is what should differ |
| 409 | `mapping-locked` | A used CSV mapping's fingerprint fields (sign, description columns, printed-date column) would change; `fields[]` lists them | If the change is intended, resend with `?confirmFingerprintChange=true`; overlapping re-imports will then add rows again and need review |
| 413 | `payload-too-large` | File over 10 MB | Export a shorter date range |
| 415 | `unsupported-format` | Disallowed extension, empty, ZIP/XLSX, saved web page, binary or invalid text, a PDF not named `.pdf` (or the reverse), or no parser recognizes the content | Download the statement as OFX, QFX or CSV |
| 422 | `pdf-encrypted` | The PDF needs a password to open | Download an unprotected copy, or use OFX/QFX/CSV |
| 422 | `pdf-too-complex` | The PDF is over the limits on pages, decoded size, glyphs, form nesting or extraction time | Download a shorter period, or use OFX/QFX/CSV |
| 409 | `already-imported` | This exact file was imported before; `statementId` names it | Nothing to do: open that statement |
| 422 | `parse-error` | A row or the file structure can't be read; `line` (and the column position for CSV) when known. Nothing was written | Check that the file wasn't edited or cut short and download it again. For CSV, check the mapping's `dateFormat`, amount columns and `skipRows` against the [preview](#preview); footer rows are a [known limitation](#known-limitations) |
| 422 | `account-mismatch` | The file's account type or last four digits differ from the account's | Upload it to the account it belongs to |
| 422 | `unsupported-currency` | The statement isn't in USD | Not supported yet |
| 422 | `mapping-required` | A CSV file for an account without a CSV mapping; `detail` points to the preview | Preview the file, check `suggestedMapping.mapping`, `PUT` it, import again |
| 422 | `mapping-mismatch` | The CSV file's columns differ from the mapping's; `preview` holds its headers, mapping status and a suggested mapping, no rows | Check it's the right account. If the bank changed its export, `PUT` the suggested mapping (confirm if locked fields change) |
| 409 | `mapping-changed` | The CSV mapping was saved while the file was being read; nothing was written | Import again |
| 422 | `ambiguous-format` | More than one parser claims the file: a detection bug, never guessed | Report it (with the file's format, not the file) |
| 409 | `not-reviewable` | `POST /api/statements/{id}/review` on a statement that isn't NEEDS_REVIEW | Nothing to review; only NEEDS_REVIEW statements are |
| 409 | `already-resolved` | Dismissing an unparsed upload that is already RESOLVED or DISMISSED; `detail` names the state | Nothing to do |
| 422 | `transfer-invalid` | A transfer action breaks a link rule: same account, wrong signs (out must be negative, in positive), amounts not equal and opposite, or no side given. `detail` names the rule, never an amount | Pick the right pair; amounts must match to the cent |
| 409 | `transfer-conflict` | A txn is already on a link (`linkId` names it), or a join names a link that is no longer one-sided with that side | Unlink first (`DELETE /api/transfers/{linkId}`); nothing is replaced silently. For a join, re-read the review queue |
| 422 | `rule-invalid` | A rule pattern is empty or over 200 characters once normalized, or a REGEX that doesn't compile. `field` names it; the pattern is never echoed | Fix the pattern |
| 422 | `category-invalid` | A correction or a rule names a category that doesn't exist | Pick one from `GET /api/categories` |
| 409 | `rule-exists` | An active user rule with the same field, match type, pattern and direction exists; `ruleId` names it | Change that rule instead |
| 409 | `rule-seeded` | Deleting a seeded rule, or changing anything on it but `active` | Deactivate it (`PATCH {"active": false}`), or write a user rule, which outranks every seed |
| 503 | `ai-off` | A chat turn with no AI profile. Checked before the conversation is looked up, so an unknown id is also 503 with AI off (404 with AI on). Nothing is stored, no call is made | Start the backend with `SPRING_PROFILES_ACTIVE=aws` |
| 409 | `turn-in-progress` | Another question in the same conversation is still being answered | Wait for it, then ask again |
| 429 | `chat-budget` | The day's estimated chat cost reached `max-daily-cost`; `resetsAt` says when (local midnight) | Wait, or raise the cap |
| 429 | `chat-busy` | Too many questions at once across conversations, for longer than the wait | Try again in a moment |
| 502 | `ai-unavailable` | The model call failed after the SDK's retries; a failed turn is stored with its error class only | Try again later |
| 500 | — | Unexpected error; generic `detail` | Check the server log (it holds no statement data) and report it |

## Importing statements

Upload one statement file per request to the account it belongs to. Supported: OFX
1.x/2.x, QFX and CSV. **PDF support is partial:** a PDF is accepted and checked, but none is
imported; the PDF parsers ([Phase 3b](docs/plans/phase-3b.md), paused) and OCR are later,
aspirational enhancements ([roadmap](docs/plans/roadmap.md#later-enhancements)), not part of the POC. A layout no parser recognizes becomes an
**unparsed upload** (202 Accepted, `Location: /api/unparsed-uploads/{id}`) that waits in the
[review queue](#review-queue), and the BoA checking layout, recognized but not yet readable, gets
`422 parse-error`. Uploading the same PDF again re-runs detection instead of `409 already-imported`. Optional form fields: `periodStart` and
`periodEnd` (ISO dates) replace the file's period; `openingBalance` and `closingBalance` are the
statement's balances as printed on paper, for files that don't carry them (card CSV exports), and
are checked against the rows (see [Reconciliation](#reconciliation)). If the file prints a
balance and the request disagrees, the file's value is kept and the check fails. Balances are
plain decimal text such as `1234.56`: at most two decimals, no exponent or thousands separator.

**After a successful import** (Phase 8), the Import tab asks what happens to the file, or applies the default set in
Settings → Statement files: **keep a copy in the vault** (the browser sends the same file again; it is stored
encrypted in the vault under its statement id and hash, never its original name, and deleted with its statement),
**delete the original**, **both**, or **leave it**. Deleting the original works only in Chrome and Edge, for a file
chosen with the app's own picker or dropped on it (the File System Access API): it is permanent, not to the Trash,
and is always confirmed first, even as the default. Other browsers say which file to delete yourself.

### Pipeline

```mermaid
flowchart TD
    upload["POST /api/accounts/{id}/imports<br/>multipart file + optional period and balances"] --> validate
    validate{"Validate<br/>account exists, request fields,<br/>≤ 10 MB, extension, sniffed as text or PDF"}
    validate -- fails --> e1["400 · 404 · 413 payload-too-large<br/>415 unsupported-format"]
    validate --> hash["SHA-256 of the bytes"]
    hash -- "hash already stored" --> e2["409 already-imported"]
    hash --> detect{"Detect by content<br/>OFX = definite, CSV = fallback"}
    detect -- "none / several" --> e3["415 unsupported-format<br/>422 ambiguous-format"]
    detect --> parse["Parse, outside any transaction<br/>CSV: with a snapshot of the account's mapping"]
    parse -- "bad row · no or other mapping" --> e4["422 parse-error<br/>422 mapping-required · mapping-mismatch"]
    parse --> match{"Account match<br/>currency, type, last four"}
    match -- differs --> e5["422 unsupported-currency<br/>422 account-mismatch"]
    match --> lock["One transaction, account row locked<br/>CSV: mapping still the parsed one?"]
    lock -- "mapping saved meanwhile" --> e6["409 mapping-changed"]
    lock --> dedup["Fingerprint each row<br/>skip rows already stored"]
    dedup --> save["Save statement + new rows<br/>first CSV import sets the mapping's usedAt"]
    save --> reconcile["Reconcile the parsed rows<br/>re-check a later statement waiting for this one"]
    reconcile --> summary["201 import summary<br/>IMPORTED · RECONCILED · NEEDS_REVIEW"]
    summary -. "after commit" .-> transfers["Transfer detection<br/>across every account"]
```

1. **Validate.** The account must exist and the request fields be well formed. At most 10 MB;
   the file name must end in `.ofx`, `.qfx`, `.csv`, `.txt` or `.pdf`; the bytes must be UTF-8 or
   windows-1252 text, or a PDF named `.pdf` (ZIP/XLSX, web pages and binary data are refused). The client's
   content type is ignored. Uploads are held in memory and discarded after parsing; only a
   SHA-256 hash, the file name and each row's source line are kept.
2. **Hash.** The same file again (same hash) is `409 already-imported` with the existing
   `statementId`.
3. **Detect and parse** by content, outside any database transaction. Any unreadable row fails
   the whole file (`422 parse-error`, with the line number); nothing is written. A CSV file is
   read with a snapshot of the account's mapping, taken just before parsing.
4. **Account match.** The file's currency, last four digits and account type must match the
   account when the file carries them.
5. **Save** in one transaction, with the account row locked so imports to one account run one
   at a time. A CSV import first checks that the mapping is still the one it parsed with (a
   mapping saved in the meantime is `409 mapping-changed`; retry), and the first import that
   uses a mapping sets its `usedAt`. Each row is fingerprinted from its raw values; rows already
   imported for this account are skipped as duplicates, so re-importing a period or an
   overlapping export adds only rows that are new.
6. **Reconcile** the rows parsed from the file against the balances (see
   [Reconciliation](#reconciliation)), then answer with the import summary.
7. **Detect transfers** once the import has committed, in a transaction of its own (see
   [Transfers](#transfers-and-the-review-queue)). A detection failure is logged and never undoes the
   import; the next run catches up. Links are read with `GET /api/transfers`.

### Walkthrough

**OFX or QFX.** Download the statement as OFX/QFX (often called "Quicken" or "Money") and upload
it. Nothing else is needed: the file names the account, the period and the closing balance.

```sh
curl -F file=@sample-data/ofx/northfield-checking_2026-04.ofx http://localhost:8080/api/accounts/1/imports
```

```json
{
  "statementId": 1, "parser": "ofx", "periodStart": "2026-04-01", "periodEnd": "2026-04-30",
  "openingBalance": null, "closingBalance": "4066.58",
  "parsed": 10, "inserted": 10, "duplicates": 0, "status": "IMPORTED", "balanceCheck": "UNVERIFIED",
  "warnings": ["balance unverified: nothing to check the rows against (send openingBalance and closingBalance, or import the previous statement)"]
}
```

The first statement of an account is `IMPORTED`: OFX prints only the closing balance, so there is
nothing to check it against yet. Importing May then checks April's closing + May's rows = May's
closing and gives `RECONCILED`; importing them in the other order works too (late arrival).

**CSV.** CSV exports differ by bank, so the account needs a column mapping, saved once:

```sh
# 1. Preview: how the file will be read, plus a suggested mapping. Writes nothing.
curl -F file=@sample-data/statements/apex-visa_2026-04.csv \
     http://localhost:8080/api/accounts/3/imports/preview > preview.json

# 2. Check suggestedMapping (confidence MATCHED / GUESSED / MISSING, notes), edit if needed, save it.
jq .suggestedMapping.mapping preview.json > mapping.json
curl -X PUT http://localhost:8080/api/accounts/3/csv-mapping \
     -H 'Content-Type: application/json' -d @mapping.json

# 3. Import. A card CSV has no balances, so send the ones printed on the statement.
curl -F file=@sample-data/statements/apex-visa_2026-04.csv \
     -F openingBalance=-842.17 -F closingBalance=-242.32 \
     http://localhost:8080/api/accounts/3/imports
```

Later CSV imports of the account reuse the mapping. Without one, an import is
`422 mapping-required`; a file whose columns differ from the mapping's is
`422 mapping-mismatch`, with the file's headers and a suggested mapping (no data rows). A CSV file
without rows imports as an empty statement when the request gives both `periodStart` and
`periodEnd`. A CSV with a balance column (Northfield) reconciles row by row without sending
balances.

**Statuses.**

| `status` | `balanceCheck` | Meaning | What to do |
|---|---|---|---|
| `RECONCILED` | `PASSED` | At least one balance check ran, all passed, and nothing needs review | Nothing |
| `IMPORTED` | `UNVERIFIED` | Saved, but no check could run (no balances, no adjacent earlier statement); warning `balance unverified: …` | Send `openingBalance` and `closingBalance` next time, or import the previous statement: an OFX statement is re-checked when its predecessor arrives |
| `NEEDS_REVIEW` | any | Saved with the reasons in `warnings` | Read the warnings (`GET /api/statements/{id}`) |

**What lands in review.** `NEEDS_REVIEW` whenever any of these happened; it wins over
`RECONCILED`:

- a balance check failed (see [Reconciliation](#reconciliation));
- the parser warned, for example an OFX `TRNTYPE` that contradicts the amount's sign;
- rows are dated outside the statement period (for example after a `periodEnd` override); they
  are imported anyway, never dropped;
- the period overlaps an earlier statement of the account and the import added rows
  (`period overlaps statement 7`). A re-import that adds nothing only gets the informational
  warning `period overlaps statement 7; no new rows`, which doesn't block `RECONCILED`;
- the account mixes import formats (`account mixes import formats (...)`, see
  [Known limitations](#known-limitations));
- a new row reuses an OFX `FITID` that the account already has under different details. That row
  is inserted anyway, since dropping it could lose a real transaction, and flagged as a possible
  duplicate.

Statements needing review are listed per account by
`GET /api/accounts/{id}/statements?status=NEEDS_REVIEW`, and across accounts by the
[review queue](#review-queue) until you accept them (`POST /api/statements/{id}/review`) or delete
them. Everything is saved either way.
Warnings contain line numbers, counts, ids and balance-check amounts, never descriptions or
account numbers.

**Look-alike rows are kept.** Two purchases with the same amount at the same store on the same
day are both imported, and a refund is its own row. Deduplication only skips a row imported
before: rows are matched by their printed values plus an occurrence number within the statement
(the first identical row is 1, the next 2), so re-uploading a file finds every row again while two
real purchases stay separate.

### Reconciliation

Every import checks the statement's balances against **the rows parsed from the file**, duplicates
included (the rows it inserts skip duplicates, so they can't add up). Java `BigDecimal` does the
arithmetic. Each check runs when its inputs exist:

| Check | When | Rule |
|---|---|---|
| Request balances | both `openingBalance` and `closingBalance` sent | opening + rows = closing |
| Balance column | the CSV mapping has a balance column | each row's balance = the previous balance + its amount. Newest-first files (first date after the last) are checked in reverse. Opening = first balance − first amount, closing = last balance; a balance-only opening row and sent balances must agree with them |
| Continuity | a closing balance without an opening one (OFX `LEDGERBAL`) | the previous statement's closing + rows = closing, when the account's latest earlier statement ends the day before this one starts (or that day). The opening is then the previous closing; it is never derived from `LEDGERBAL` alone |
| Section totals | the file prints totals per section (PDFs, Phase 3b) | each total = the sum of its section's rows; a total for a section without rows must be 0 |
| Printed balances | the file prints both balances (PDFs) | opening + rows = closing |

The outcome is `balanceCheck`: `PASSED` (at least one check ran, all passed → `RECONCILED`),
`FAILED` (→ `NEEDS_REVIEW`) or `UNVERIFIED` (none could run → `IMPORTED` with a
`balance unverified` warning). A failed check adds a warning with the check, the expected amount
(what the arithmetic gives), the actual one (as printed or sent) and the difference:

```
reconciliation failed: continuity: statement 7's closingBalance + rows = closingBalance: expected 8236.77, actual 8246.77, difference 10.00
reconciliation failed: balance column, line 5: expected 2458.91, actual 2459.91, difference 1.00
```

Failing balance-column rows are listed up to 10, then counted. Amounts in warnings go back to
the user only and are never logged.

**Late arrivals.** OFX statements imported out of order still reconcile: when May arrives first,
it is unverified; when April arrives, May's continuity check runs again in the same transaction,
and May becomes `RECONCILED` (with April's closing as its opening) or `NEEDS_REVIEW`. A May that
needs review for another reason stays `NEEDS_REVIEW`.

**Statements.** `GET /api/accounts/{id}/statements` lists an account's statements, newest period
first, with `id`, `parser`, `periodStart`, `periodEnd`, `openingBalance`, `closingBalance`,
`status`, `balanceCheck`, `parsedCount` (rows in the file), `transactionCount` (rows it owns),
`warningCount` and `importedAt`. `?status=NEEDS_REVIEW` (or `IMPORTED`, `RECONCILED`) filters.
`GET /api/statements/{id}` adds the warnings. Both show `reviewedAt` once a NEEDS_REVIEW statement
is accepted; if a late arrival's re-check then adds a warning, `reviewedAt` is cleared and the
statement is back in the review queue.

### Preview

`POST /api/accounts/{id}/imports/preview` takes the same multipart `file` and runs the same upload
checks, detection and parsing as an import, but writes nothing. An OFX/QFX file returns
`format`, `periodStart`, `periodEnd` and `transactionCount`. A CSV file returns how it will be
read, with a suggested mapping unless the saved one already matches:

```json
{
  "format": "csv", "delimiter": ",", "encoding": "UTF-8", "skipRows": 0,
  "headers": ["Transaction Date", "Post Date", "Description", "Category", "Amount"],
  "rows": [["2026-04-03", "2026-04-04", "AMZN MKTP US*7ETP43", "Merchandise", "66.43"], "…"],
  "mappingStatus": "NONE",
  "suggestedMapping": {
    "mapping": { "headers": ["…"], "dateColumn": "Transaction Date", "postDateColumn": "Post Date",
                 "dateFormat": "yyyy-MM-dd", "descriptionColumns": ["Description"],
                 "amountMode": "SINGLE", "amountColumn": "Amount", "sign": "INVERTED", "…": "…" },
    "confidence": { "dateColumn": "MATCHED", "dateFormat": "MATCHED", "postDateColumn": "MATCHED",
                    "descriptionColumns": "MATCHED", "amountColumn": "MATCHED", "sign": "GUESSED" },
    "notes": ["sign: 6 of 7 amounts are positive, so purchases look positive (INVERTED)"]
  },
  "signExample": { "row": 1, "description": "AMZN MKTP US*7ETP43", "amount": "66.43",
                   "asIs": "MONEY_IN", "inverted": "MONEY_OUT" }
}
```

- `rows` are the first 10 data rows. `mappingStatus` is `NONE` (no mapping), `MATCHES` (the saved
  mapping reads this file) or `MISMATCH`.
- `signExample` comes only when the suggested sign is `GUESSED`: the first row with a non-zero amount, read by the
  importer's amount reader with each sign (the amount without its sign; `asIs` and `inverted` say which way the money
  moves). The Import tab asks "Purchases are negative/positive in this file" with it instead of saving the guess.
- **Detection** finds the table even below a preamble (summary lines, a summary block with its
  own header, blank lines). Among the runs of consecutive records sharing one column count of 2
  or more (blank lines skipped), starting within the first 100 lines, with `,` `;` tab or `|`,
  the run with the most records is the table; a tie goes to the later run. Its first line
  becomes `skipRows`, counting blank lines. A table shorter than a summary block above it is
  found at the block: check `skipRows` in the preview. The encoding is UTF-8 when the bytes are
  valid UTF-8, else windows-1252.
- **Suggestions** are plain Java, no AI. Headers match known names ignoring case, spaces and
  punctuation (`Trans. Date`, `Posting Date`, `Merchant Name`, `Debit`/`Credit`, `Money Out`,
  `Running Balance`, `Running Bal.`, `Bal`, `Check No`, …). With both a transaction and a post date, the post date is
  the printed date. The date format is the first of `MM/dd/yyyy`, `M/d/yyyy`, `yyyy-MM-dd`,
  `dd-MMM-yyyy`, `MM/dd/yy`, `dd/MM/yyyy` that reads every date in the file; if another one also
  does but gives different dates (04/05 as April 5 or May 4), the US format is picked with an
  "ambiguous date format" note. A card account with one amount column gets `INVERTED` when most
  amounts are positive. Each field is `MATCHED`, `GUESSED` or `MISSING`; `mapping` is a ready
  `PUT` body, and nothing is saved until you send it.
- The preview contains file contents, so it is returned to the uploader only and never logged.

### CSV mappings

CSV exports differ by bank, so each account saves one column mapping, which every CSV import of
that account uses. The [preview](#preview) suggests one; this is what the Apex Visa export needs:

```sh
curl -X PUT http://localhost:8080/api/accounts/3/csv-mapping -H 'Content-Type: application/json' -d '{
  "headers": ["Transaction Date", "Post Date", "Description", "Category", "Amount"],
  "dateColumn": "Transaction Date", "dateFormat": "yyyy-MM-dd", "postDateColumn": "Post Date",
  "descriptionColumns": ["Description"],
  "amountMode": "SINGLE", "amountColumn": "Amount", "sign": "INVERTED"
}'
```

| Field | Notes |
|---|---|
| `headers` | The file's header names (from the preview). Required with a header row; every column below must be one of them, exactly, and the server computes `headerSignature` from them. |
| `headerRow`, `columnCount` | `headerRow` defaults to `true`. Without a header row, columns are zero-based indexes written as strings (`"0"`), checked against `columnCount`. |
| `delimiter`, `encoding`, `skipRows` | Defaults `,`, `UTF-8`, `0`. The delimiter is one character (not `"` or a line break); the encoding is `UTF-8`, `windows-1252` or `ISO-8859-1`; up to 100 lines are skipped before the header. |
| `dateColumn`, `dateFormat`, `postDateColumn` | A strict pattern with a year, month and day, such as `MM/dd/yyyy` or `dd-MMM-yyyy`. The post date is optional. |
| `descriptionColumns` | One to ten columns, joined in this order with one space. |
| `amountMode` | `SINGLE` with `amountColumn`, or `DEBIT_CREDIT` with `debitColumn` and `creditColumn` (and no `amountColumn`). |
| `sign` | `AS_IS` or `INVERTED` (the file prints money out as positive). Required for credit card accounts, `AS_IS` by default otherwise. |
| `balanceColumn`, `checkNumberColumn` | Optional. With a balance column, a row with a valid date and a balance but no amount (blank amount, or blank debit and credit) is a balance-only row, not a transaction: the oldest row (the first, or the last in a newest-first file) is the statement's opening balance; anywhere else it is skipped with a warning naming its line. Judged by the cells alone, never the description. Without a balance column, an empty amount is a `parse-error`. |

A column can serve only one role. Errors are 400s naming the field (`descriptionColumns[1]`), never
the column names themselves. The response echoes the mapping with `headerSignature`, `usedAt`,
`createdAt`, `updatedAt` and `warnings`.

**Fingerprint lock.** CSV rows are fingerprinted from the printed date, the description columns
and the sign-normalized amount. Once an import has used the mapping (`usedAt` is set), changing
those inputs would give earlier rows new fingerprints, and an overlapping re-import would add them
again. So these fields are locked:

- `sign`;
- `descriptionColumns`: which columns, and their order;
- the printed-date column: `postDateColumn` when present, otherwise `dateColumn`.

Locked values are compared exactly, so renaming one of these columns also counts. A `PUT` that
changes one returns `409 mapping-locked` with `fields` listing them. Repeating it with
`?confirmFingerprintChange=true` saves the change, and the response warns that future imports
overlapping earlier statements will produce new fingerprints and land in `NEEDS_REVIEW`.
Everything else stays editable after use, because it only locates or parses values: other
columns (amount, debit and credit, the transaction date when a post date is mapped), the amount
mode, `dateFormat`, `delimiter`, `encoding`, `headerRow`, `skipRows`, the balance and check-number
columns, and the header signature.

### Known limitations

- **One format per account.** Duplicates are recognized only within one format: the same
  transaction exported as CSV and as OFX has different descriptions and dates, so it would be
  imported twice. Pick one format per account; an import that mixes formats on an account is
  flagged for review.
- **Footer rows in CSV.** A trailing total or footer row (`Total,,1234.56`) fails the import with
  `422 parse-error` at that line. Remove it before importing; a `skipFooterRows` mapping option
  will be added if a real bank export needs it.
- **CSV fingerprints use the sign-normalized amount**, not the printed one: files with separate
  debit and credit columns have no single printed signed amount. The mapping lock protects this;
  changing a locked field with confirmation gives later rows new fingerprints, so an overlapping
  re-import adds them again and needs review.
- **Institutions that reissue FITIDs.** Deduplication uses printed values, not the OFX `FITID`,
  so a reissued id doesn't duplicate a row. The flip side: the possible-duplicate check (a known
  `FITID` with new details) only helps where ids are stable. At an institution that reissues them,
  a row whose printed details changed between downloads is imported again without a flag.
- **Descriptions may contain identifiers.** Descriptions are stored exactly as printed (they feed
  the fingerprint), so a full account number in an OFX `NAME`/`MEMO`, a masked number in a
  transfer description or a person's name in a Zelle payment stays in `raw_description`. They are
  never logged or returned in errors, and redacted before any cloud call (SEC-08, see
  [What leaves the machine](#what-leaves-the-machine)).
- **File bytes are discarded** after parsing unless you keep a copy in the vault (Phase 8, below). Only
  the hash, the file name and each row's source line are kept with the statement; a kept copy is not
  re-parsed or downloadable from the app yet.
- **Deleting a statement doesn't re-run its successor's continuity check**, which may have used it as
  the predecessor; the successor keeps its stored result.
- **Not yet:** PDF statement parsing (partial: PDFs are checked but not imported; a later, aspirational
  enhancement), non-USD statements. Transfer limitations are listed under
  [Transfers](#transfer-limitations).

## Transfers and the review queue

Requirements ING-05, ING-07, ING-13 and GR-04; the design is in
[docs/plans/phase-3c.md](docs/plans/phase-3c.md).

### Transfers

A transfer moves money between two of the user's own accounts: checking to savings, or a card
payment. It is neither spending nor income, so its rows must never count in spending totals
(Phase 5 analytics filter on `txn.is_transfer`).

- **A transfer is a row in `transfer_link`**, and `txn.is_transfer` is true exactly when the txn is
  on one, either side, whatever the link's status. A database trigger keeps the flag in step on
  every path, including links removed when a statement is deleted.
- **Link states:**

  | `status` | `method` | `confirmedAt` | Meaning |
  |---|---|---|---|
  | MATCHED | AUTO | null | Found by detection, not yet looked at |
  | MATCHED | AUTO | set | Found by detection, confirmed by the user |
  | MATCHED | USER | set | Linked by hand |
  | UNMATCHED | USER | set | One side only: a transfer to or from an account that isn't in the app |

**Detection** runs after every successful import and every statement delete (once the change has
committed), and on demand with `POST /api/transfers/detect`. It covers every account, so a card
statement imported a month after the checking one is picked up by its own import. An out txn and an
in txn are a **candidate pair** when all of these hold:

| # | Rule |
|---|---|
| 1 | The out side is negative and the in side is exactly the opposite amount, to the cent |
| 2 | They are in different accounts |
| 3 | Their effective dates (`post_date`, else `txn_date`) are at most `finalysis.transfers.window-days` apart, either way (default **5**, allowed 0–14) |
| 4 | Money out of checking or savings, into checking, savings or a credit card. Card → anything (cash advances, balance transfers) is left to a manual link |
| 5 | Neither row is in a FEE or INTEREST section |
| 6 | Neither row is marked not-a-transfer, and the pair wasn't rejected by the user |
| 7 | Neither row is on a link, except the present side of a one-sided link |

Candidate pairs form connected groups, each resolved on its own:

- **One out, one in:** linked (MATCHED, AUTO, unconfirmed).
- **k outs on one account and k ins on one account** (two $250 transfers to savings in one week):
  paired in date order, if every resulting pair is itself a candidate.
- **Anything else** (−200.00 on checking with +200.00 on savings *and* +200.00 on the card): **no
  link.** The group goes to the review queue, and its rows stay `is_transfer = false` until the user
  picks the pair.

Detection is idempotent and **never changes an existing link**, except completing a one-sided link
whose counterpart has arrived (below). Detection and every transfer action take one advisory lock,
so they never interleave.

**Detection never reads descriptions.** Core detection uses only amounts, signs, accounts and
their types, `source_section` (FEE and INTEREST), dates, and the link, rejection and exclusion
state. Its SQL selects ids, account ids and dates, never a text column, so it works the same for
every bank. Tests enforce it: the full sample set imported a second time with every description,
file name and account name replaced by random text gives identical links, and each query has a
scramble test of its own. Descriptions shape transfers only through categorization (Phase 4), which
may *suggest* a one-sided transfer but never links anything itself.

**One-sided transfers.** A payment to a card that isn't in the app has no counterpart, so detection
can't tell it from an ordinary $1,200 payment, and it counts as spending until you mark it:
`POST /api/transfers` with only `outTxnId` (or only `inTxnId`) creates an UNMATCHED, USER link. If
the counterpart arrives later (you add the account and import its statements), detection completes
the link when exactly one candidate matches; it becomes MATCHED, AUTO and unconfirmed, since the
pairing is new. Two one-sided links that would match each other are never joined automatically:
the review queue lists them as a possible match.

**Your decisions stick.**

| Action | Effect |
|---|---|
| `POST /api/transfers/{id}/confirm` | Marks a link as looked at |
| `DELETE /api/transfers/{id}` | Unlinks; a MATCHED pair goes into `transfer_rejection`, so detection never proposes it again (either txn can still match something else) |
| `POST /api/transactions/{id}/not-transfer` | Removes the txn's link (rejecting a MATCHED pair) and excludes it from detection. A rule or AI category of Transfer kind is cleared, and no Transfer rule or AI answer is applied to it again: it waits in the review queue (`NOT_TRANSFER_UNCATEGORIZED`) for your category, and that correction makes no merchant rule, since such descriptions are generic. `DELETE` on the same path undoes it, and the next detection run may link it |
| `POST /api/transfers` `{outTxnId, inTxnId}` | Links two txns by hand: different accounts, equal and opposite amounts, no window or account-type rule. It clears both txns' exclusion and the pair's rejection, since the explicit action wins. A txn already on a link is `409 transfer-conflict`: unlink first |

### Review queue

`GET /api/review-queue` lists everything waiting for the user, across accounts, newest first. It
is computed on every request from the same queries as detection, in one consistent snapshot, so
it can't go stale; nothing is stored.

```json
{
  "counts": { "statements": 1, "unparsedUploads": 0, "transferCandidates": 1,
              "competingCandidates": 0, "possibleMatches": 0, "suggestedOneSidedTransfers": 0,
              "aiCategoryReviews": 0, "notTransferUncategorized": 0 },
  "items": [
    { "kind": "TRANSFER_CANDIDATES", "key": "txn-81",
      "txns": [ { "id": 81, "accountName": "Checking", "amount": "-200.00", "rawDescription": "…", "…": "…" }, "…" ],
      "pairs": [ { "outTxnId": 81, "inTxnId": 82, "daysApart": 1 }, { "outTxnId": 81, "inTxnId": 83, "daysApart": 3 } ],
      "since": "…" },
    { "kind": "STATEMENT", "statementId": 7, "accountName": "Checking", "balanceCheck": "FAILED",
      "warnings": ["reconciliation failed: …"], "…": "…" }
  ]
}
```

- `?kind=` lists one kind; `counts` still counts every kind, for a badge. `?accountId=` keeps items
  that touch that account on any side (counts too); an unknown id gives an empty queue.
- Transfer items carry the txns as in `GET /api/transfers`, descriptions included.

| `kind` | Phase | Listed when | Resolve it with |
|---|---|---|---|
| `STATEMENT` | 3 | A NEEDS_REVIEW statement not yet reviewed | `POST /api/statements/{id}/review` (accept: status and warnings are kept), or `DELETE /api/statements/{id}` |
| `UNPARSED_UPLOAD` | 3 | A PDF no parser recognized, still open | `POST /api/unparsed-uploads/{id}/dismiss`, or upload it again once a parser exists |
| `TRANSFER_CANDIDATES` | 3 | A candidate group detection couldn't resolve (`pairs` lists the possible pairs) | Link the right pair (`POST /api/transfers`), or mark a txn not a transfer or one-sided |
| `COMPETING_CANDIDATE` | 3 | An unconfirmed AUTO link whose txn another, later txn would also match (`competitors`) | Confirm the link, or unlink it and run detection so the freed txn re-resolves, or mark the competitor not a transfer |
| `POSSIBLE_MATCH` | 3 | Two one-sided links, money out and money in, equal and opposite, in different accounts and within the window, not rejected | `POST /api/transfers/join` (one confirmed link replaces both) or `POST /api/transfers/join/dismiss` (the pair is rejected; both links stay) |
| `SUGGESTED_ONE_SIDED_TRANSFER` | 4 | A txn in a Transfer-kind category (from a rule, the AI or you) with no transfer link (CAT-08) | Mark it one-sided (`POST /api/transfers` with one side), link it, mark it not a transfer, or correct its category |
| `AI_CATEGORY_REVIEW` | 4 | The AI looked at the txn and left it uncategorized: `reason` is `LOW_CONFIDENCE` (below 0.80) or `INVALID_ANSWER` (CAT-02) | Give it a category (`PUT /api/transactions/{id}/category`) |
| `NOT_TRANSFER_UNCATEGORIZED` | 4 | A txn you marked not a transfer that has no category; no Transfer-kind rule or AI answer applies to it any more | Give it a category (that correction makes no merchant rule), or undo the mark |

Unconfirmed AUTO links are not queue items by themselves (every month's card payments would flood
it); list them with `GET /api/transfers?confirmed=false`. **Deleting a statement** removes its rows
and every transfer link on them (confirmed ones too; the response counts them), clears
`is_transfer` on the counterparts and re-runs detection, so they can match again. The file can then
be imported again, e.g. to the right account. An unparsed upload resolved by that statement stays
RESOLVED.

### Transfer limitations

- **One-sided transfers count as spending until you mark them.** Detection doesn't read
  descriptions; categorization suggests them in the review queue (`SUGGESTED_ONE_SIDED_TRANSFER`,
  CAT-08).
- **Coincidental pairs are linked.** A −42.00 purchase on checking and an unrelated +42.00 refund
  on a card within the window pass every rule. The link is AUTO and unconfirmed; unlinking it once
  rejects the pair for good.
- **Card → bank transfers** (cash advances, balance transfers) are never linked automatically.
- **Arrival order matters for ambiguity.** If one counterpart arrives first, its pair is linked;
  a second counterpart arriving later doesn't reopen the link but lists it as a competing candidate.
- **Deleting a statement drops confirmed links on its rows**; re-importing it recreates them
  unconfirmed.
- **Equal and opposite amounts only.** A wire with a fee deducted (−1,000.00 out, +985.00 in) can't
  be linked yet; that needs split transactions (ACC-02).
- An unparsed upload whose resolving statement was deleted before V11 reads as DISMISSED (it can't
  be told apart).

## Categorization

Requirements CAT-01 to CAT-05, CAT-08, SEC-01, SEC-02, SEC-08, AI-01, AI-03 and AI-06; the design is in
[docs/plans/phase-4.md](docs/plans/phase-4.md).

### How categorization works

Every txn goes through these stages in order. Stages 1–3 are plain Java and SQL and run synchronously
after each import (after transfer detection), so the import's response already has merchants and rule
categories. An import never fails because of categorization.

1. **Merchant cleaning.** The raw description is kept exactly as printed (it feeds the fingerprint);
   a cleaned copy goes to `txn.merchant`: processor prefixes, store numbers and reference tokens
   removed, upper case. Person-to-person payments also get a `counterparty`. The patterns are data in
   `merchant-cleaning.yml`, not code.
2. **Rules.** Merchant patterns (EXACT, PREFIX, CONTAINS or REGEX, optionally by direction) assign a
   category. Your rules and corrections outrank every seeded rule. Rules are recomputed on every
   pass, and a category you set (`USER`) is never overwritten.
3. **Merchant memory.** An uncategorized txn whose merchant and direction already have an AI answer
   reuses it, so a merchant goes to the model once.
4. **AI, only for what is left** (when AI is on). Each remaining merchant and direction becomes one
   item: the cleaned merchant and the latest amount, nothing else. The **redactor** strips account
   numbers, last fours, reference and confirmation numbers, emails, phone numbers, account and
   institution names and location tails; person-to-person payments are never sent. The **payload
   guard** then checks every outgoing string against an allowlist and drops anything that fails (fails
   closed, counted as `redactionBlocked`). Merchants go inside a delimited block as JSON-escaped data,
   never as instructions, and the answer must be a category from the list, for a key that was asked.
   Txns on a transfer link and txns you marked not a transfer are never sent.
5. **Review.** An answer at or above `min-confidence` (0.80 on Cloud, 0.85 on Self-hosted and Local; see
   [Corgi's three paths](#corgis-three-paths)) is applied as `AI`, with its model,
   confidence and prompt version. Below it, or after two invalid answers, the txn stays uncategorized
   and goes to the review queue (`AI_CATEGORY_REVIEW`). Your correction (`PUT …/category`) wins, and
   by default becomes a rule for the merchant, so its other txns follow.

Categorization also feeds the review queue with Transfer-kind txns that have no link
(`SUGGESTED_ONE_SIDED_TRANSFER`), and with txns you marked not a transfer that have no category
(`NOT_TRANSFER_UNCATEGORIZED`).

### Turning on cloud AI

Cloud is one of [Corgi's three paths](#corgis-three-paths), and the only one that sends anything to a third party.
It can be chosen in Settings → Corgi only when the backend runs with the `aws` profile (`SPRING_PROFILES_ACTIVE=aws`); without it, Settings offers
Self-hosted and Local, and `GET /api/status`'s `ai.available` doesn't list `CLOUD`:

```sh
cd backend && SPRING_PROFILES_ACTIVE=aws ./mvnw spring-boot:run
```

- Credentials come from the AWS CLI profile `finalysis` (override with `FINALYSIS_AWS_PROFILE`), in
  `~/.aws`, never in the repo or `.env`. Region `us-east-1`; models in
  `backend/src/main/resources/application-aws.yml` (Claude Haiku 4.5 for categorization, Titan Text
  Embeddings V2 for similar merchants and chat search, Claude Sonnet 4.6 for chat).
- **Chat model and cost.** Chat runs on Claude Sonnet 4.6, which on the Cloud path has limits of its own
  (`finalysis.chat.cloud-models` in `application.yml`): 24,000 input tokens a call, 80,000 a question and a
  `max-turn-cost` of 0.30 (dollars per question, estimated before each call). `max-daily-cost` is 1.00. Every
  other model on Cloud, and the Self-hosted and Local paths, keep the general limits, sized for a 16,384-token
  window: 13,000 a call, 40,000 a question, `finalysis.chat.max-turn-cost` 0.15. The budget option is
  Claude Haiku 4.5: set `finalysis.ai.roles.main` to `us.anthropic.claude-haiku-4-5-20251001-v1:0` and
  `finalysis.chat.max-turn-cost` to 0.05, about a third of the cost per question (dev run 5: both 56 of 58; holdout,
  Sonnet only: 56 of 58, see [Chat](#chat)). Change both together: startup refuses a model whose largest round would
  pass its turn limit (Sonnet's is 0.12375 at 24,000 a call).
- **The UI shows a banner** while cloud AI is on.
- **No call happens by itself.** `run-after-import` is false: run the AI with
  `POST /api/categorization/run`. Each run is capped (`max-items-per-run`, `max-embeddings-per-run`),
  and every call logs its token counts.

### What leaves the machine

The rule is SEC-01: redact before every call, and send only these fields. A guard checks every
outbound field and fails closed: a field it refuses is not sent, never repaired.

**Categorization** (built): only the redacted cleaned merchant and the amount, per item, plus the
category names; when similar-merchant examples apply, their redacted merchants and categories; and to
the embedding model, the redacted merchant alone. Never the raw description, account names or numbers,
counterparties, dates, balances or file contents.

**Chat** (built in Phase 6). A chat call may send:
- your question, with account names, institutions and last fours replaced by an alias (`CARD-1`),
  and emails, phone numbers, URLs, runs of 5+ digits, masked numbers and known person-to-person
  names removed;
- the recent questions and answers as shown, and a summary of older turns with every figure stripped;
- tool results limited to amounts, totals, percents and counts; dates and months; category, bucket
  and alert-type names; account aliases; and redacted merchants that pass the guard (others, and
  names that read like instructions or carry an amount, are sent as `MERCHANT WITHHELD`; the list is
  `backend/src/main/resources/chat/instruction-words.yml`);
- for meaning-based search, the redacted search words to the embedding model.

A tax question ("how much did I mark as deductible in 2024?") sends the same fields for the rows you marked, and
the filter the model asked for (`taxDeductible`, `taxType`). The note on a mark is never sent, and neither is a row's
type unless the question filtered by it.

Chat never sends account balances, account names, institutions, numbers or last fours, person names
the app knows, raw descriptions, statement line text, counterparties, check numbers, external ids,
fingerprints, or any database id or alert key (it uses per-question references instead). Citations
(the transactions and statement lines behind an answer) are resolved on your machine and never sent.
Field by field: `docs/plans/phase-6.md` §12. The redaction and guard code lives in `com.finalysis.ai.outbound`,
shared by categorization and chat and depending on neither.
`OutboundPayloadTest` captures every request a fake model receives and checks it field by field;
`PromptBuilderTest` and `AiCategorizerTest` check that a hostile description stays inert data and that a
model "obeying" it is rejected.

### Accuracy

Measured on synthetic sets with a frozen holdout (CAT-05). On the **holdout** (150 rows, evaluated
once): rules only **44.7%**; rules + AI **93.3%** overall, **97.9%** of the categorized rows right,
3 wrong and 7 left for review, for about $0.01. Details, the dev-set numbers and the method:
[Phase 4 categorization accuracy](docs/eval/phase-4-accuracy.md).

### Categorization limitations

- **A confident mistake isn't caught.** The 3 wrong holdout rows (a phone bill as Subscriptions
  instead of Utilities) were answered at 0.85–0.92; only your correction fixes them, and an AI answer
  is never revisited automatically.
- **Similar-merchant examples and direct assignment are unmeasured.** No eval item had an example
  above the similarity floor.
- **Merchant cleaning is US-shaped** (state codes, ACH formats); other countries need data in the YAML.
- **A rule matches by merchant, not amount**, and bank-provided categories are ignored.
- **A rule that wrongly gives a txn a Transfer category** takes it out of spending: analytics shows an
  unlinked Transfer-kind txn on its own line, not as spending (see [Counting rules](#counting-rules)).
  It is visible there and in the review queue until you resolve it.
- Titan embeddings use the AWS SDK's default retries, one merchant per call.

## Analytics

Requirements ANA-01 to ANA-04 and ANA-06 to ANA-08; the design is in
[docs/plans/phase-5.md](docs/plans/phase-5.md). **No AI anywhere:** SQL sums, Java divides
(`BigDecimal`, `HALF_EVEN`), and an ArchUnit rule (`NoAiInAnalyticsTest`) keeps the `analytics` and
`alert` packages away from Spring AI and the AI code.

**Verified against hand-labelled data.** On the sample data with the answer key's categories, every
analytics cell matches an independent oracle over `answer-key.csv`: **482 of 482 (100%)**, plus 318
drill-down cells, exactly the five expected alerts and exactly the eight recurring series. Details:
[Phase 5 totals against the answer key](docs/eval/phase-5-totals.md).

### What each endpoint answers

| Endpoint | Answers |
|---|---|
| `GET /api/analytics/months` | How much came in, went out and was saved each month? Income, spending, net, savings rate, the refunds, uncategorized and transfer lines, `netChange`, coverage and data quality. `?accountId=` for one account |
| `GET /api/analytics/categories` | Where did it go? Money per bucket and category, per month |
| `GET /api/analytics/accounts` | Which account? Each account's month totals; its `netChange` is its balance movement |
| `GET /api/analytics/merchants` | Who got the most? Top merchants by `spent`, with the rest summed so the list adds up to total spending |
| `GET /api/analytics/trends` | Is this month unusual? Per category and in total: the previous month, the change, the trailing 3 and 6 complete months, the same month last year |
| `GET /api/analytics/transactions` | Which txns make up this number? The drill-down behind any cell, each txn with its bucket; `total` equals the cell |
| `GET /api/analytics/coverage` | Which days do my statements cover? Covered spans, gaps and flagged statements per account |
| `GET /api/analytics/coverage/months` | Which months can I look at? Every month with its coverage, however many years; the totals stay limited to 24 months a request |
| `GET /api/analytics/recurring` | What am I subscribed to? Monthly charges per account and merchant |
| `GET /api/alerts` | What looks wrong? Rule-based alerts, each with the numbers that triggered it |

- **Ranges.** `from` and `to` are `yyyy-MM`. They default to the 6 months ending at the month of the
  last covered day, and a range is at most 24 months (a longer one is a 400 naming the field). `month`
  defaults to the latest complete month.
- **Unknown ids are 404s,** never an empty total, so "0.00 spent on account 99" can't be read as an
  answer. No statements at all is a 200 with nothing listed.
- **Bounded and read-only.** Every list has a limit (`truncated` says when it cut). Everything is
  computed on demand from `txn` in one read-only `REPEATABLE READ` transaction, so a month's figures
  and its flags come from one snapshot and are never stale. Only alert dismissals are stored.
- **Built for the chatbot.** The controllers only map HTTP onto services that take typed, bounded
  parameters, so Phase 6's tools will call the same methods with the same validation. A reflection test
  checks they're all `@Transactional(readOnly = true)`, and Postgres itself rejects a write inside one.
- Responses carry the cleaned merchant, never a raw description, counterparty or account number.

### Counting rules

Every txn is in exactly one bucket, decided by one SQL fragment (`TxnBucketSql`) that every total,
drill-down, trend and alert uses. The first rule that matches wins:

1. **On a transfer link** (matched, or marked one-sided): a linked transfer, in no total (GR-04).
2. **A Transfer category with no link:** an unlinked transfer. Also in no total: the money is still
   yours, and the usual case is a payment to a card that isn't in the app. It has its own line and
   waits in the review queue. Import the other account, mark it one-sided or correct its category,
   and it moves.
3. **Refunds & Rebates:** not income. It reduces spending and has its own `refunds` line, because the
   purchase it refunds can't be known. Move a refund to its expense category to net it there. The rule
   is data (V18's `category.spending_offset`), not a category name in code.
4. **An expense category:** spending, whatever the sign. A refund categorized as Shopping reduces
   Shopping, in the refund's own month; the purchase month is never restated.
5. **An income category:** income, whatever the sign.
6. **No category:** counted by sign, money out as spending and money in as income, on its own
   Uncategorized line with the number waiting for review. Leaving them out would understate spending
   by an amount nobody sees.

A txn you marked not a transfer counts like any other. The month is the calendar month of `txn_date`,
the purchase date: a card purchase on February 27 is February's even though it arrives with March's
statement. `net` is income + spending; the savings rate is net / income, with one decimal, and null
when income is 0 or less. Totals are signed (negative = money out); trends and alerts use positive
magnitudes named `spent` and `received`. Tested for every month and account: income + spending + both
transfer lines = the sum of every amount, so nothing can be dropped.

### Coverage and data quality

Each account is expected from the first day of its first statement to the last day any statement
covers, or to its `closedOn` once you close it (`PUT /api/accounts/{id}/closure`). A month is
`COMPLETE` when every expected account covers every day of it, `PARTIAL` when a day is missing, and
`NONE` when nothing covers it. A partial month's figures can still grow, so they're labelled, trailing
averages skip them, and trends default to the latest complete month.

Every month, for the household and for each account, carries `dataQuality`: the counted txns, the
uncategorized and review-pending counts and shares (by count, and uncategorized by spending), the
unlinked transfers waiting for you, and the flags: `RECONCILIATION_FAILED` and `BALANCE_UNVERIFIED`
with the statement and when you reviewed it, and `PARTIAL_COVERAGE` per account. A flag never changes
a total: a month whose statement failed its balance check is counted, and says so.

### Alerts

Five deterministic checks, computed on demand. Their thresholds are under `finalysis.alerts.*` and
`finalysis.analytics.recurring.*`, and a bad value fails startup.

| Alert | Fires when (defaults) |
|---|---|
| Category spike | an expense category's month is at least 50% and 100.00 above its average over the 3 previous complete months |
| Large transaction | a charge is at least 500.00 and 3 × the median of the category's charges in the 180 days before it (needs 5) |
| Possible duplicate | two charges in one account have the same amount and merchant within 1 day, or the same OFX FITID |
| Recurring price increase | a monthly charge is at least 0.50 above the 2 equal charges before it (only the first charge at the new price) |
| New recurring | a monthly series reaches 3 charges, all within 20% of their median, the first at least 45 days into the account's data |

- **Explainable.** Every alert has a `basis`: `observed`, `baseline` and `threshold`, each with its
  unit, the period the baseline covered and the settings that applied. The check fires exactly when
  observed ≥ threshold *on the values shown*, rounded once, so an explanation can never contradict
  the decision. `details` adds each check's own fields; `dataFlags` lists the flags of the months its
  figures used; `txns` lists up to 10 txns.
- **Stable keys.** A key is `{type}.{yyyy-MM}.{16 hex}`, hashed from the category id or txn
  fingerprints, never from txn ids. The same facts always give the same alert, never two, and a key
  survives deleting and re-importing a statement. A check never looks past its month, so importing a
  later month doesn't change an earlier alert.
- **Dismissal.** `PUT /api/alerts/{key}/dismissal` with an optional note hides an alert; a second PUT
  keeps the first time and replaces the note. `?includeDismissed=true` shows it, and `DELETE` brings it
  back. Only a current alert can be dismissed, so no arbitrary key is stored. A dismissal is the only
  write in analytics: a user action over the API, never a chatbot tool (an ArchUnit rule).
- **On the sample data:** exactly the three labelled anomalies (the Safeway duplicate, the Best Buy
  purchase, Spotify going from 11.99 to 12.99) plus spikes in Shopping and Dining in August.

### Recurring charges

`GET /api/analytics/recurring` lists the monthly series themselves, not only the alerts about them. Per
account and cleaned merchant, charges 25 to 35 days apart form a run, and the latest run of at least 3
is a series:

- `typicalAmount`, the median charge (an actual charge, so it can lag a recent price change), and
  `lastAmount`;
- `fixedPrice` when the last 3 charges are equal (utilities are listed too, without it);
- `occurrences`, `firstDate`, `lastDate`, and `nextExpectedDate`, a projection that nothing checks yet;
- `status`: `ACTIVE` while the last charge is at most 45 days before the account's last covered day,
  otherwise `ENDED`.

The default is `ACTIVE`; `?status=ENDED|ALL`, `?accountId=` and `?limit=` (50, at most 100) filter. The
sample data has eight series, and Skywave Internet is `ENDED`: its September bill never came.

### Performance

`AnalyticsPerformanceTest` loads 50,000 txns, about ten years of a busy household. The household
month-range query uses `ix_txn_date` (V18; the test reads the plan with `EXPLAIN`), and every endpoint
answers within 500 ms on a warm database, at its default range and at 24 months. The bound is there
to catch a missing index, not to benchmark. The spike check reads every month's trends from one bucket
query, which brought a 24-month alert list from about 550 ms to about 220 ms there.

### Analytics limitations

- **One currency,** assumed. There is no currency column, so accounts in different currencies would
  sum incorrectly.
- **Coverage trusts statement periods.** A CSV imported without `periodStart` and `periodEnd` covers
  only its rows' span, so the days between two such statements are gaps and their months `PARTIAL`.
  Send the printed period with a card CSV.
- **A closed account must be marked closed.** Until then, its missing statements make every later month
  `PARTIAL`, which is the safe reading.
- **A refund never restates the purchase month,** and a refund in Refunds & Rebates lowers total
  spending but no category, so that category's trend can look higher than its true net. Moving the
  refund to the category fixes it.
- **A rule that wrongly gives a txn a Transfer category** moves it out of spending into the unlinked
  transfers line, where it stays visible until you resolve it.
- **A dismissed spike stays dismissed** for its category and month, even if the amount grows later.
- **No "first seen" or "new since your last visit"** for alerts, since they are computed, not stored.
- **Monthly cadence only,** one series per account and merchant: two subscriptions at the same
  merchant on one card break the run. No missing-bill or variable-bill alert yet.
- **Alerts are household-wide.** `accountId` filters the list; there are no per-account spikes.
- **Thresholds were checked against the synthetic answer key only.** Real data will need tuning, which
  is why every threshold is configurable.
- Fixed vs discretionary spending (ANA-02) comes with the Phase 7 UI. The plain-English monthly summary
  (ANA-05) is `POST /api/chat/summaries` (see [Chat](#chat)), written from these records only.

## Chat

Ask questions about your own data in plain English ("how much did I spend on groceries last month?", "any coffee
shops showing up a lot?"). Requirements CHT-01 to CHT-06 and ANA-05; design in
[docs/plans/phase-6.md](docs/plans/phase-6.md). Chat needs cloud AI (the `aws` profile, `SPRING_PROFILES_ACTIVE=aws`, see
[Turning on cloud AI](#turning-on-cloud-ai)); with AI off a question returns 503 `ai-off`, and the monthly summary
falls back to its Java template.

**Corgi** is the name the UI gives Finalysis's AI, in chat and wherever it says who categorized a transaction. It is a
display name only, not a model or a persona: the model behind it is Sonnet 4.6 (or Haiku 4.5, the budget option) on
Amazon Bedrock today, or a local model once the `local` profile exists. The chat header shows which path is in use.

### How a question is answered

- **The model never does math.** It picks from twelve read-only tools over the analytics services (totals, categories,
  merchants, trends, comparisons, alerts, recurring charges, transaction lists, meaning-based merchant search); Java
  computes every figure, including differences and percents. Tools run in a read-only database transaction.
- **Every figure is grounded.** Each money, percent and count figure in an answer must match a figure the tools
  returned that turn. An answer that doesn't is retried once; then the app shows a Java-built list of the tool results
  instead (`answerSource: FALLBACK`). An ungrounded number is never shown.
- **Citations.** Each answer's markers resolve, on your machine, to the transactions and statement lines behind it or
  to the drill-down behind a total. They are never sent to the model.
- **Memory.** A follow-up sees the recent turns and a summary of older ones, with every earlier figure stripped, so a
  new figure always needs a new tool call. Conversations are deleted after 90 idle days or on demand.
- **Limits.** Per turn: model rounds (5), tool calls (8), tokens, time and estimated cost (`max-turn-cost`); per day:
  `max-daily-cost` (1.00), summed from the `chat_usage` ledger. The token and cost limits depend on the path and the
  model: 13,000 input tokens a call, 40,000 a turn and $0.15 in general, and 24,000, 80,000 and $0.30 for Sonnet 4.6
  on Cloud, so a question that needs two full tool results (8 KB each) fits there. What leaves the machine:
  [What leaves the machine](#what-leaves-the-machine).

### The chat page

The Chat tab ([The app](#chat-with-corgi)): conversations with their total cost on the left, today's budget under them, and
the conversation with Corgi's header and its path badge (cloud or local, from `GET /api/status`). Each answer shows its
citations as links, "Figures computed by Finalysis, not by the model · n checked" when any figure was checked, and the
model and estimated cost. A page opened from a citation has a "← Back to conversation" link above its title, which returns
to that answer (the citation's link carries the conversation's id and the turn's number, nothing else). A refused question (AI off, budget, busy, limit) is said in a plain sentence. Answers arrive
whole: there is no streaming.

### Model choice

Chat runs on **Claude Sonnet 4.6** with a `max-turn-cost` of 0.30 on Cloud (its own entry under
`finalysis.chat.cloud-models`). The **budget option is Claude Haiku 4.5** with
`max-turn-cost` 0.05, about a third of the cost per question; see
[Turning on cloud AI](#turning-on-cloud-ai) for the two settings, which change together. Categorization stays on
Haiku 4.5 either way. On dev run 5 both scored 56 of 58 questions (Sonnet $0.80, Haiku $0.25 for the set); Sonnet was
the more reliable at multi-step search, which Haiku skipped about half the time.

### Accuracy

Measured on synthetic question sets with a frozen holdout, scored deterministically (no model judges). On the
**holdout** (58 questions, evaluated once, Sonnet 4.6): **56 of 58 correct**, 62 of 65 turns grounded on the first try,
injection 6 of 6, no forbidden figure shown, $0.84 for the set. The two misses were "can't answer" questions that got
figures: a comparison with a month that has no data, and a share of income no tool computes (grounding caught it and the
Java fallback was shown). The dev-to-holdout gap was zero. Details and every run:
[docs/eval/README.md](docs/eval/README.md).

### Chat limitations

- **Grounding checks values, not meaning.** A real figure under the wrong label passes; citations are the check.
- **"Can't answer" is the weak spot.** Asked about a month without data or a share no tool computes, the model may
  still give figures (grounded ones, or the fallback list) instead of saying it can't.
- **No averages over arbitrary ranges, per-day rates or shares of income**; such questions are refused or fall back.
- **Search knows merchants, not descriptions**, and only their redacted text.
- **No streaming:** a turn shows nothing until it is checked (typically 3–8 seconds).
- **Cost limits are estimates** from Anthropic's list prices, and conservative: every input token is priced as a cache
  write.
- **Conversations are stored unencrypted** in Postgres until Phase 8, like the statements.

## MCP server

Other AI clients on this computer (Claude Code, Gemini CLI, a local runner) can call Corgi's 13 read-only tools
through the [Model Context Protocol](https://modelcontextprotocol.io). Requirements INT-01 and INT-02; design in
[docs/plans/phase-10.md](docs/plans/phase-10.md) §23 (the server) and §24 (its screens: **Settings → Outside AI
clients (MCP)** and the access log). Corgi is unchanged by it. **No client has been connected to it yet.**

**The same tools, through the same code.** The server lists the tools of Corgi's registry, with the names,
descriptions and input schemas Corgi's model is sent, and runs a call through the executor a chat turn uses. So the
checks are the same ones: a fixed list of tools, closed parameters, a read-only database transaction, accounts as
aliases (`CHECKING-1`), merchants redacted, the outbound guard, and the 8 KB limit on a result. A client can reach
nothing Corgi can't: no write, no balance, no account name or number, no raw description, no tax note, no receipt.
A test calls every tool both ways and compares the bytes.

Three things differ from a chat turn:

- **No answer is checked.** Corgi's answers go through the grounding check (every figure must come from a tool
  result) and carry citations. The MCP server writes no answer, so it runs neither: whatever the client's model says
  about your figures is that client's, unchecked by this app.
- **No turn.** Each call stands alone. The refs in a result (`t1`, `c1`) start again with every call, the limits of
  a turn (calls, tokens, cost) don't apply, and there is no limit on calls per minute.
- **No context block.** A client isn't told the months, accounts and categories up front; it learns them from
  `get_data_coverage`.

### What leaves the app, and to whom

A tool result goes to the client that asked, on this computer. Where it goes next is the client's business, not
this app's: **a cloud client (Claude Code, Gemini CLI) sends the results it receives to its provider's model**, under
your account with that provider. That holds whatever Corgi's own path is, Local included, and the app's cloud banner
does not show it. With a local runner and a local model, nothing leaves the machine.

What a result can contain is what Cloud mode may send for chat (SEC-01): totals, percents, counts, dates and months,
category names, account aliases, and redacted merchant names with their amounts. It never contains account balances,
account names, numbers or last fours, raw descriptions or statement text, tax notes, receipts, or database ids.

**A client can learn that a word is on one of your receipts by asking for it.** `list_transactions` takes
`receiptWords`, and a match returns the transaction: its date, amount, merchant, category and account alias, and
that it has a receipt. The receipt's text is never returned, nor the line that matched, a snippet, a score or a
count of matched words. But the match is itself information: a client that asks for a word and gets a transaction
back knows that word is on a receipt of that transaction, and can ask word after word. The same holds for
`hasReceipt`, which tells it which transactions have a receipt at all. Leave the server off, or keep the token
from a client you would not want to know that. See "Receipts never leave the machine" in Security.

One call does more than read: **`search_transactions` asks the active path's embedding model for a vector** of its
search text, as it does in a chat turn (the text is redacted and checked first). So an outside client can cause an
embedding request on whatever path Corgi is on; on Cloud that is a small Bedrock call on your AWS account, logged with
the app's other AI calls. The call log marks such calls (`embeddingRequest`). With AI off, search goes by name only and no model is
called.

### Turning it on

The server is off until you turn it on, and nothing in a configuration file turns it on.

In the app: **Settings → Outside AI clients (MCP) → Turn on**. The section then shows the token, once, with a Copy
button, and the address to give a client. **New token** makes another and ends the one before; **Turn off** stops the
server at once. The same section shows whether it is on, when the last call was, and how many requests were refused
since you last looked. On a phone the section only says it is available on the computer.

The same through the API:

```bash
curl -X POST http://127.0.0.1:8080/api/mcp/enable
# {"enabled":true,"enabledAt":"…","endpoint":"/mcp","token":"…"}
```

The token is shown this once; only its SHA-256 is stored (in the vault's database). Lost it? Run the command again:
it makes a new token and the old one stops working. `POST /api/mcp/disable` turns the server off;
`GET /api/mcp/status` shows the switch; `GET /api/mcp/calls` shows the call log. All four answer this computer only.
Setting `finalysis.mcp.allowed=false` forbids the server whatever is stored.

Who gets in:

| Request to `/mcp` | Answer |
|---|---|
| Vault locked | 423 `vault-locked`, with a message to unlock in the app |
| From the phone listener or any address but this computer's | 403 `local-only` |
| With an `Origin` header (any web page, the app's own included) | 403 `origin-refused` |
| Server off | 404 `mcp-off` |
| No token, or the wrong one | 401 `token-refused` |
| `GET` or `DELETE` | 405, `Allow: POST` |

**Auto-lock still applies.** A client's calls are not activity: the vault locks after its idle time however busy a
client is, and the client is then refused until you unlock in the app. The same token works after the unlock.

**Every call is recorded** in `mcp_call`, inside the vault: the time, the client's name, the tool, its arguments
(cut to 4,000 characters), the outcome and the size of the result. The client's name is its `User-Agent` header,
which a client sets itself: read it as "what the client said", not as proof of which program called. Calls are kept
as long as chat history (`finalysis.chat.retention-days`, 90 by default). A call that can't be recorded returns
nothing. **Settings → Outside AI clients → Access log** lists the calls, newest first, filtered by client or tool,
with the counts for today and the last 30 days per client; "Clear log" deletes them all, after asking.

**Refused requests are recorded apart**, in `mcp_refusal`, since no tool ran: the time, the reason and the client's
name, and nothing else. Not the arguments, not the address it came from, and no part of a token, right or wrong. The
reasons are the rows of the table above (wrong or missing token, not from this computer, a web page, the vault
locked, the server off) and one more, a `Host` header that isn't this computer. A `GET` or `DELETE` that carried the
right token is not one: it is how a client asks whether there is a stream. At most 1,000 are kept, the newest, so a
flood of them can't fill the vault; while the vault is locked the newest 200 wait in memory and are written at the
next unlock (quitting the app first loses those). The access log shows them in its second view, and Settings counts
the ones that came since you last opened it.

**Each tool is marked read-only** in the protocol's own terms (`annotations.readOnlyHint: true`), so a client that
asks before running tools that change things can tell these don't. It is a hint to the client; what keeps the tools
read-only is the executor's read-only transaction.

### Client setup (not yet verified)

**Neither client has been connected to this server yet.** The two configurations below follow each client's
documentation for a streamable HTTP server with a header; treat them as a starting point until this note is removed.
Settings → Outside AI clients → "Connect a client" shows the same two, with this computer's address filled in and
`<token>` left for you to replace (the app never writes the token into them).

The server is **stateless**: it gives no session id, opens no event stream, and sends no notifications. A client
that tries `GET /mcp` to open a stream gets 405, which the protocol defines as "no stream here", and should carry on
with `POST`. It offers tools only (no resources, no prompts).

Claude Code:

```bash
claude mcp add --transport http finalysis http://127.0.0.1:8080/mcp \
  --header "Authorization: Bearer <token>"
```

Gemini CLI, in `~/.gemini/settings.json`:

```json
{
  "mcpServers": {
    "finalysis": {
      "httpUrl": "http://127.0.0.1:8080/mcp",
      "headers": { "Authorization": "Bearer <token>" }
    }
  }
}
```

Either way the token then sits in that client's configuration file in clear text, readable by anything that runs as
you. Turn the server off when you aren't using it.

### MCP limitations

- **Refused requests held while the vault is locked are lost if the app quits before the next unlock.**
- **No rate limit**, and one token for every client: the call log can't tell two clients apart except by the name
  each gives itself.
- **The tool list has no category names.** Corgi's definitions list the data's categories as an `enum`; the MCP list
  is fixed when the app starts, so a category is free text there, still checked by the tool.
- **This computer only:** no listener for other machines, and none planned.

## Corgi's three paths

Where Corgi runs is its **path**, chosen in Settings → Corgi and switched without a restart: **Cloud** (Amazon
Bedrock), **Self-hosted** (Ollama on a GPU server in your own AWS account, reached only through Tailscale) or **Local**
(Ollama on this computer), or **Off**. A fresh vault selects Local. When the selected path can't run (no `aws` profile, `SPRING_PROFILES_ACTIVE=aws`,
the server stopped, Ollama not running), Corgi is off and the rest of the app works. The badge in Chat and the banner
name the path; the banner says what leaves the machine. The measurements are compared in
[docs/eval/tiers.md](docs/eval/tiers.md); the design is `docs/plans/phase-9.md`.

| | Cloud | Self-hosted | Local |
|---|---|---|---|
| Where | Amazon Bedrock | your GPU server, over Tailscale | this computer |
| What it needs | the `aws` profile (`SPRING_PROFILES_ACTIVE=aws`) and Bedrock access ([Turning on cloud AI](#turning-on-cloud-ai)) | an AWS account with a GPU quota, Tailscale, and `create.sh` ([Self-hosted](#self-hosted)) | Ollama, the two models, and a GPU Ollama can use ([Local](#local)) |
| What leaves the machine | redacted merchant text and amounts, and chat questions with the figures they need, to Bedrock ([SEC-01](#what-leaves-the-machine)) | the same, to your own server, through Tailscale's encrypted tunnel | nothing |
| Chat and categorization | Sonnet 4.6 (chat), Haiku 4.5 (categorization) | `ministral-3:14b` | `ministral-3:14b` |
| Embeddings | Titan Text Embeddings V2 | `nomic-embed-text` | `nomic-embed-text` |
| Search floor (`finalysis.chat.search.min-similarity-by-model`) | 0.40 | 0.50 | 0.50 |
| Categorization `min-confidence` (`finalysis.ai.categorization.min-confidence-by-path`) | 0.80 | 0.85 | 0.85 |
| What it costs | per token, estimated per question; `max-turn-cost` 0.30 for Sonnet 4.6 (0.15 for another model) and `max-daily-cost` 1.00 | about $0.80 an hour while the server runs (g6.xlarge, us-east-1), and its disk while stopped | nothing |

**Measured** on the dev sets (details and report files in [docs/eval/tiers.md](docs/eval/tiers.md)):
- **Cloud:** chat 57 of 58 (Sonnet 4.6), median turn 2.7 s; categorization 95.9%, none wrong (Haiku 4.5).
- **Self-hosted:** chat 48 of 58 (Ministral 3 14B, quantized; 49 at full precision on Bedrock), median turn 3.4 s;
  categorization 95.3% with 1 wrong at 0.85; search by meaning finds 24 of 25 targets (Titan: 1).
- **Local:** not yet measured. The test suite covers it against a stub Ollama.

Redaction applies on every path, Local included: the same guard checks every request.

- **Why the search floors differ.** Similarities aren't comparable across embedding models. On the dev sweep, nomic
  found 24 of 25 search targets by meaning, and 0.50 keeps 23 of them, every question still answered, with 113
  unrelated candidates instead of 158 at 0.45. Titan found only one target by meaning: its floor barely matters.
- **Why the confidence floors differ.** On the dev set, Ministral 3 14B with examples was right 96.6% of the time at
  0.80, but its 5 wrong answers were all confident. At 0.85 it had 1 wrong and 6 left for review (95.3%). Haiku 4.5 is
  95.9% with none wrong at 0.80. A wrong category is worse than one left for review.

### Local

Corgi on this computer, through [Ollama](https://ollama.com), on `127.0.0.1:11434`. Nothing leaves the machine. It
needs:

1. **Ollama**, installed and running (the Mac app, or `ollama serve`).
2. **The two models**: `ollama pull ministral-3:14b` and `ollama pull nomic-embed-text`. The app never downloads a
   model itself, and Settings says which one isn't pulled.
3. **A GPU Ollama can use, for usable speed**: Apple Silicon, or a supported NVIDIA or AMD card. On a CPU alone a
   14B model is very slow. A turn has 45 seconds (`finalysis.chat.max-turn-time`), and each Local call may take up to
   300 (`finalysis.ai.ollama.local-read-timeout`).

Then choose **Local** in Settings → Corgi. **Local is not yet measured**: the 2019 Intel MacBook it was meant to run on
has no GPU Ollama can use, so the laptop measurements (Phase 9 step 9d) are deferred. The path is built and tested
against a stub, with the same providers, payload checks and per-path settings as Self-hosted.

## Self-hosted

Corgi's **Self-hosted** path runs the same model as Local, through Ollama, on a GPU server in **your own AWS account**,
reached **only through Tailscale**: the server has no inbound rule, no public port and no SSH. The app holds the
server's Tailscale name and region only; never a key or an address. Design: [docs/plans/phase-9.md §5](docs/plans/phase-9.md).

**It costs money while it runs**, by the hour (a g6.xlarge is about $0.80/hour on demand in us-east-1), and its disk
costs a little while it is stopped. Three things keep that bounded: an **idle watchdog** on the server stops it after
20 minutes without a model request; a **billing alarm** e-mails you when the account's month passes a threshold you
choose (it lags by hours); and Settings shows the running time and an estimate.

**A stopped server stays in its zone, and can fail to start when that zone is full.** A stopped instance keeps its
disk, and the disk is pinned to one Availability Zone. If that zone has no free g6.xlarge when you press Start, EC2
refuses with `InsufficientInstanceCapacity`, and Settings says so ("the zone has no free g6.xlarge right now"). It
happened in testing: a server stopped in us-east-1c couldn't start for a day. There are three choices:
- **Wait and try again**: capacity comes back, often within minutes, sometimes not for hours.
- **Recreate it elsewhere**: `destroy.sh`, then `create.sh`, which walks the region's zones until one has capacity
  (`--zone` picks the first to try). The models are downloaded again on the first boot.
- **Reserve capacity**: an On-Demand Capacity Reservation in the zone guarantees the start, but it bills at the
  instance's hourly rate for as long as it's reserved, running or not. It defeats the point of stopping, so it isn't
  set up here.

### What's in the repo

| File | What |
|---|---|
| `infra/selfhost/finalysis-selfhost.yaml` | The server: a g6.xlarge (or g5.xlarge) from the AWS Deep Learning Base GPU AMI (Ubuntu 24.04), an encrypted gp3 disk, IMDSv2, a security group with no inbound rules, a role that can use Session Manager and read one SSM parameter. Its first boot installs Ollama and Tailscale, pulls the chat model and `nomic-embed-text`, binds Ollama to the Tailscale address only (and `ufw` allows port 11434 on `tailscale0` only), installs the watchdog, then signals the stack (30-minute limit). A shutdown stops the instance; it never terminates it. |
| `infra/selfhost/finalysis-selfhost-billing.yaml` | The billing alarm: a CloudWatch alarm on `EstimatedCharges` and an SNS e-mail subscription, always in us-east-1 (billing metrics exist only there). |
| `infra/selfhost/idle-watchdog.sh` | The watchdog, run every minute by a systemd timer: it counts only `POST /api/chat`, `/api/generate` and `/api/embed` in Ollama's log (status checks don't count) and powers off after 20 minutes without one, never in the first 20 minutes after boot. |
| `scripts/selfhost/create.sh` | Checks the GPU quota, deploys the billing stack, stores the Tailscale key for the first boot, deploys the server, deletes the key, prints what to do next. `--plan` runs the read-only checks and prints every change without making it. |
| `scripts/selfhost/destroy.sh` | Deletes the server stack (instance, disk, role), a leftover key parameter and the billing stack. `--plan` as above. |

### Before the first `create.sh`

No script does these for you:

1. **An AWS account**, and admin credentials for the AWS CLI v2 on this Mac (your own, not the app's `finalysis-dev`).
2. **A GPU quota**: Service Quotas → Amazon EC2 → "Running On-Demand G and VT instances" (`L-DB2E81BA`), at least
   **4 vCPUs** in the region you'll use. New accounts start at 0 and approval can take days. `create.sh` checks it and
   prints the request link if it's short.
3. **Receive Billing Alerts**: Billing → Billing preferences → turn on "Receive CloudWatch billing alerts". Without it
   the billing metric doesn't exist and the alarm never fires. Billing metrics live in us-east-1, so the alarm is there
   whatever the server's region.
4. **A Tailscale account** with this Mac in the tailnet (Tailscale's Mac app, signed in).
5. **A Tailscale auth key**: one-off (not reusable), **pre-approved**, **tagged** (for example `tag:finalysis`), with
   the **shortest expiry** Tailscale offers. `create.sh` reads it hidden from the keyboard; it is never a command-line
   argument, never in the template, user data or logs, and is deleted from AWS as soon as the server has joined.
6. **A tailnet policy** that owns the tag and lets only your devices reach it on port 11434, for example:
   ```json
   "tagOwners": {"tag:finalysis": ["autogroup:admin"]},
   "acls": [{"action": "accept", "src": ["autogroup:member"], "dst": ["tag:finalysis:11434"]}]
   ```
7. The **Ollama tag** of the chat model you'll use (the same as `finalysis.ai.ollama.models.chat`).

### Create

```sh
scripts/selfhost/create.sh --plan    # optional: the checks and the calls, nothing created
scripts/selfhost/create.sh
```

It asks for the region, the instance type, the model tag, the alarm threshold and e-mail, then the key. The first boot
takes a while (drivers check, Ollama, Tailscale, model downloads); the stack completes only when all of it worked.

### After `create.sh`

1. **Confirm the SNS subscription**: AWS e-mails a link; the alarm reaches no one until it is used.
2. **Add the IAM statements** `create.sh` prints to the customer-managed policy `finalysis-dev-policy` (attached to
   `finalysis-dev`). They allow Start and Stop only for instances tagged `finalysis:role=selfhost`, and
   `DescribeInstances`, which EC2 can't limit to a resource or tag (read-only):
   ```json
   {
     "Sid": "FinalysisSelfHostStartStop",
     "Effect": "Allow",
     "Action": ["ec2:StartInstances", "ec2:StopInstances"],
     "Resource": "arn:aws:ec2:<region>:<account>:instance/*",
     "Condition": {"StringEquals": {"aws:ResourceTag/finalysis:role": "selfhost"}}
   },
   {
     "Sid": "FinalysisSelfHostDescribe",
     "Effect": "Allow",
     "Action": "ec2:DescribeInstances",
     "Resource": "*"
   }
   ```
   No `RunInstances`, no `TerminateInstances`: creating and destroying stay the scripts', with your credentials.
3. In Finalysis: Settings → Corgi → Self-hosted: Tailscale name `finalysis-selfhost`, and the region.

### Start and Stop

Settings → Corgi → Self-hosted has **Test**, **Start** and **Stop**. After a stop, **a start can take up to 10 minutes
while Tailscale reconnects** (relayed first, then direct). Meanwhile the card shows what the last check met, for
example "waiting for Ollama on finalysis-selfhost: timed out", "not resolvable" or "refused on port 11434": the
name tried is always shown, as Test shows it, so a typo in it is visible. The app waits up to 15 minutes
(`finalysis.ai.selfhost.start-wait`) before it gives up and says why. The app reaches the server at its name's IPv4
Tailscale address, the only one Ollama listens on; Settings and the badge show the name.

### Destroy

```sh
scripts/selfhost/destroy.sh
```

It asks for the region and for `destroy` to confirm, then deletes everything it created. Then remove
`finalysis-selfhost` from the tailnet (admin console → Machines) and, if no server will come back, the two statements
from `finalysis-dev-policy`.

## Security

Finalysis keeps a household's statements, so it is built for one owner on one computer, with the data unreadable on
disk unless the owner has unlocked it. Phase 8 (`docs/plans/phase-8.md`) built the vault, locked mode, the leak rules
and phone access; this section is the summary (SEC-04, SEC-06, SEC-07, SEC-12, UI-08).

### Threat model (SEC-07)

**Protected against:**

1. **The disk read while Finalysis is locked or the computer is off**, backups and disk images included (Time
   Machine, a cloned drive, a copied home folder). The data lives in an encrypted disk image; without the password or
   the recovery key it is ciphertext.
2. **A program or a person with file access while you are logged in but Finalysis is locked.** The image is
   unmounted, the database stopped, the key not in memory; unlocking needs the password (Argon2id, about half a second
   a guess, and a rate limit).

**Not protected against:** someone on the computer while Finalysis is **unlocked**: the volume is mounted, the key is in
memory and the API answers on localhost. Auto-lock (15 idle minutes by default), the Lock button, the lock after the
computer wakes and the lock at shutdown keep that window short. **Also outside:** someone who knows the password; a
compromised macOS or Docker install; a phone that is itself compromised while logged in; losing both the password and
the recovery key (the data is then gone, by design).

**Turn on FileVault** (System Settings → Privacy & Security → FileVault; BitLocker on Windows, LUKS full-disk
encryption on Linux). It covers what the vault can't: macOS swap and the hibernation file (where Postgres's memory can
land while unlocked), Docker's VM disk (the plain development database, and an old dev volume until you delete it), the
browser's memory and caches, and Quick Look thumbnails of a kept statement you preview in Finder.

### The vault (SEC-04, SEC-06)

- **One encrypted volume** holds everything personal: the Postgres cluster (transactions, embeddings, chat history),
  kept statement files and the phone listener's keys. It is an APFS sparse bundle encrypted with AES-256, in
  `~/Library/Application Support/Finalysis/vault` (`finalysis.vault.dir`). SQL keeps doing all the math on it.
- **Two secrets.** The image's passphrase is a **recovery key**: 256 random bits, shown once at setup as 13 groups of
  four characters. You never type it day to day: `vault-key.json` holds it wrapped with AES-256-GCM under a key derived
  from your **password** with Argon2id (64 MiB and about half a second on this computer, parameters in the file and
  bound to it). Nothing goes to the Keychain.
- **Unlock** = derive, unwrap, mount (the key goes to `hdiutil` on stdin, never a command line), start the vault's
  Postgres, migrate, check the schema. **Lock** = stop admitting requests, wait for running ones (30 s), close the
  database connections, stop Postgres, unmount, end every phone session. Locked, every endpoint but the status and the
  vault's own answers 423, and the app shows only the unlock screen.
- **Forgot the password?** Unlock with the recovery key on the unlock screen and choose a new password. **Lost the key
  file?** The recovery key also opens the vault and writes a new one. **Lost both the password and the recovery key?**
  The data is gone; nobody can recover it.
- **Changing the password** rewraps the key file; the disk image isn't touched and the recovery key stays the same.
  An old copy of `vault-key.json` (in a backup) still opens with the old password, so treat old backups of it as
  holding that password; a new recovery key (rotation) is a Phase 9 candidate.
- **Passwords:** at least 12 characters (and at most 256); not one of the 1,000 most common, repeated or padded with
  digits or symbols; at a change, not containing an account's name or bank.

**Backups.** Back up the vault folder (`finalysis.sparsebundle` and `vault-key.json`) **while Finalysis is locked**: a
copy of the locked bundle is ciphertext, so the backup is encrypted. Time Machine does this as it is (it backs up the
bundle's bands, not the mounted volume). To restore, put both back in the vault folder and unlock with your password
(or with the recovery key and a new password). Keep the recovery key apart from the backup: on paper, or in a password
manager you trust.

### Locked mode and the leak rules (SEC-12)

**Locking.** Lock with the Lock button in the top bar or the menu (or `POST /api/vault/lock`); the vault also locks
after 15 idle minutes (Settings → Vault → Auto-lock; `vault.idle-lock-minutes` in `app_setting`), right after the
machine wakes from sleep, and when the backend stops. Any locked answer (423) takes the app to the unlock screen and
drops everything it showed; after unlock it opens on the same page. While unlocked the app reads the status every
30 seconds, so an idle lock clears the screen without a click. A backend killed with `kill -9`
leaves the vault open until the next start, which locks it first.

**What stays off the disk outside the vault.** Every `/api` response says `Cache-Control: no-store`, so the browser's
cache keeps no data; the app writes only its theme to `localStorage` and nothing to `sessionStorage` or IndexedDB
(tests check both). `npm run capture-fixtures` refuses a backend with the vault on: committed fixtures come only from
the plain dev database with sample data. The chat and categorization eval reports in `docs/eval/` are written only
from their own Testcontainers database with the vault off, and any future export of chat or analytics follows the same
rule.

**No heap or core dumps.** Nothing starts the backend with a heap-dump-on-error option, and macOS writes no core
dumps by default (`ulimit -c` is 0): a dump of an unlocked backend would hold decrypted data and the database password
outside the vault. A test checks the build, the wrapper's JVM settings and the configuration for such an option.

Nothing a test or tool writes is real data: tests use synthetic files only, the vault's tests create throwaway images in
temporary folders, and no test opens a port on the network.

### Phone access in short (UI-08)

See [Phone access](#phone-access-ui-08) for the steps. In short: off by default; when on, a second listener on one of
this computer's private addresses, HTTPS only, with a CA made by the app and limited by a name constraint to the home
network's range; login with the vault's password; sessions in memory, ended by any lock; a `Host` and `Origin` check on
every request; 20 failed logins in an hour close it until the next unlock.

### Linux: an encrypted volume with LUKS (documented, not built)

The Java side needs only another `VaultMount` (`scripts/vault/` is macOS's). On Linux the same design works with a
LUKS2 container file on a loop device, which needs root (or a `sudoers` rule for exactly these commands):

```sh
truncate -s 50G finalysis.img
cryptsetup luksFormat --type luks2 --key-file=- finalysis.img      # the recovery key on stdin
cryptsetup open --key-file=- finalysis.img finalysis-vault           # unlock
mkfs.ext4 /dev/mapper/finalysis-vault                                # once
mount /dev/mapper/finalysis-vault <vault dir>/mnt
umount <vault dir>/mnt && cryptsetup close finalysis-vault           # lock
```

with PostgreSQL 17 and pgvector from the distribution, and the key wrapping as on macOS.

### Known limitations (Phase 8)

- **Unlocked is unprotected** against someone on the computer; auto-lock limits the window.
- **Sleep locks on wake, not before:** while asleep the volume stays mounted (FileVault and the login screen protect it
  then).
- **`kill -9` of the backend leaves Postgres running and the vault mounted** until the next start (which locks it
  first) or a restart of the computer.
- **A forced unmount** is a reported fallback (`lastLockForced` on the status); normally the unmount is plain.
- **An old copy of `vault-key.json` opens with the old password** after a change; recovery key rotation is a Phase 9
  candidate.
- **The vault runs Postgres.app's build, the tests a Debian one:** same PostgreSQL 17, pgvector 0.8.6 against 0.8.7,
  ICU against glibc collation (the same order for the sample data); a Postgres.app update can change pgvector (unlock
  then refuses until the pin is updated) or ICU (Settings says to run `db-refresh-collation.sh`). Only Intel Macs are
  tested.
- **Deleting the original statement file** works only in Chrome and Edge, for a file chosen or dropped in the app.
- **Kept statement copies** are kept and deleted with their statement, but not listed or downloadable yet (Phase 9).
- **The phone trusts a CA you installed**; remove it as the steps say. A phone that is itself compromised while logged
  in sees what you see.
- **Docker in vault mode holds no vault data**, but its VM disk keeps the old plain dev volume until you delete it.

### Receipts never leave the machine (ACC-03)

A receipt is a file inside the vault, `<vault>/receipts/<generated name>`, and a row of metadata in the vault's
database. It is encrypted at rest with everything else in the vault; while the vault is locked the volume is not
mounted, so the file is not there to read, and every receipt request answers 423. **A receipt is never sent to any
model or server, on any of Corgi's paths**: no chat tool reads the table or the folder, no outbound type has a field
for it, and a test fails the build if chat code depends on the receipt code.

**Receipts are read on this computer, by the operating system** (step 10-19). After an image receipt (JPEG, PNG or
HEIC) is stored, the app reads its printed text in the background with macOS's own text recognition (the Vision
framework), so that a later step can search receipts. Nothing is installed for this and nothing is downloaded: the
app starts `/usr/bin/osascript`, which is part of macOS, with a short script that ships inside the app.
**This needs a Mac.** On any other system a receipt is stored as before and says its text was not read.

- **The text stays where the receipt is.** It is kept in the vault's database beside the receipt, with when it was
  read and by what. It is never sent to any model or server on any path, is in no chat tool result and no MCP
  result, and is in no export: the receipt ZIP holds the files, not the text. (Searching is another matter: see
  "Searching receipts" below for what a search by a model or an outside client gives away.) It is never written to the
  application log, not on success and not on failure; the log has receipt ids, states and timings. Tests fail the
  build if a chat or MCP class depends on the receipt code, if any file outside the receipt package names the
  text's table, or if a tool returns a word of a receipt's text.
- **The command is fixed.** The script and its arguments are the same for every receipt; the one variable is the
  receipt's file path inside the vault, under the name the app generated for it. Nothing from the uploaded file's
  name or from the image reaches the command line. The process runs with an empty environment and a time limit of
  60 seconds, after which the receipt is marked failed and can be tried again from its transaction.
- **How long it takes.** Measured on a 2019 Intel Mac (macOS 14): the first receipt after starting the app takes
  about ten seconds, while the system loads its recognition model, and later ones about one to two seconds each.
  Attaching never waits for it. Receipts attached before this step are read the next time the vault is unlocked,
  one at a time.
- **What it has been tested on.** Generated images with printed text, upright, turned a quarter turn, and as HEIC.
  **A real photographed receipt has not been tested yet**, nor an Apple-silicon Mac, handwriting, or a language
  other than English (the only one asked for). The text can contain mistakes: an amount at the end of a line often
  comes back as a line of its own.
- **Searching receipts, and what a search gives away** (step 10-20). Receipt text is searched inside the vault's
  database, by PostgreSQL's own word search and its `pg_trgm` extension for close spellings; nothing is embedded
  and no AI call is made for it, in the app or through a tool. The Transactions tab shows you the line that
  matched; that line is in that one response and in no other.
  Corgi, and an outside AI client through the MCP server, can filter transactions by receipt words and by whether a
  receipt is attached. What they get back is the transactions: date, amount, redacted merchant, category, account
  alias, and `hasReceipt`. **They never get a receipt's text, the matching line, a snippet, a match score or a
  count of matched words**, and the rows come newest first, not best match first, so the order says nothing
  either. The search words pass the same redaction and checks as other search text before they are used.
  **But a match is itself information, and it does leave.** A cloud model or an outside client that asks for
  transactions with "insulin" on a receipt and gets one back has learned that the word is on a receipt of that
  transaction. It can ask for one word after another and learn, word by word, what your receipts say, without ever
  being sent a line of them. On the Cloud path that is Bedrock; through MCP it is whichever provider the client
  uses. If that matters for what is on your receipts, use Corgi on the Local path, do not turn the MCP server on
  for a cloud client, and search receipts in the Transactions tab, where nothing leaves the machine.
  For a tool the match is deliberately stricter than in the app (a whole word, or a close spelling above a higher
  floor), since its rows carry nothing that tells a strong match from a weak one. Tests fail the build if any
  query outside the receipt code names the tables that hold receipt text or lines, or reads a receipt in any way
  but "does one exist" and "does one match".
- **A PDF receipt is not read** in this step, and says so.
- **A HEIC gets a JPEG preview** beside it in the vault, made by macOS's `sips`, cleaned of metadata like any JPEG,
  so the viewer can show it. The download and the ZIP stay the HEIC.
- **Not verified:** that macOS itself keeps no copy of an image it reads (a cache of its own outside the vault).
  The app gives it a path, reads the answer from the process's output, and writes no file for it.

- **The type comes from the file's bytes**, not its name or what the browser claims, and from its structure, not
  only its first bytes: a JPEG's segments, a PNG's chunks with their checksums, a HEIC's boxes, a PDF's header and
  trailer. Text, HTML, SVG, GIF, ZIP, programs and files cut short are refused.
- **Embedded metadata is removed from images before they are stored**: where and when a photo was taken, the device,
  comments, thumbnails. A JPEG keeps only its orientation, so it still shows upright; a PNG keeps its picture and
  colour chunks; a HEIC has its EXIF and XMP blocks overwritten with zeros (one the app can't follow is refused, not
  stored uncleaned). The picture is never re-encoded. A PDF is stored as it is, its own metadata included.
- **Stored under a random name**, owner-only (0600). The uploaded name is kept as metadata to show it; it is never
  used as a path and never logged.
- **Served as an attachment**, with a content type fixed by the stored kind, `nosniff`, and a policy that lets the
  response load and run nothing. The app's viewer draws an image in an `<img>` (a HEIC through its preview); a PDF is
  a download, never a page.
- **Backup.** The receipts exist only in the vault. Losing the vault, or its password and recovery key, loses them.

### Upload hardening (SEC-10)

Statement files are untrusted input and hold personal data, so uploads are hardened (SEC-10):

- **Limits.** 10 MB per file (the multipart limit and a check in code), 50,000 CSV rows and
  64 KB per CSV record; OFX nesting, tag, value and element counts are bounded.
- **Content sniffing.** The client's content type is ignored. The extension must be `.ofx`,
  `.qfx`, `.csv`, `.txt` or `.pdf` (`statement.csv.exe` is refused), and the bytes must be UTF-8
  or windows-1252 text, or a PDF whose name ends in `.pdf`: ZIP containers (XLSX), saved web
  pages, executables, NUL bytes, UTF-16, invalid text and renamed PDFs get `415 unsupported-format`.
  Formats are then detected by content. PDFs are read under limits on pages, decoded size, glyphs,
  form nesting and extraction time; a password-protected one is refused, PDFBox logging is off, and
  their text is never logged.
- **No XML parser, no XXE.** OFX is read by an in-house tokenizer that rejects DTDs, entity
  declarations (general, parameter and external), comments, CDATA and processing instructions in
  the body, so external entities and entity expansion (billion laughs) can't happen.
- **Nothing on disk.** The multipart threshold is above the size limit, so uploads stay in memory
  and are discarded after parsing. Kept: the SHA-256 hash, each row's source line, and the file
  name without path, control or format characters (at most 255 characters, extension kept).
- **No statement data in logs or errors.** Logs carry ids, counts, statuses and parser ids.
  Problem responses carry line numbers, column positions, field names, counts and sizes, never
  cell values, descriptions, file names or account numbers. The one exception is
  `422 mapping-mismatch`, whose preview shows the file's header names so the mapping can be
  fixed. Postgres error details (which quote the failing row) are turned off on the connection.
- **Little exposure.** Actuator exposes `health` only, without details; there is no CORS policy
  (the frontend reaches the API through the Vite proxy); devtools may not turn on error details
  or exception logging under `spring-boot:run`.
- **Formula cells (SEC-11).** Descriptions starting with `=`, `+`, `-`, `@`, a tab or a carriage
  return are stored unchanged; any future CSV export must escape them.

Don't raise `org.springframework.web` or `org.hibernate` logging to DEBUG or TRACE with real
statements: the framework then logs request and response bodies and SQL bind values. The app's
own packages (`com.finalysis`) are safe at DEBUG. These rules are covered by
`SensitiveDataLeakTest`, `UploadHardeningTest`, `MultipartDiskTest` and `ExposureTest`.
`SensitiveDataLeakTest` also covers every transfer, review and review-queue error path, and the
transaction and rules error paths, and the analytics, recurring and alert errors (no merchant or
description in a response or log line). What cloud AI may receive is under
[What leaves the machine](#what-leaves-the-machine).

## Sample data

`sample-data/` holds fully synthetic statements for six months (April 1 – September 30, 2026).
Every institution, account number, and employer is fictional. Merchant strings imitate real
card descriptors (`SQ *BLUE BEAN CAFE 4412`, `AMZN MKTP US*2K4L91`) so categorization is realistic.

| Account | Format | Statement period |
|---|---|---|
| Northfield Bank Checking (…1001) | `Date,Description,Debit,Credit,Balance`, `MM/DD/YYYY` | calendar month |
| Northfield Bank Savings (…1002) | same as checking | calendar month |
| Apex Rewards Visa (…2001) | `Transaction Date,Post Date,Description,Category,Amount`, `YYYY-MM-DD`, purchases positive | 15th – 14th, named by closing month |
| Summit Cash Card (…3001) | `Trans. Date,Merchant Name,Amount`, `DD-Mon-YYYY`, purchases negative | calendar month |

- `statements/` — one CSV per account per statement period, e.g. `apex-visa_2026-04.csv`.
  The first and last Apex cycles extend past the data range, so they are only partly filled.
- `answer-key.csv` — every transaction with its normalized amount (negative = money out),
  expected category, `is_transfer`, and anomaly tag. Savings transfers and card payments are
  transfers on both sides; card payments appear in checking and on the card 1–3 days apart,
  with different descriptions.
- `statements-manifest.csv` — period and opening/closing balance per statement, in the same
  sign convention (card balances owed are negative), so `opening + sum(amounts) = closing`.
- `broken/summit-card_2026-06.csv` — the June Summit statement with one transaction missing.
  Its manifest balances are correct, so it does not reconcile; use it to test the review queue.
- `ofx/` — the same Northfield checking statements as OFX 1.x SGML (`CHARSET:1252`, CRLF, empty
  `MEMO`s) and the same Apex statements as QFX (OFX 2.x XML). Descriptions longer than 32
  characters are split at a space into `NAME` and `MEMO`, so `NAME MEMO` equals the CSV description.
- `edge-cases/` — hand-built files for parser and import tests. OFX: a `TRNTYPE` that
  contradicts the sign, a `LEDGERBAL` that doesn't match the rows, an XXE payload, and a transfer
  with a `BANKACCTTO` account number. CSV: quoted cells (commas, line breaks, doubled quotes, BOM,
  non-ASCII), formula-leading descriptions, identical same-day rows, a card refund, a newest-first
  file, windows-1252, a Northfield export for 04-15 to 05-14 overlapping two statements, and the
  April checking statement below a four-line summary and a blank line (`csv-preamble.csv`), and a
  checking export below a five-record summary block, whose first row is a balance-only opening
  row (`csv-summary-preamble-balance-row.csv`). Not in the answer key.
- `categorization/` — two sets of `description,amount,expected_category,name` rows for measuring
  categorization accuracy (CAT-05), separate from the statements: `dev.csv` (148 rows) and
  `holdout.csv` (150 rows). Fictional businesses only, in realistic formats (processor prefixes,
  store numbers, ACH and person-to-person lines, refunds); `name` is the distinctive merchant name,
  and the two sets' names share no word. **The holdout is frozen and used only for reporting:**
  seed rules, cleaning patterns and prompts are tuned against the answer key and `dev.csv` only,
  never against the holdout. Its SHA-256 is pinned by `CategorizationSetsTest` (and recorded in
  `docs/plans/phase-4.md`), so any edit fails the build. The same author wrote the holdout and the
  seed rules, so this is procedural protection backed by tests, not a blind evaluation. Results:
  [Phase 4 categorization accuracy](docs/eval/phase-4-accuracy.md).

**Planted anomalies**

| Anomaly | Where | Answer-key tag |
|---|---|---|
| Music subscription price increase | `SPOTIFY USA` $11.99 → $12.99 from July | `price_increase` |
| Duplicate charge | `SAFEWAY #1234` $84.12 twice on June 13 (Apex) | `duplicate` |
| Unusually large purchase | `BEST BUY` $899.99 on August 22 (Apex), ~10x a normal shopping trip | `large_purchase` |
| Rising dining spend | Summit dining totals increase every month | — (trend) |
| Missing bill | No `SKYWAVE INTERNET` payment in September | — (absent row) |

**Regenerating.** Output is byte-identical on every run (fixed seed and dates). From the repo root:

```sh
java tools/SampleDataGenerator.java
```

`SampleDataTest` runs the generator into a temporary directory and fails if any file differs from
what is committed (CI does the same once it is active). It also checks that every statement reconciles with the manifest, the broken one does not, every card payment
has a matching checking transfer, and the answer key matches the statements.

## License

[MIT](LICENSE)
