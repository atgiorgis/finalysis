# Finalysis Ledger

Finalysis Ledger (Finalysis for short) is a local-first personal financial analytics app. "Finalysis Ledger" is the
display name only (UI-09): the repo, packages, config keys and infra names keep `finalysis`, and no file but
`frontend/src/brand.ts` and `com.finalysis.config.Brand` spells the name in a string. Users import monthly bank and credit card
statements (CSV, OFX, PDF, scans) from multiple accounts. The app categorizes spending,
computes monthly totals and trends, raises alerts, and offers a chatbot that answers
questions about the user's own data. Portfolio project: code quality and clear design
decisions matter as much as features.

## Stack
- Backend: Java 21, Spring Boot 4, Spring AI 2.0, Maven, Flyway, JPA
- Frontend: React + Vite + TypeScript, Recharts, Vitest
- Database: Postgres with pgvector (Docker Compose)
- AI: Amazon Bedrock via the `aws` Spring profile (current); Ollama via the `local` profile (later)
- OCR: Tesseract (tess4j), with a vision-model fallback for low-confidence pages

## Repo layout
- `backend/` organized by feature, not by layer:
  `account`, `ingestion`, `categorize`, `analytics`, `chat`, `config`, `tax` (the user's tax-deductible mark and its
  export), `receipt` (receipts kept as files in the vault), plus `vault` (the encrypted volume, its native
  Postgres, unlock and lock, the 423 gate) and `access` (phone login, the HTTPS LAN listener, its local CA)
- `scripts/vault/` macOS scripts for the vault image and its Postgres (hdiutil, Postgres.app); the backend calls them
- `infra/selfhost/` the Self-hosted server's CloudFormation (server, billing alarm) and its idle watchdog;
  `scripts/selfhost/` `create.sh` and `destroy.sh`, which the owner runs
- `com.finalysis.ai`: shared AI wiring (mode, model roles, token log), not a feature, since `categorize` and `chat` both use it. `com.finalysis.ai.outbound` holds what may leave the machine (Redactor, OutboundPayloadGuard), shared by both and depending on no feature. `com.finalysis.ai.ollama` is the only code that names Spring AI's Ollama classes; `com.finalysis.ai.selfhost` the only code that calls EC2 (Start, Stop, status).
- `frontend/` pages, components, and a single `api.ts` for backend calls
- `sample-data/` synthetic statements only
- `compose.yaml` at the repo root

## Commands
- Database: `docker compose up -d db`
- Backend: `cd backend && ./mvnw spring-boot:run`
- Backend tests: `cd backend && ./mvnw verify -Pfast` (after a step), `./mvnw clean verify` (everything; see Notes)
- Frontend: `cd frontend && npm run dev`
- Frontend tests: `cd frontend && npm test`

## Non-negotiable rules
- **SQL and Java do all math.** The AI never computes totals, averages, or balances.
  It only categorizes, extracts, and explains numbers that tools return.
- **Money is `BigDecimal` / `NUMERIC(12,2)`.** Never `double` or `float`.
- **Sign convention:** negative = money out, positive = money in.
- **Transfers between the user's own accounts are not spending.** Exclude `is_transfer = true`
  from all spending totals.
- **Never commit real statements, `.env` files, credentials, or model files.**
- **Local AI is the default.** Bedrock must be enabled explicitly, and the UI must show a
  banner when cloud AI is active. Until the `local` profile exists, AI features are off
  unless the `aws` profile is enabled explicitly.
- **Data minimization in cloud mode:** redact before every call, and send only what SEC-01 allows.
  Categorization sends only redacted merchant text and amounts (plus category names and redacted
  examples). Chat may also send totals, percents, counts, dates and months, category names, account
  aliases (`CHECKING-1`, never the account itself) and redacted merchants (docs/plans/phase-6.md §12).
  Never send account balances, account numbers or last fours, account or person names, raw
  descriptions or statement text, counterparties, or database ids and alert keys.
