# Finalysis Ledger Roadmap

**Version:** 8 · **Date:** 2026-12-04 · **Requirements:** `docs/requirements.md` v1.89

This file supersedes "Finalysis Roadmap V4", which was kept outside the repo. Requirement ids and phase numbers are
unchanged; the requirements file stays the source of truth for each requirement's wording, phase and status.

## How to read this

The roadmap has four layers, and each one builds on the one below it:

1. **Your books:** know where your money went.
2. **Your plan:** decide where it should go.
3. **Your education:** understand the choices.
4. **Your accountant:** act on the choices.

Nothing in a higher layer ships before the layer below is complete. Phase numbers predate the layers and are kept, so a
layer can hold phases that aren't consecutive (Phase 15 is in Layer 1, Phase 14 in Layers 2 and 3); the layer, not
the number, decides the order. These layers are not the three ingestion layers in requirements §2.

| Layer | Phases | Status |
|---|---|---|
| 1. Your books | 1–6, 7, 7b, 8–13, 15 | Phases 1–9 and 7b done |
| 2. Your plan | Goals (phase to be assigned), 14 | Future |
| 3. Your education | None assigned | Future |
| 4. Your accountant | None (ids keep their old numbers) | Out of scope (listed, not built) |

---

## Layer 1: Your books

**What it is for.** Knowing where your money went: import statements from every account, categorize them, compute
monthly totals and trends, raise alerts, and answer questions about your own data, with every figure traceable to a
statement line. This layer is the shippable product. The AI categorizes, extracts and explains; SQL and Java do the
math (GR-01).

**Status: Phases 1–9 done (with 7b); Phase 10 next; the rest future.**

