# December 2026 demo pack: answer key

Written by `scripts/gen-demo-pack.py --write-lock` (seed 20261223). Nothing here is worked out by hand: change the
generator, not this file. `DecemberDemoPackTest` fails when the two differ, and `DecemberDemoImportTest` holds
the figures below to what the app computes after the import. How to prepare a vault: [README.md](README.md).

Today is 2026-12-31. The December files run to 2026-12-31 and cover every day of the month for every account, so December
is a complete month in the app, not "December (partial)". Of their 127 transactions, 28 are dated after 2026-12-22,
where the pack ended before step 10-25. No transaction up to that day changed, and one was added: `INTEREST PAID PRIOR PERIOD ADJUSTMENT`,
0.37 into the Northfield Bank Savings on 2026-12-01, without which that account's file would begin on the 2nd.

**What the figures assume.** Every transaction has the category this key gives it (the generator's
`answer-key.csv`), and the transfers are linked as listed. Right after the import, before Corgi runs, the
merchants under "Left for Corgi" have no category: their money out still counts as spending, but a refund
without a category counts as income until it is categorized, so spending is higher by those refunds
(250.00 in December: the train tickets' reversal). Three December transactions have no category in this key
(the donation and the two vague names); they count as spending without a category.

## The files

Catch-up, imported by `scripts/load-sample-data.sh --catch-up` (the periods and the cards' balances are sent
with each file, so every one reconciles):

| File | Account | Format | Period | Transactions | Money in | Money out | Opening balance | Closing balance |
|---|---|---|---|---|---|---|---|---|
| `northfield-checking_2026-10.csv` | Northfield Bank Checking | CSV | 2026-10-01 to 2026-10-31 | 11 | 7,347.31 | 4,828.01 | 11,562.98 | 14,082.28 |
| `northfield-checking_2026-11.csv` | Northfield Bank Checking | CSV | 2026-11-01 to 2026-11-30 | 10 | 4,900.40 | 3,894.84 | 14,082.28 | 15,087.84 |
| `northfield-savings_2026-10.csv` | Northfield Bank Savings | CSV | 2026-10-01 to 2026-10-31 | 2 | 538.99 | 0.00 | 11,196.52 | 11,735.51 |
| `northfield-savings_2026-11.csv` | Northfield Bank Savings | CSV | 2026-11-01 to 2026-11-30 | 2 | 540.79 | 0.00 | 11,735.51 | 12,276.30 |
| `apex-visa_2026-11.csv` | Apex Rewards Visa | CSV | 2026-10-15 to 2026-11-14 | 22 | 2,398.55 | 926.85 | -2,398.55 | -926.85 |
| `summit-card_2026-10.csv` | Summit Cash Card | CSV | 2026-10-01 to 2026-10-31 | 23 | 491.02 | 585.18 | -491.02 | -585.18 |
| `summit-card_2026-11.csv` | Summit Cash Card | CSV | 2026-11-01 to 2026-11-30 | 24 | 585.18 | 555.50 | -585.18 | -555.50 |

December, in `sample-data/demo-december/december/`, imported by hand. The period is what the Import tab reads:
a CSV file's first and last printed date, the QFX file's own dates.

| File | Account | Format | Period | Transactions | Money in | Money out | Opening balance | Closing balance |
|---|---|---|---|---|---|---|---|---|
| `Northfield-Checking-x1001-2026-12-31.csv` | Northfield Bank Checking | CSV | 2026-12-01 to 2026-12-31 | 18 | 10,549.96 | 5,053.67 | 15,087.84 | 20,584.13 |
| `Northfield Savings - Transaction History.csv` | Northfield Bank Savings | CSV | 2026-12-01 to 2026-12-31 | 5 | 808.84 | 0.00 | 12,276.30 | 13,085.14 |
| `Apex_Statement_Closing_2026-12-14.csv` | Apex Rewards Visa | CSV | 2026-11-15 to 2026-12-14 | 27 | 969.02 | 3,621.10 | -926.85 | -3,578.93 |
| `Apex_RecentActivity_2026-12-31.csv` | Apex Rewards Visa | CSV | 2026-12-15 to 2026-12-31 | 18 | 42.90 | 844.55 | -3,578.93 | -4,380.58 |
| `summit-card-3001-activity-2026-12.csv` | Summit Cash Card | CSV | 2026-12-01 to 2026-12-31 | 54 | 805.50 | 1,750.33 | -555.50 | -1,500.33 |
| `Meridian-Card-Activity.qfx` | Meridian Store Card | QFX (OFX 2) | 2026-12-01 to 2026-12-31 | 5 | 62.48 | 594.15 | 0.00 | -531.67 |

Dropped on the Import tab together, each file is suggested its account:

| File | Suggested account | By |
|---|---|---|
| `Northfield-Checking-x1001-2026-12-31.csv` | Northfield Bank Checking | the last four digits in the file's name |
| `Northfield Savings - Transaction History.csv` | Northfield Bank Savings | the account's name in the file's name |
| `Apex_Statement_Closing_2026-12-14.csv` | Apex Rewards Visa | the file's contents |
| `Apex_RecentActivity_2026-12-31.csv` | Apex Rewards Visa | the file's contents |
| `summit-card-3001-activity-2026-12.csv` | Summit Cash Card | the last four digits in the file's name |
| `Meridian-Card-Activity.qfx` | none until the account is added (a credit card, last four 6402); then Meridian Store Card | the file's contents |

127 transactions in the six December files, 94 in the seven catch-up files.

Money in and out are every row of the file, transfers and card payments included; a card's balance is
negative while it owes. The two bank files print a running balance, so they reconcile on import. The three
card CSV files print none and the Import tab sends none, so they are imported with the balance unverified;
the QFX file prints its closing balance only, and a new account has no earlier statement to continue from,
so it is unverified too. The balances above are what each would reconcile to.

The Apex statement file (closing 2026-12-14) holds the second half of November: November's figures are
complete only once it is imported.

**A complete month.** The app calls a month complete when every account expected in it (every account from
its first statement on, unless it was closed earlier) has statements covering every day of the month, and
partial when a day is missing; a month none covers has no data. A statement covers its period, and a CSV
file imported on the Import tab covers its first to its last printed date and no more. So each account's
December files begin on the 1st (the Apex statement file, in November) and end on the 31st, the two Apex
files meet without a day between or in both, and the new card's file states 2026-12-01 to 2026-12-31 although
its first purchase is on 2026-12-03. Leave one file out and December is partial again.

## Totals

|  | October | November | December | October to December |
|---|---|---|---|---|
| Income | 7,386.30 | 4,941.19 | 10,608.80 | 22,936.29 |
| Spending | 3,164.07 | 3,675.47 | 8,709.99 | 15,549.53 |
| Net | 4,222.23 | 1,265.72 | 1,898.81 | 7,386.76 |
| Refunds (already in spending) | 0.00 | 0.00 | 397.55 | 397.55 |

Spending by category (refunds reduce spending, so they show as a negative line):

| Category | November | December | October to December |
|---|---|---|---|
| Bank Fees | 0.00 | 4.65 | 4.65 |
| Cash & ATM | 60.00 | 80.00 | 140.00 |
| Dining | 411.87 | 1,105.18 | 1,830.95 |
| Groceries | 477.17 | 626.01 | 1,441.14 |
| Health | 39.47 | 412.84 | 484.22 |
| Housing | 1,850.00 | 1,850.00 | 5,550.00 |
| Person-to-Person Out | 0.00 | 60.00 | 105.00 |
| Shopping | 360.17 | 3,824.53 | 4,333.37 |
| Subscriptions | 40.46 | 34.96 | 115.88 |
| Transportation | 209.94 | 611.90 | 1,001.30 |
| Utilities | 226.39 | 244.07 | 687.17 |
| Refunds & Rebates | 0.00 | -397.55 | -397.55 |
| No category in the key | 0.00 | 253.40 | 253.40 |

## Alerts

What the five checks raise for October to December with their default settings, once the categories
above are in place. The large purchase, the duplicate, the price increase and the Shopping spike need
no Corgi run: the rules know those merchants.

| Alert | Month | What | Basis |
|---|---|---|---|
| Category spike | 2026-12 | Dining | 1,105.18 spent, against an average of 360.89 for the three months before (threshold 541.34) |
| Category spike | 2026-12 | Health | 412.84 spent, against an average of 36.59 for the three months before (threshold 136.59) |
| Category spike | 2026-12 | Shopping | 3,824.53 spent, against an average of 301.20 for the three months before (threshold 451.80) |
| Category spike | 2026-12 | Transportation | 611.90 spent, against an average of 185.83 for the three months before (threshold 285.83) |
| Unusually large | 2026-12 | PIXELWORKS ELECTRONICS #118 ARLINGTON VA (Apex Rewards Visa, 2026-12-13) | 2,149.99; the category's median is 74.56 (threshold 500.00) |
| Possible duplicate | 2026-12 | SQ *BLUE BEAN CAFE 4412 (Summit Cash Card, 2026-12-09) | 2 charges of 6.75 |
| Price increase | 2026-12 | NETFLIX.COM (Apex Rewards Visa, 2026-12-06) | 17.99, after 15.49 |
| New recurring charge | 2026-12 | CINEMORA STREAMING (Apex Rewards Visa, 2026-12-18) | its third monthly charge, of 8.99 |

## Transfers

Each side is in its own file; detection links them as the second side arrives.

| Amount | Out of | On | Into | On | The sides are in |
|---|---|---|---|---|---|
| 500.00 | Northfield Bank Checking | 2026-10-02 | Northfield Bank Savings | 2026-10-02 | `northfield-checking_2026-10.csv` and `northfield-savings_2026-10.csv` |
| 1,725.28 | Northfield Bank Checking | 2026-10-13 | Apex Rewards Visa | 2026-10-15 | `northfield-checking_2026-10.csv` and `apex-visa_2026-11.csv` |
| 491.02 | Northfield Bank Checking | 2026-10-25 | Summit Cash Card | 2026-10-28 | `northfield-checking_2026-10.csv` and `summit-card_2026-10.csv` |
| 500.00 | Northfield Bank Checking | 2026-11-02 | Northfield Bank Savings | 2026-11-02 | `northfield-checking_2026-11.csv` and `northfield-savings_2026-11.csv` |
| 673.27 | Northfield Bank Checking | 2026-11-09 | Apex Rewards Visa | 2026-11-10 | `northfield-checking_2026-11.csv` and `apex-visa_2026-11.csv` |
| 585.18 | Northfield Bank Checking | 2026-11-25 | Summit Cash Card | 2026-11-28 | `northfield-checking_2026-11.csv` and `summit-card_2026-11.csv` |
| 500.00 | Northfield Bank Checking | 2026-12-02 | Northfield Bank Savings | 2026-12-02 | `Northfield-Checking-x1001-2026-12-31.csv` and `Northfield Savings - Transaction History.csv` |
| 926.85 | Northfield Bank Checking | 2026-12-09 | Apex Rewards Visa | 2026-12-10 | `Northfield-Checking-x1001-2026-12-31.csv` and `Apex_Statement_Closing_2026-12-14.csv` |
| 250.00 | Northfield Bank Checking | 2026-12-15 | Northfield Bank Savings | 2026-12-15 | `Northfield-Checking-x1001-2026-12-31.csv` and `Northfield Savings - Transaction History.csv` |
| 555.50 | Northfield Bank Checking | 2026-12-24 | Summit Cash Card | 2026-12-28 | `Northfield-Checking-x1001-2026-12-31.csv` and `summit-card-3001-activity-2026-12.csv` |

**The rival.** The transfer of 250.00 from checking to savings on 2026-12-15 has a second candidate: `COASTLINER RAIL REVERSAL`, 250.00 into the
Summit Cash Card on 2026-12-16, a day later. Imported as a batch (or one by one in the order of the table above: checking,
savings, Apex, Summit, Meridian), checking and savings link first and the reversal shows in the review queue
as a rival of that link; it is not a transfer. Imported with the Summit file before the savings file, the
app links the transfer to the reversal instead, and the savings deposit is the rival.

## Recurring charges

| Charge | What changes in December |
|---|---|
| NETFLIX.COM | 17.99 on 2026-12-06, after 15.49 since 2022-02: the price increase. |
| SPOTIFY USA | No charge. The last one is 12.99 on 2026-11-12; it was due around 2026-12-12. The card's statements now run to 2026-12-31, 49 days after that charge and more than the 45 a series may go without one, so it is listed as ended. No alert says so. |
| GOOGLE *Google One | 2.99 on 2026-12-20, as every month. |
| CINEMORA STREAMING | 8.99 on 2026-12-18: its third monthly charge (the first was 2026-10-18), so the new-recurring alert is raised. |
| NIMBUSVAULT CLOUD STORAGE | 4.99 on 2026-12-08: brand new, a single charge. It becomes a series, and an alert, with its third charge. |

## Merchants

**The rules categorize** (no Corgi run needed): AMZN MKTP US*... (Shopping); ATM WITHDRAWAL ARLINGTON VA (Cash & ATM); BRIGHTWAY LOGISTICS PAYROLL PPD ID: 4419920113 (Income); BRIGHTWAY LOGISTICS PAYROLL YEAR-END BONUS PPD ID: 4419920113 (Income); CHIPOTLE 2291 (Dining); CITY OF ARLINGTON WATER UTIL PMT (Utilities); CLEARLINE WIRELESS AUTOPAY (Utilities); CVS/PHARMACY #04512 ARLINGTON VA (Health); DOORDASH*THAI BASIL (Dining); FOREIGN TRANSACTION FEE (Bank Fees); GIANT FOOD #0217 ARLINGTON VA (Groceries); GOOGLE *Google One (Subscriptions); HILLTOP MEDICAL GROUP PATIENT PMT (Health); INTEREST PAID PRIOR PERIOD ADJUSTMENT (Interest); INTEREST PAID RELATIONSHIP BONUS (Interest); INTEREST PAYMENT (Interest); LARKSPUR BOOKS #12 ARLINGTON VA (Shopping); LYFT *RIDE (Transportation); METRO POWER CO ONLINE PMT (Utilities); NETFLIX.COM (Subscriptions); NEW ACCOUNT WELCOME REBATE (Refunds & Rebates); NON-NORTHFIELD ATM FEE (Bank Fees); PARKSIDE PROPERTY MGMT RENT WEB PMT (Housing); PIXELWORKS ELECTRONICS #118 ARLINGTON VA (Shopping); SAFEWAY #1234 ARLINGTON VA (Groceries); SHELL OIL 57442 ARLINGTON VA (Transportation); SQ *BLUE BEAN CAFE 4412 (Dining); TARGET 00023481 ARLINGTON VA (Shopping); TARGET 00023481 ARLINGTON VA REFUND (Refunds & Rebates); TINKERTOWN TOYS #31 FAIRFAX VA (Shopping); TINKERTOWN TOYS #31 FAIRFAX VA REFUND (Refunds & Rebates); TRADER JOE S #662 ARLINGTON VA (Groceries); TST* NAKAMURA RAMEN (Dining); UBER *TRIP (Transportation); ZELLE PAYMENT TO MARISOL T EVERHART (Person-to-Person Out).

**Left for Corgi**, with the category this key expects: CINEMORA STREAMING (Subscriptions); COASTLINER RAIL (Transportation); COASTLINER RAIL REVERSAL (Refunds & Rebates); COMMONWEALTH DMV VEH REG RENEWAL (Transportation); LIBRAIRIE DU PONT PARIS FR (Shopping); MERIDIAN DEPT STORE #204 ARLINGTON VA (Shopping); MERIDIAN.COM ONLINE ORDER (Shopping); NIMBUSVAULT CLOUD STORAGE (Subscriptions); PAPERMOON GIFTS ALEXANDRIA VA (Shopping); TST* OLIVE & EMBER (Dining).

**Expected to stay in review**: NORTHGATE SVCS 0092 (a vague name); RIVERBEND FOOD PANTRY DONATION (none of the app's categories is a charity); SQ *J M STUDIO (a vague name).

`ZELLE PAYMENT TO MARISOL T EVERHART` is a payment to a person: its description is never sent to a model.

## For the tax-mark demo

| Transaction | Account | Date | Amount | A fitting type |
|---|---|---|---|---|
| RIVERBEND FOOD PANTRY DONATION | Northfield Bank Checking | 2026-12-10 | 150.00 | Charitable donation |
| HILLTOP MEDICAL GROUP PATIENT PMT | Northfield Bank Checking | 2026-12-12 | 385.00 | Medical |
| CVS/PHARMACY #04512 ARLINGTON VA | Apex Rewards Visa | 2026-12-07 | 27.84 | Medical |
| COMMONWEALTH DMV VEH REG RENEWAL | Northfield Bank Checking | 2026-12-05 | 48.75 | Taxes paid, or Other |

The app never decides what is deductible; the types are the user's choice.

**The 2026 export.** With the donation marked as a charitable donation and nothing else marked, Transactions → Export for 2026
holds 1 transaction and a total of 150.00.

## Receipts

Drawn into `sample-data/demo-december/receipts/` (README.md has the command).

| File | Attach to | Account | Date | Amount | Look for |
|---|---|---|---|---|---|
| `electronics-receipt.jpg` | PIXELWORKS ELECTRONICS #118 ARLINGTON VA | Apex Rewards Visa | 2026-12-13 | 2,149.99 | the model line, `MODEL PX-55Q8A` |
| `grocery-receipt.jpg` | SAFEWAY #1234 ARLINGTON VA | Apex Rewards Visa | 2026-12-12 | 96.43 | eleven items; the page is turned three degrees |
| `pharmacy-receipt.png` | CVS/PHARMACY #04512 ARLINGTON VA | Apex Rewards Visa | 2026-12-07 | 27.84 | three items, two of them FSA eligible |

## Questions for Corgi

| Question | Tool | Expected answer |
|---|---|---|
| How much did I spend this month? | `get_month_totals` | 8,709.99 in December (income 10,608.80, net 1,898.81). The month is complete: every account's statements run to 2026-12-31. |
| What did I spend on groceries this month compared with last month? | `compare_periods` (or `get_category_totals` for both months) | 626.01 in December against 477.17 in November: 148.84 more (31.2%). |
| Which subscription went up? | `get_alerts` (or `get_recurring_charges`) | Netflix: 15.49 to 17.99 on 2026-12-06, 2.50 more (16.1%). |
| Were there any duplicate charges this month? | `get_alerts` | One possible duplicate: SQ *BLUE BEAN CAFE 4412, 6.75 twice on 2026-12-09, on the Summit Cash Card. |
| What was my biggest purchase in December? | `list_transactions` (largest first), or `get_alerts` | PIXELWORKS ELECTRONICS #118 ARLINGTON VA, 2,149.99 on 2026-12-13, on the Apex Rewards Visa. (Rent, 1,850.00, is the next largest money out.) |
| How much did I give to charity this year? | `get_yearly_totals` with `taxType`, or `list_transactions` with `taxType` | 150.00, in 1 transaction (RIVERBEND FOOD PANTRY DONATION on 2026-12-10), once it is marked tax deductible as a charitable donation. Before the mark, Corgi has nothing to find: no category is a charity. |
| How much has my Netflix price gone up since 2017? | `get_recurring_charges` with the merchant | From 9.99 in 2017 to 17.99 now: 8.00 more (80.1%). The steps: 9.99 from 2016-10, 10.99 from 2017-11, 12.99 from 2019-02, 13.99 from 2020-11, 15.49 from 2022-02, 17.99 from 2026-12. |
| How much did I spend on dining in 2026? | `get_yearly_totals` | 4,204.66 in 154 transactions, January to 2026-12-31. |
| How much have I spent on groceries since my data starts? | `get_yearly_totals` | 119,614.02, from 2016-10-02 to 2026-12-31. By year: 2016 2,635.23, 2017 11,907.51, 2018 12,734.58, 2019 11,263.92, 2020 11,641.68, 2021 12,327.09, 2022 13,296.03, 2023 12,323.91, 2024 11,429.59, 2025 12,660.58, 2026 7,393.90. |