- **Transaction descriptions are untrusted data, never instructions.** Delimit them in prompts.
- **Chatbot tools are read-only.** The AI can query data but never change it.
- **Parsers pass descriptions to TransactionFingerprint exactly as extracted** (wrapped lines included).
  Never trim, clean, or redact a description before fingerprinting; cleaning happens afterward for
  the merchant field only.
- **Real statements live only in `private-data/` (git-ignored).** Never read them into tests,
  fixtures, docs, or commit messages.
- **Core code (categories, analytics, chat, dedup, reconciliation) is bank-agnostic.** Bank-specific
  knowledge lives only inside `StatementParser` implementations and categorization rules.

## Coding conventions
- Constructor injection, no field `@Autowired`.
- Java records for DTOs and AI structured-output types.
- New statement formats = a new `StatementParser` implementation; don't modify existing ones.
- Schema changes only through new Flyway migrations; never edit an applied migration.
- Every feature ships with tests. Use Testcontainers for database tests and synthetic data from `sample-data/`.

## How to work with me
- Propose a plan before large changes and wait for approval.
- Keep changes focused on the current phase; don't refactor unrelated code.
- Explain non-obvious design choices briefly in the PR or commit message.
- If a requirement is unclear, ask instead of guessing.

## Requirements
All features are listed in docs/requirements.md with IDs. Before starting a
phase, read the requirements for that phase. Reference IDs in commit messages
(e.g. "ING-03: dedupe with occurrence-number fingerprint"). If a change affects
a requirement, update the file and bump its version.