| Phase | Scope | Requirement ids | Status |
|---|---|---|---|
| 1 | Project setup, synthetic sample data | QA-01, QA-02 (CI, deferred) | Done (QA-02 Planned) |
| 2 | Accounts and data model | DAT-01–DAT-08 | Done |
| 3, 3a, 3c | Ingestion: OFX/QFX, CSV, dedup, transfers, review queue | ING-01–ING-07, ING-10, ING-13, SEC-10, SEC-11 | Done (SEC-11 Planned until the first CSV export) |
| 3b | PDF parsers (paused after step 5; the rest moved to [Later enhancements](#later-enhancements)) | SEC-09 (ING-08, ING-11, ING-12 moved) | SEC-09 Done |
| 4 | Categorization: rules, then AI on redacted text | CAT-01–CAT-05, CAT-08, SEC-01, SEC-02, SEC-08 | Done |
| 5 | Analytics and alerts, no AI | ANA-01, ANA-03, ANA-06–ANA-08, ANA-02, ANA-04 | Done (ANA-02 and ANA-04 Planned for their remaining parts) |
| 6 | Chatbot backend: read-only tools, grounding, citations, memory | CHT-01–CHT-06, ANA-05, SEC-03 | Done |
| 7 | Chat UI, dashboard, upload page, polish (`docs/plans/phase-7.md`) | UI-01, UI-02 (step 7d), UI-03–UI-05, UI-07, UI-08 (decision; localhost binding) | Done (UI-08 Planned: phone access is Phase 8) |
| 7b | Goals tab shell | GOAL-06 (the tab only) | Done (GOAL-06 Planned for Layer 2) |
| 8 | Encryption at rest (an encrypted volume), unlock and auto-lock, login and HTTPS for phone access, the Corgi prompt (`docs/plans/phase-8.md`) | UI-08 (login and HTTPS), SEC-04, SEC-06, SEC-07, SEC-12 | Done (tag `phase-8-done`) |
| 9 | Corgi's three paths, chosen in Settings without a restart: Cloud (Bedrock), Self-hosted (an EC2 GPU server through Tailscale, with its template, scripts, watchdog, billing alarm and Start/Stop) and Local (Ollama); small open models benchmarked on Bedrock; the eval harness on Ollama; per-path settings (`docs/plans/phase-9.md`, `docs/eval/tiers.md`) | AI-03, AI-07, AI-08–AI-12, AI-05 (`num_ctx`), QA-04 (part), SEC-01 and UI-05 (per path) | Done (tag `phase-9-done`); AI-10 Local Built, not yet measured (step 9d deferred) |
| 10 | First the rename to "Finalysis Ledger", benchmark edition 2 and the public proof of concept; then Corgi's backlog from Phase 9, Plan with Corgi, recovery-key rotation and a second Self-hosted region ([Phase 10](#phase-10-next)) | UI-09, QA-01, QA-04, QA-05 (part), CHT-06, CAT-03, SEC-06, AI-08 | In progress (10-7 done; 10-8 built, its runs pending; step 10-1's code done; reordered 2026-12-02) |
| 11 | Portfolio polish: README, setup script, demo mode, ADRs | QA-05–QA-07 | Future |
| 12 | Categorization experiments | CAT-06, CAT-07 | Future |
| 13 | Finalysis MCP server (read-only). Part 1 (the server, its switch as an API, its call log) was built early, as Phase 10 step 10-17 (`docs/plans/phase-10.md` §23); part 2 (its screens: Settings → Outside AI clients and the access log) as step 10-18 (§24). No client has been connected yet | INT-01, INT-02 | Built in Phase 10 (2026-12-21) |
| 15 | Bookkeeping: monthly close, tax tags, receipts, rental ledger, net worth, document vault | ACC-01–ACC-07 | Future |
| None | Frontier assist (opt-in, anonymized summaries) | INT-03 | Proposed |

AI-01 (model roles) and AI-06 (token log) are cross-cutting: built in Phases 4 and 6, and Planned until every role is
used. ANA-04's missing and changed bills are in the Phase 5 backlog, with no phase yet.

### Phase 9 (done)

Done 2026-11-05, tag `phase-9-done`. Corgi runs on one of three paths, chosen in Settings → Corgi without a restart:
Cloud (Bedrock, with the `aws` profile), Self-hosted (Ministral 3 14B on a g6.xlarge in the owner's AWS account,
reached only through Tailscale) and Local (Ollama on this computer). Measured side by side in `docs/eval/tiers.md`:
chat 57/58 on Sonnet 4.6, 49 on the 14B at full precision, 48 on the server; categorization 95.9% on Haiku 4.5 and
95.3% on the 14B at its 0.85 threshold; search by meaning 24 of 25 targets on nomic, 1 on Titan. Local is built and
tested against a stub but not measured: step 9d, the laptop measurements, is deferred, since the owner's 2019 Intel
MacBook has no GPU Ollama can use. The plan as approved is `docs/plans/phase-9.md` (decisions in §16, step notes in §15,
known limitations §10, Phase 10 candidates §11). Its original roadmap row (eval suites and benchmarks, then a separate
local-AI phase) became the three paths in one phase.

### Phase 10 (next)

Reordered on 2026-12-02 (roadmap version 7; `docs/plans/phase-10.md` §12, "Addendum: priority change"). Three steps
are current and come first, in this order; the requirement ids marked new are proposed in the plan and are added to
the requirements by their own steps:

1. **Step 10-7: rename the product to "Finalysis Ledger"** (UI-09). **Done 2026-12-02.** Display name only: the repo,
   packages, config and infra names are unchanged, and Corgi stays.
2. **Step 10-8: benchmark edition 2** (QA-01, QA-04). **Done 2026-12-04**, with its runs and the comparison in `docs/eval/tiers.md`. Trimmed to one
   step (`docs/plans/phase-10.md` §14): ten years of synthetic data (2016-10 to 2026-09, one household, six accounts,
   10,012 transactions), reproducible from a seeded generator script committed in place of the rows, its last six
   months edition 1 byte for byte; the loader extended for it, with import times; a chat dev set version 7 with twelve
   multi-year questions; a categorization run scored against the generator's key. Then the same models on six months
   and on ten years (Sonnet 4.6 and Ministral 3 14B on Bedrock), and an edition-2 section in `docs/eval/tiers.md`.
   **Added 2026-12-04 (roadmap version 8), after 10-8 and before 10-9: step 10-10, seeing past 24 months**
   (CHT-01, CHT-04, CHT-05, ANA-01, ANA-07; `docs/plans/phase-10.md` §15). **Built and measured 2026-12-04** (`docs/eval/tiers.md`, "Edition 2": Sonnet
   4.6 71 of 75 on ten years, Ministral 3 14B 59). An account's closed date in the UI became step 10-11 (§16), and grounding of dates with
   three other turn fixes step 10-12 (§17). **Step 10-11 was renamed "The UI for ten years" and built 2026-12-07**
   (UI-01, UI-02, CAT-02, CAT-04, DAT-01 notes), after the owner loaded edition 2 into a real vault: every month with
   data reachable through a year-then-month picker (the 24-month cap was the shell's own), years on dates in lists
   that span them, the review list grouped by merchant with one action per merchant, a notice on the Overview while
   transactions wait for Corgi, and the closed date; three Corgi findings of that check went to 10-12, which was
   rescoped the same day into two commits (phase-10.md §17), both built: 10-12a (citations, the raw-figures card,
   tools) and 10-12b (figures that answer something else, grounding, prompt `chat-12`, dev set version 9); its four
   chat runs are the owner's. The first
   edition 2 run showed a model taking a tool's 24-month default range for the start of the data. The limit stays;
   the context block and the results say what lies before it, a yearly-totals tool covers any range in one row a
   year, merchants carry first and last seen dates, and an account's closed date can be set in the UI. Built after
   the owner's edition 2 runs, so the findings are published as measured first.
   **Step 10-13a, "Tax-deductible mark" (ACC-02 in part, moved from Phase 15), was added and built 2026-12-07**
   (phase-10.md §18): a mark with a type and a note that only the user sets, a merchant rule, a filter and a
   year's CSV export, and two optional parameters on two of Corgi's tools; prompt `chat-13`, dev set version 10.
   **Step 10-13b, "Receipts" (ACC-03 in part, moved from Phase 15), was built the same day** (§20): files
   attached to a transaction, kept in the vault and never sent anywhere; the export as a ZIP. Step 10-14 (§19)
   split the build into a fast and a full level.
3. **Step 10-9: a public-facing proof of concept** (QA-05, new QA-08). Merge `v1` to `main` and tag `poc-1`, with the
   README rewritten for a first-time visitor (10-9a); a static site on GitHub Pages, with no backend, built from the
   architecture material with the security section emphasized, the blog series, the model ladder and the three-path
   comparison (10-9b); a short demo recording (10-9c). The README and the demo are QA-05's, pulled forward from
   Phase 11; the Phase 11 row keeps the rest (QA-06, QA-07).

Parked after 10-7 to 10-9, in this order, with the step numbers they were planned under:

1. **The "[amount]" history artifact** (CHT-06): a model copied a figure placeholder from the stripped history into a
   shown answer (`phase-9.md` §11). The code is done (step 10-1, `1ccee07`); its rerun on the server waits, since
   us-east-1d had no capacity on 2026-12-02.
2. **Examples overconfidence and calibration** (CAT-03): Ministral's wrong categorizations are confident; a
   per-model examples floor, and the 0.85 threshold measured on more than 16 AI items.
3. **Plan with Corgi**, from the owner's idea notes (`docs/ideas/`, not yet in the repo).
4. **Recovery-key rotation** (SEC-06).
5. **Self-hosted in a second region** (AI-08), for when a region's zones have no capacity.
6. **gpt-oss-120b on a g6.12xlarge** (QA-04), once the 48-vCPU quota is approved.

Later, no phase yet: Phase 9 step 9d's Local measurements (with AI-02's model tiers, AI-04's loading, AI-05's KV cache
and keep-alive, and UI-06's notice, which need the same hardware); lock before sleep; field-level encryption (SEC-05);
kept statement copies listed and downloadable; document Q&A (CHT-07).

### Phase 7 (done)

Done 2026-10-26, tag `phase-7-done`; summary, known limitations and backlog in `docs/plans/phase-7.md` (§11, after
the step 8 notes). Phase 8 also takes the Corgi system prompt, h-u10 and h-x06. Plan approved: `docs/plans/phase-7.md` (decisions in §13). It narrows the scope below: UI-02 moved to Phase 8 (its
first item) and came back as step 7d on 2026-10-26 (the Import tab), ANA-02's fixed vs. discretionary waits (phase to be assigned), UI-08 is decided as localhost only until
Phase 8's login and HTTPS, and every Phase 6 backlog item waits (the holdout guard for Phase 9). The scope as first
listed:

- **Chat UI** replacing the minimal Phase 6 test page: the chat panel (UI-03), citations that open the source
  statement line (UI-04), and the cloud-AI banner (UI-05).
- **Dashboard from the approved mockup** (UI-01): the **Main** screen (KPI tiles, data-quality tile, cash-flow chart,
  spending donut, details panel, alerts with their basis, recurring charges, tabs Dashboard / Goals / Chat), the
  **Mobile** layout (UI-07) with its access approach (UI-08), the upload page and review queue (UI-02), and fixed vs.
  discretionary spending (ANA-02).
- **Phase 7b: Goals tab shell** from the same mockup: the tab and its layout with an empty state. Goal records,
  evaluation and the advisor note are Layer 2.
- **Polish** across the app.
- **Candidates from the Phase 6 backlog** (`docs/plans/phase-6.md`, "Phase 7 backlog"), to be chosen in the plan:
  - h-u10: figures where a refusal was expected (a month with no rows).
  - h-x06: no tool for a share of income.
  - The holdout guard is per set, not per model.
  - Haiku 4.5 skips the multi-step search fallback about half the time.
  - The cost estimator is conservative.

---

## Layer 2: Your plan

**What it is for.** Deciding where your money should go, judged only on your own data. Goals are structured records
evaluated each month from the Layer 1 analytics totals, with every gap explained by the same bucket rule as the
drill-down. Each goal has a target, a date (a month, or a target date) and a funding source the app can observe in your
statements (GOAL-07). Investments are limited to holdings and contributions you entered or imported: no market data, no
advice, no forecasts.

**Status: Future.** Starts when Layer 1 is complete.

| Phase | Scope | Requirement ids | Status |
|---|---|---|---|
| To be assigned | Goals: records, monthly evaluation, gaps, the chat-drafted goal, the advisor note, the full Goals tab | GOAL-01–GOAL-07 (GOAL-06 beyond the 7b shell) | Planned |
| 14 | Surplus from cash flow; holdings and contributions against a goal | INV-01, INV-02 | Planned |

Open question for the goals plan: GOAL-03's `ON_TRACK` / `OFF_PACE` projects a partial month by days elapsed. It
describes the current month's pace from observed figures, but it should be checked against Layer 4's "no forecasts"
boundary.

---

## Layer 3: Your education

**What it is for.** Understanding the choices: explanations tied to your own numbers, such as why the savings rate
matters at your income, or what a recurring charge costs over a year. Every figure comes from a Layer 1 or Layer 2
tool result (GR-01, CHT-04); the explanation is read-only and never advice.

**Status: Future direction; no phase assigned.**

| Phase | Scope | Requirement ids | Status |
|---|---|---|---|
| None (ids keep 14) | Curated public sources with dates; repo holds URLs only; case for and against with risks; labels | INV-04–INV-07 | Planned |

INV-04 to INV-07 keep the Phase 14 number they had before the layers; it is revisited when this layer is planned.

---

## Layer 4: Your accountant

**What it is for.** Acting on the choices: anything that recommends, forecasts, or moves money. Listed so the boundary
is written down.

**Status: Out of scope (listed, not built)** for the portfolio project.

| Phase | Scope | Requirement ids | Status |
|---|---|---|---|
| None (ids keep 14) | Market data via MCP | INV-03 | Out of scope (listed, not built) |
| None (ids keep 14) | Projections and Monte Carlo simulations | INV-08 (moved from INV-02) | Out of scope (listed, not built) |
| None (ids keep 16) | Tax rules, snapshots, what-ifs, estimates, deadlines, accountant note and chat, tax package | TAX-01–TAX-10 | Out of scope (listed, not built) |

INV-03 may move to Layer 2 if valuing the user's own holdings needs prices: the boundary is no recommendations and no
forecasts, not no data.

**Why it is out of scope.** A recommendation or forecast about someone's money carries liability that a portfolio
project can't take on: "invest this," "you'll owe that," or "move money here" is advice, and getting it wrong costs the
user money. It also breaks the app's central rule: SQL and Java compute every figure from data that exists, and the
AI only explains them (GR-01); a forecast is a figure about data that doesn't exist yet, and a recommendation is a
judgment no tool result can ground (CHT-04). Moving money would also make the app write to the outside world, while
the chatbot's tools are read-only (SEC-03). Last, acting well needs market data, tax tables and live account access,
which pull a local-first app toward sending more of the user's data out (SEC-01) and holding credentials it never
needs to see.

---

## Later enhancements

**Aspirational, outside the layers.** Nothing here is scheduled, and no layer waits for it. Moved here at the Phase 8
plan's approval (2026-10-26, `docs/plans/phase-8.md` §16): CSV and OFX/QFX are the supported formats for the POC. The
Import page still accepts PDFs (checked, then refused or held as unparsed uploads), and the README says PDF support is
partial.

| Item | Requirement ids | Notes |
|---|---|---|
| PDF parsers, from Phase 3b (paused after step 5) | ING-08, ING-11, ING-12, ING-02 (PDF part) | `docs/plans/phase-3b.md`; the BoA checking layout is recognized but not read |
| OCR for scanned or photographed statements | ING-09 | Tesseract, with a vision-model fallback for low-confidence pages |
| Local-model extraction of unknown PDF layouts | ING-14 | Never Bedrock; validated by reconciliation; needs a reviewed exception to SEC-09's no-AI rule |
| The vision model role | AI-01 (vision role) | Used only by OCR's fallback |