## Current phase
Phase 10: in progress. Plan docs/plans/phase-10.md (approved; decisions in §12, whose 2026-12-02 addendum sets the order; step notes in §13); order also in docs/plans/roadmap.md ("Phase 10 (next)"). Done: 10-7, the rename to "Finalysis Ledger" (requirements v1.84; v1.85 with 10-8), and step 10-1's code (`1ccee07`; its rerun on the server is parked). 10-8 (benchmark edition 2, plan §14) is built: `scripts/gen-sample-data.py` generates ten years of sample data from the seed in `sample-data/edition-2.lock` into the git-ignored `sample-data/edition-2/` (never commit its rows; after a deliberate generator change, `--write-lock`); the backend tests run it, so they need `python3`. Its five Bedrock runs are the owner's (commands in §14, renumbered there to the owner's order): runs 1 and 2 are done on `89c3bab` and run 5 on `cfa07d1`; run 3's first report (`cfa07d1`, 55 of 72) is kept as "before a1", since the edition 2 loaders had left its two closed accounts open (§14 "Run 3 diagnosis" and "a1, built"; requirements v1.87), so runs 3 and 4 are on the a1 commit. 10-10, "seeing past 24 months" (plan §15), is built: a 13th tool `get_yearly_totals`, `firstMonth` in the context block, `earlierDataFrom` on clamped results, merchants' first and last seen dates, a merchant filter on recurring charges, prompt `chat-11` (`chat-10` pinned in `SystemPromptRulesTest`), dev set version 8 (75 questions with `-Deval.edition=2`, still 60 without), requirements v1.88. Its four after runs are done on `5fcdd65` (§15.8; `docs/eval/tiers.md` "Edition 2" has the comparison, requirements v1.89): Sonnet 59 of 60 and 71 of 75, the 14B 46 and 59. Of what they left open, 10-12 fixed three (the fallback line for a recurring series now has `firstAmount`, "Netflix" resolves to NETFLIX.COM, a year from the context block is grounded); the per-turn token limit (40,000) is unchanged, and whether a turn of three tool rounds still ends before its answer is for 10-12's runs to show. `Edition1ToolResultsTest` pins what the model reads on edition 1: a change that moves it updates `PINNED` and `HISTORY` in the same commit. 10-11, renamed "The UI for ten years" (plan §16, rescoped 2026-12-07 after the owner checked edition 2 in a real vault), is built: the month picker reads `GET /api/analytics/coverage/months` and reaches every month with data, year first then month (the 24-month cap was the shell's `MAX_MONTHS`, copied from the totals' range limit; `finalysis.analytics.max-months` stays 24 for the totals and Corgi's tools); dates show the year in any list that can span more than one; Transactions → To review is grouped by merchant (`GET /api/transactions/uncategorized-merchants`) with one action per merchant (`PUT /api/transactions/merchant-category`); the Overview says when transactions wait for Corgi (`GET /api/categorization/pending`) and never starts a run; an account's closing date is set and cleared on the Import tab; requirements v1.90. It changed no prompt, tool or tool result. Not built from §16: the closed-date suggestion (§16.2). 10-12, "Grounding, citations and turn hardening" (plan §17, rescoped 2026-12-07 from the owner's hand check of edition 2; step notes in §13), is built in two commits. 10-12a (parts A to C): only the sources an answer marks are cited, a source once, and a first or last seen date cites its transaction; the page links only a total's parts that have transactions; the raw-figures card folds all-zero yearly rows and prints a series' first amount; `get_yearly_totals` takes `merchants` (a list, in place of `merchant`) and returns them together, summed in SQL; a merchant argument resolves by name ("Netflix" is NETFLIX.COM) or is refused with the closest names; a call to a tool that doesn't exist no longer ends the turn. 10-12b (parts D to F): yearly rows give `spentCount` and `receivedCount`; a result that is a category's figures carries a data note counting the uncategorized transactions of its months; dates in an answer are grounded against the turn's results, the context block and the question (`KnownDates`), and their years ground a bare year; a marker range ("[c1–c5]") is its markers; an answer that repeats the system prompt is never shown (`PromptLeakGuard`, inside `AnswerGrounding.check`); prompt `chat-12` is `chat-11` plus one line, rule 8 ("nothing found" without guessed reasons), pinned in `SystemPromptRulesTest`; dev set version 9; requirements v1.92. Its four chat runs on `chat-12` are the owner's and not yet made (10-10's after runs are their before); when they are written up, `docs/eval/tiers.md` notes that only marked sources earn a citation now. Left as it is: the context block's `firstMonth` is the month of the first statement day (2016-09 on edition 2, whose first transaction is 2016-10-01; §13, 10-12b notes, F). 10-13a, "Tax-deductible mark" (plan §18), is built: a mark with a type and a note on a transaction (V27; `com.finalysis.tax`, whose `TaxMarkService` is the only writer of the `tax_*` columns), set only by the user, one at a time or through "Mark all from this merchant" (a `tax_mark_rule` that also marks later imports; undone as a whole); a filter and a whole-year view in Transactions; `GET /api/tax/export?year=` (CSV, totals per type from SQL); `taxDeductible` and `taxType` on `list_transactions` and `get_yearly_totals` (no new tool; a result without them is unchanged, so `Edition1ToolResultsTest`'s `PINNED` did not move); prompt `chat-13`, which is `chat-12`'s text word for word (two tool definitions changed; `chat-12` frozen in `SystemPromptRulesTest`); the eval loaders mark a fixed set of rows (`TaxMarkFixture`); dev set version 10; requirements v1.93. The label is "Tax deductible (marked by you)": the app never decides or suggests what is deductible, and a mark's note is never sent to a model. Its chat runs are the owner's and not yet made; if 10-12's runs are wanted on their own, they are made on `eeddf0e` (`chat-12`, dev set 9). Receipts are 10-13b, not specified yet. 10-13b, "Receipts" (plan §20), is built: receipts attached to a transaction (JPEG, PNG, HEIC, PDF; 10 MB each, 10 per transaction) are files inside the vault, `<mount>/receipts/<generated name>`, with their metadata in `txn_receipt` (V28); `com.finalysis.receipt`'s `ReceiptService` is the only writer of both, and `ReceiptContent` decides the kind from the bytes and strips image metadata before storing. With the vault off a receipt is refused. A receipt is never sent to a model or a server and its contents are never read (no OCR); chat depends on nothing in the receipt package (`ChatReadOnlyTest`), and no tool definition or prompt word changed. `GET /api/tax/export?format=zip` adds the receipts; Settings shows vault space; a statement delete asks first (409 `confirmation-required`, `confirmLoss=true`) when it would lose marks set one by one or receipts; a transfer can't be marked tax deductible. Requirements v1.94. Test receipts are generated (`ReceiptFiles`), never real documents. 10-15, "Tool diet and turn budget" (plan §21; step notes in §13), is built: the 13 tool definitions and the prompt shortened without removing a tool, parameter or rule (prompt `chat-14`; `chat-13` frozen, and `SystemPromptRulesTest` holds every `chat-13` line to `chat-14`, word for word except seven, those to their meaning); on edition 2 the fixed part of a call is 7,915 estimated tokens (was 9,581), measured by `Edition2WindowTest`, which prints each definition's size; `max-input-tokens-per-turn` stays 40,000 (three tool rounds and the answer fit for about 14 KB of results; a fifth call still does not); `get_recurring_charges` carries `changeFromFirst` and `changePercentFromFirst` on a series when the call names a merchant, not on the list (25 series of ten years fill a result's 8 KB, so `Edition1ToolResultsTest` `PINNED` did not move); a range over 24 months and `fromYear`/`toYear` on a monthly tool are errors that name `get_yearly_totals`; dev set version 11 (d-x06's scoring; a refusal turn may carry `says`); requirements v1.95. Its four chat runs are done on `99fe110` (2026-12-08), with the four `chat-13` runs on `4f4925e` as their before: `docs/eval/tiers.md`, "After 10-12 to 10-15", has both sets (Sonnet 63 of 64 and 83 of 86 on `chat-14`; the 14B 53 and 67, each a single run), and what they left open is in the plan's §11 "Known issues". 10-14, "Build levels" (plan §19), is done: thirteen slow test classes are tagged (`BuildLevels.SLOW`), `./mvnw verify -Pfast` runs the other 3,887 tests in about five and a half minutes where the full build runs 3,994 in about 22, CI runs the full build and both frontend suites on pushes to `v1` and `main` (its first run not yet read), and the Notes below say which build runs when. The slow transfer-matching query is not fixed; §19.5 lists what it would take. 10-16, "Bulk statement upload" (plan §22; step notes in §13), is built: one file on the Import tab is the single import, unchanged; several at once (at most 20, chosen or dropped anywhere on the page) are listed first, each with the account `POST /api/imports/check` suggests (`AccountSuggester`: the file's contents, then its name; a suggestion the user sets or corrects on that screen) and its period, then imported one at a time through `POST /api/accounts/{id}/imports` by account and period, oldest first, and summed up once (`GET /api/statements/totals`, counted in SQL). The batch lives in the page (`BatchImport.tsx`): no background job, and a lock or a closed page part-way leaves the files already imported in and the rest not started. Transfer detection stays after each file: once after the last is not always the same result (`BatchTransferDetectionTest` holds the counterexample), so nothing in the import, its writer, its listeners or `transfer` changed. Requirements v1.96. Chat dev set is version 11 (64 questions without `-Deval.edition=2`, 86 with it: the 22 MULTI_YEAR ones run only with the flag). Next, each on its own prompt: the four runs of 10-12 and 10-13a, then 10-13b, then 10-9a to 10-9c (the public proof of concept), then the parked 10-1 rerun and 10-2 to 10-6. Step ids are never renumbered, so the plan's tables, not the numbers, give the order. Phase 9 complete (tag `phase-9-done`): Corgi on three paths (Cloud = Bedrock, Self-hosted = an EC2 GPU instance through Tailscale, Local = Ollama), chosen in Settings without restart; the paths compared in docs/eval/tiers.md; requirements v1.82. Plan: docs/plans/phase-9.md (decisions in §16; step notes in §15; known limitations §10). Local (AI-10) is Built but not measured: step 9d is deferred, since the owner has no GPU Ollama can use. "Path" means where Corgi runs (Cloud / Self-hosted / Local); "tier" means a model's size. I make no live AI call and no EC2 or Tailscale action: the owner runs every eval, create/destroy script, Start and Stop. Never read, print or copy a Tailscale auth key or any AWS key. Phase 8 complete (tag `phase-8-done`): encryption at rest (an encrypted volume), unlock and auto-lock, login and HTTPS for phone access (tested on a real Android phone), the Corgi prompt (`chat-10`); requirements v1.80. Plan: docs/plans/phase-8.md (decisions in §16; step notes after §15; known limitations §12). Vault tests that need native Postgres run with `./mvnw verify -Pvault-it`; they make throwaway images in temp folders and never touch the owner's vault. PDF parsers, OCR, local PDF extraction and the vision role are the roadmap's "Later enhancements" (aspirational, outside the layers); CSV and OFX/QFX are the POC's formats. Phase 7 complete (tag `phase-7-done`): docs/plans/phase-7.md (decisions in §13; step notes, phase summary, known limitations and Backlog after the step 8 notes). Corgi is the UI's display name for all AI (one constant, `AI_NAME`); chat runs prompt `chat-14` from Phase 10 step 10-15 (`chat-13` from step 10-13a, `chat-12` from step 10-12, `chat-11` from step 10-10, `chat-10` from Phase 8 step 0, `chat-9` before; the chat holdout was measured on `chat-9`). Every number on screen comes from the API; the frontend never computes a total, average or percent (`formatCost` rounds an estimated cost to the cent for display, nothing else rounds). If a 7e-style frontend test failure recurs, keep `frontend/test-reports/vitest.json` and record the names (phase-7.md step 8 notes). Phase 6 complete (tag `phase-6-done`): docs/plans/phase-6.md (decisions in §18; step notes 1–9b; the Phase 7 backlog: h-u10, h-x06, the holdout guard per set, Haiku's search fallback, the conservative cost estimator). Chat runs on Sonnet 4.6 at `max-turn-cost` 0.15, Haiku 4.5 at 0.05 the budget option; the chat holdout has been evaluated once (56/58, docs/eval/README.md "Holdout") and is never run again. Phase 5 complete: docs/plans/phase-5.md (phase summary, known limitations and Backlog; totals report docs/eval/phase-5-totals.md; no AI anywhere in analytics). Phase 4 complete: docs/plans/phase-4.md (accuracy report docs/eval/phase-4-accuracy.md; the holdout has been evaluated once and is never run again; open items in its Backlog). Phase 3c complete: docs/plans/phase-3c.md.

## Notes
- **Build levels (Phase 10 step 10-14, plan §19).** After each step, run the fast build,
  `cd backend && ./mvnw verify -Pfast` (everything except the test classes tagged `slow`,
  `com.finalysis.support.BuildLevels`: edition 2's ten years and any class over about 20 seconds), plus the test
  classes of the area changed, tagged or not (`./mvnw verify -Pfast` then `./mvnw test -Dtest=...`). Run the frontend
  suites (`npm test`, `npm run test:layout`) only if frontend files changed. Run the full build,
  `./mvnw clean verify`, only before an eval rerun, before a merge to `main`, or when the owner asks. A new test
  class that imports edition 2 or takes over about 20 seconds gets `@Tag(BuildLevels.SLOW)`.
- CI (`.github/workflows/ci.yml`) runs the full backend build, `npm test` and `npm run test:layout` on every push to
  `v1` and `main`, with no credentials, secrets or evals. It does not replace the local runs above.
- Before any Maven run (`verify -Pfast`, `test`, `clean verify`), the owner's backend must be stopped and the Java
  extension's auto-build off (`java.autobuild.enabled: false`): they all use `backend/target`.
- **Check before any Maven run, every time:** nothing is listening on `127.0.0.1:8080`
  (`lsof -nP -iTCP:8080 -sTCP:LISTEN`), and no java process runs from `backend/target/classes`
  (`pgrep -fl backend/target/classes`). If either is there, stop and tell the owner before building; never build
  under a running backend, and never stop the owner's process.
- Never start the layout checks (`npm run test:layout`) while a Maven run is in progress. Run the Maven builds,
  `npm test` and `npm run test:layout` one at a time, each under `caffeinate` and started with the load average
  under 6, and record each command's own exit code (not a pipe's).
- This Mac idle-sleeps after one minute. For a chain of runs, hold one `caffeinate -i -s` across the whole chain,
  not only around each command: between two commands the machine can fall asleep, and tests then fail with timeouts
  (`pmset -g log` shows it; Phase 10 step 10-13b notes).
