#!/usr/bin/env python3
"""Generates the December 2026 demo pack (docs/plans/phase-10.md section 27, step 10-21, and section 31, step 10-25,
which took it from the 22nd to the whole month; QA-01, QA-06).

The household of edition 2 (scripts/gen-sample-data.py), continued past its last statement:

    catch-up/    October and November 2026 for the four open accounts, in each account's own CSV layout, with a
                 manifest. scripts/load-sample-data.sh --catch-up imports them into a vault that holds edition 2.
    december/    six files for five accounts, 2026-12-01 to 2026-12-31, loaded by no script: they are dragged onto
                 the Import tab by hand. One account, a store card opened on 2026-12-03, is not in the vault yet.
                 Together they cover every day of December for every account, so the app has a complete month.
    receipt-text/, receipts.csv
                 the printed lines of three receipts, each matching one December transaction. The pictures are drawn
                 from them by the backend's DecemberDemoReceiptsTest (README in docs/demo/), into receipts/.
    answer-key.csv, december-manifest.csv, accounts.csv, withheld.csv, expected.json
                 what the tests read.

    scripts/gen-demo-pack.py                write sample-data/demo-december/ and check it against the lock
    scripts/gen-demo-pack.py --out DIR      write somewhere else
    scripts/gen-demo-pack.py --write-lock   after a deliberate change: rewrite sample-data/demo-december.lock and
                                            docs/demo/december-answer-key.md
    scripts/gen-demo-pack.py --key-out FILE write the answer key there instead of comparing it with the committed one

The rows are not committed: this script, its seed and its checksum (sample-data/demo-december.lock) are, and the answer
key (docs/demo/december-answer-key.md), which this script computes: nothing in it is worked out by hand. Edition 2 is
generated in memory first and must match its own lock, since the key's figures are sums over it. The alerts, transfer
pairs and totals in the key are this script's reading of the app's rules; DecemberDemoImportTest holds them to the app.

Every business, person, card issuer and number here is fictional, or one of edition 1's. Python's standard library only.
"""

import argparse
import datetime
import decimal
import hashlib
import importlib.util
import json
import os
import shutil
import sys
import tempfile

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SAMPLE = os.path.join(ROOT, "sample-data")
LOCK = os.path.join(SAMPLE, "demo-december.lock")
DEFAULT_OUT = os.path.join(SAMPLE, "demo-december")
KEY_DOC = os.path.join(ROOT, "docs", "demo", "december-answer-key.md")
OWNED = ("catch-up", "december", "receipt-text")        # the folders this script rewrites; receipts/ is left alone
OWNED_FILES = ("answer-key.csv", "december-manifest.csv", "accounts.csv", "withheld.csv", "expected.json",
               "receipts.csv")

spec = importlib.util.spec_from_file_location("gen_sample_data", os.path.join(ROOT, "scripts", "gen-sample-data.py"))
base = importlib.util.module_from_spec(spec)
spec.loader.exec_module(base)

D = datetime.date
Decimal = decimal.Decimal
money = base.money
CHK, SAV, APX, SUM = base.CHK, base.SAV, base.APX, base.SUM
NEW = "meridian-store-card"
TODAY = D(2026, 12, 31)             # the day the answers are for
LAST_DAY = D(2026, 12, 31)          # the December files end here
FIRST_PACK_DAY = D(2026, 12, 22)    # where the pack of step 10-21 ended: no row up to this day may change (FROZEN)
MONTH_START, MONTH_END = D(2026, 12, 1), D(2026, 12, 31)
ADDED_ON_THE_FIRST = "first_day_coverage"   # the tag of the one row added on or before FIRST_PACK_DAY
ACTIVE_DAYS = 45                    # finalysis.analytics.recurring: a series without a charge for longer has ended

# What step 10-21's pack was, held here so that a change to this script cannot move it: a SHA-256 over the rows dated
# up to FIRST_PACK_DAY (account, date, description, amount; sorted), their number, and a SHA-256 over the catch-up
# folder (each file's path and SHA-256, in path order). Step 10-25 added rows after that day, and one on the 1st
# (ADDED_ON_THE_FIRST), which this count leaves out; it changed none. The values are the lock's seed's: a run with
# another seed (--seed, which the tests use to see that the seed matters) is not held to them.
FROZEN = {"seed": 20261223, "rows": 192, "sha256": "384c2e66ec823602847c04737e4a0b2900109f10f1c7170f5d20e5f36a7fee69",
          "catchUp": "d6d90b7a03d31497cf926f62a12710b48dd364d95637c1a0c0148d396fe0ee97"}
MONTHS = ("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")

# slug, name, institution, type, last four
NEW_ACCOUNT = (NEW, "Meridian Store Card", "Meridian", "CREDIT_CARD", "6402")
NEW_ACCOUNT_ID = "6035550071126402"     # the card number the QFX file states; made up, like every number here
NAMES = {CHK: "Northfield Bank Checking", SAV: "Northfield Bank Savings", APX: "Apex Rewards Visa",
         SUM: "Summit Cash Card", NEW: "Meridian Store Card"}
ORDER = [CHK, SAV, APX, SUM, NEW]       # the account list's order: a batch imports in it

# Where edition 2 ends (sample-data/statements-manifest.csv): the day after, and the balance.
EDITION_END = {CHK: (D(2026, 10, 1), 1156298), SAV: (D(2026, 10, 1), 1119652), APX: (D(2026, 10, 15), -239855),
               SUM: (D(2026, 10, 1), -49102)}
APEX_SEPTEMBER_BALANCE = 172528         # the statement of 2026-09-14, which no payment in edition 1 clears

EXPENSE = ("Dining", "Groceries", "Health", "Housing", "Shopping", "Subscriptions", "Transportation", "Utilities",
           "Bank Fees", "Cash & ATM", "Mortgage", "HOA & Condo Fees", "Tolls", "Person-to-Person Out")
INCOME = ("Income", "Interest", "Person-to-Person In")
REFUNDS = "Refunds & Rebates"
NONE = ""                               # a row the key gives no category: none of the app's fits, or the name is vague

P2P = "ZELLE PAYMENT TO MARISOL T EVERHART"

# The seed rules (backend V15), as far as the pack's descriptions can meet them: (pattern, direction, category). The
# first match wins, in the rules' priority order. A description none matches is left for Corgi or for review.
RULES = [
    ("ZELLE", "OUT", "Person-to-Person Out"), ("ONLINE TRANSFER TO", "ANY", "Transfer"),
    ("ONLINE TRANSFER FROM", "ANY", "Transfer"), ("PAYMENT THANK YOU", "ANY", "Transfer"),
    ("PAYMENT - THANK YOU", "ANY", "Transfer"), ("VISA AUTOPAY", "ANY", "Transfer"),
    ("CARD ONLINE PMT", "ANY", "Transfer"), ("PAYROLL", "IN", "Income"), ("INTEREST PAYMENT", "IN", "Interest"),
    ("INTEREST PAID", "IN", "Interest"), ("ATM FEE", "OUT", "Bank Fees"),
    ("FOREIGN TRANSACTION FEE", "OUT", "Bank Fees"), ("ATM WITHDRAWAL", "OUT", "Cash & ATM"),
    ("REFUND", "IN", REFUNDS), ("REBATE", "IN", REFUNDS), (" RENT ", "OUT", "Housing"),
    ("AMZN MKTP", "OUT", "Shopping"), ("TARGET", "OUT", "Shopping"), ("NETFLIX", "OUT", "Subscriptions"),
    ("SPOTIFY", "OUT", "Subscriptions"), ("GOOGLE ONE", "OUT", "Subscriptions"), ("CHIPOTLE", "OUT", "Dining"),
    ("DOORDASH", "OUT", "Dining"), ("UBER", "OUT", "Transportation"), ("LYFT", "OUT", "Transportation"),
    ("SHELL", "OUT", "Transportation"), ("SAFEWAY", "OUT", "Groceries"), ("GIANT FOOD", "OUT", "Groceries"),
    ("TRADER JOE", "OUT", "Groceries"), ("CVS", "OUT", "Health"), ("CAFE", "OUT", "Dining"),
    ("RAMEN", "OUT", "Dining"), ("THAI", "OUT", "Dining"), ("MEDICAL", "OUT", "Health"),
    ("ELECTRONICS", "OUT", "Shopping"), ("TOYS", "OUT", "Shopping"), ("BOOKS", "OUT", "Shopping"),
    ("POWER CO", "OUT", "Utilities"), ("WATER UTIL", "OUT", "Utilities"), ("WIRELESS", "OUT", "Utilities"),
]


def rule_category(description, cents):
    upper = " " + description.upper() + " "
    for pattern, direction, category in RULES:
        if pattern in upper and (direction == "ANY" or (direction == "OUT") == (cents < 0)):
            return category
    return None


class Row:
    __slots__ = ("account", "date", "post", "description", "cents", "category", "transfer", "tags", "bank", "file")

    def __init__(self, account, date, description, cents, category, transfer=False, tags=(), post=None, bank=""):
        self.account = account
        self.date = date
        self.post = post or date
        self.description = description
        self.cents = cents              # negative: money out of the household, on every account
        self.category = category
        self.transfer = transfer
        self.tags = tuple(tags)         # what the row is in the pack for: "duplicate", "price_increase", ...
        self.bank = bank
        self.file = None


def merchant_key(description):
    """The merchant roughly as the app's cleaning leaves it: enough to tell two charges of one merchant."""
    if description.startswith("AMZN MKTP"):
        return "AMZN MKTP"
    for tail in (" REFUND", " REVERSAL"):
        if description.endswith(tail):
            return description[:-len(tail)]
    return description


# ------------------------------------------------------------------------------------------------ the three months

class Pack:
    def __init__(self, seed):
        self.seed = seed
        self.rng = base.Rng(seed)
        self.rows = []
        self.receipts = []

    def add(self, account, date, description, cents, category, transfer=False, tags=(), post=None, bank="",
            exact=False):
        if "," in description or '"' in description:
            raise ValueError("a description may not hold a comma or a quote: " + description)
        if not exact:
            # No accidental twin: the pack has one possible duplicate, and it is put there on purpose.
            while any(r.account == account and merchant_key(r.description) == merchant_key(description)
                      and r.cents == cents and abs((r.date - date).days) <= 1 for r in self.rows):
                cents += -1 if cents < 0 else 1
        row = Row(account, date, description, cents, category, transfer, tags, post, bank)
        self.rows.append(row)
        return row

    # ---- ordinary weeks

    def ordinary(self, account, first, last, habits, rng, lag=False):
        """Day by day, each habit (description, category, bank label, chance per 1000 days, low, high) may buy.
        Each habit draws from a stream of its own, so changing one leaves the others' purchases as they were."""
        for description, category, bank, chance, low, high in habits:
            own = rng.fork("%s %s" % (description, first))
            day = first
            while day <= last:
                if own.below(1000) < chance:
                    text = description
                    if text.endswith("*"):
                        text += "".join(own.pick("ABCDEFGHJKLMNPQRSTUVWXYZ0123456789") for _ in range(6))
                    cents = low + (own.below(high - low + 1) + own.below(high - low + 1)) // 2
                    post = day
                    if lag:
                        # A purchase of the first pack posts within it, as it did there.
                        post = min(day + datetime.timedelta(days=own.pick([0, 0, 1, 2])),
                                   FIRST_PACK_DAY if day <= FIRST_PACK_DAY else LAST_DAY)
                    self.add(account, day, text, -cents, category, post=post, bank=bank)
                day += datetime.timedelta(days=1)

    def apex(self):
        rng = self.rng.fork("apex")
        habits = [
            ("SAFEWAY #1234 ARLINGTON VA", "Groceries", "Groceries", 95, 2400, 11800),
            ("TRADER JOE S #662 ARLINGTON VA", "Groceries", "Groceries", 75, 3200, 10600),
            ("SHELL OIL 57442 ARLINGTON VA", "Transportation", "Gas/Automotive", 115, 2900, 5600),
            ("TARGET 00023481 ARLINGTON VA", "Shopping", "Merchandise", 55, 2400, 9800),
            ("AMZN MKTP US*", "Shopping", "Merchandise", 60, 1400, 7400),
        ]
        # Edition 1's last Apex statement ends on 2026-10-14 with nothing after 10-01, so the card's activity resumes
        # on the 15th. Purchases are dated up to two days before they post; a statement goes by the post date.
        self.ordinary(APX, D(2026, 10, 15), D(2026, 11, 30), habits, rng, lag=True)
        self.ordinary(APX, D(2026, 12, 1), LAST_DAY, habits, rng, lag=True)
        # Each statement's first and last day has a row, since the Import tab reads a CSV file's period from its rows.
        self.add(APX, D(2026, 11, 14), "SAFEWAY #1234 ARLINGTON VA", -6718, "Groceries", post=D(2026, 11, 15),
                 bank="Groceries")
        self.add(APX, D(2026, 12, 15), "TRADER JOE S #662 ARLINGTON VA", -5231, "Groceries", bank="Groceries")
        self.add(APX, D(2026, 12, 22), "SHELL OIL 57442 ARLINGTON VA", -4412, "Transportation",
                 bank="Gas/Automotive")
        # The pharmacy, now and then: never a month apart three times running, or it would read as a subscription.
        for day in (D(2026, 10, 24), D(2026, 11, 16)):
            self.add(APX, day, "CVS/PHARMACY #04512 ARLINGTON VA", -rng.between(2100, 4400), "Health",
                     post=day + datetime.timedelta(days=1), bank="Health Care")
        # The subscriptions. October's Netflix and Spotify charges post on the 15th, the first day after the
        # statement edition 1 ends with, and keep each series' monthly gap.
        self.add(APX, D(2026, 10, 11), "NETFLIX.COM", -1549, "Subscriptions", post=D(2026, 10, 15), bank="Services")
        self.add(APX, D(2026, 10, 14), "SPOTIFY USA", -1299, "Subscriptions", post=D(2026, 10, 15), bank="Services")
        self.add(APX, D(2026, 11, 6), "NETFLIX.COM", -1549, "Subscriptions", post=D(2026, 11, 8), bank="Services")
        self.add(APX, D(2026, 11, 12), "SPOTIFY USA", -1299, "Subscriptions", post=D(2026, 11, 13), bank="Services",
                 tags=("last_charge_before_a_gap",))
        self.add(APX, D(2026, 12, 6), "NETFLIX.COM", -1799, "Subscriptions", post=D(2026, 12, 7), bank="Services",
                 tags=("price_increase",))
        for day in (D(2026, 10, 20), D(2026, 11, 20), D(2026, 12, 20)):
            self.add(APX, day, "GOOGLE *Google One", -299, "Subscriptions", post=day + datetime.timedelta(days=1),
                     bank="Services")
        # A subscription that began in October: its third charge, in December, makes it a series.
        for index, day in enumerate((D(2026, 10, 18), D(2026, 11, 18), D(2026, 12, 18))):
            self.add(APX, day, "CINEMORA STREAMING", -899, "Subscriptions", bank="Services",
                     tags=("new_recurring",) if index == 2 else ())
        self.add(APX, D(2026, 12, 8), "NIMBUSVAULT CLOUD STORAGE", -499, "Subscriptions", bank="Services",
                 tags=("new_subscription",))
        # November: the purchase December's refund is for.
        self.add(APX, D(2026, 11, 7), "TARGET 00023481 ARLINGTON VA", -11842, "Shopping", post=D(2026, 11, 8),
                 bank="Merchandise", tags=("refunded_in_part",))
        self.add(APX, D(2026, 12, 5), "TARGET 00023481 ARLINGTON VA REFUND", 4217, REFUNDS, bank="Merchandise",
                 tags=("refund",))
        # December: the holidays.
        large = self.add(APX, D(2026, 12, 13), "PIXELWORKS ELECTRONICS #118 ARLINGTON VA", -214999, "Shopping",
                         post=D(2026, 12, 14), bank="Merchandise", tags=("large_purchase", "holiday_shopping"))
        for day, text, cents, bank in (
                (D(2026, 12, 2), "AMZN MKTP US*2K7QH1LM", -8436, "Merchandise"),
                (D(2026, 12, 4), "TINKERTOWN TOYS #31 FAIRFAX VA", -12790, "Merchandise"),
                (D(2026, 12, 6), "TARGET 00023481 ARLINGTON VA", -16358, "Merchandise"),
                (D(2026, 12, 9), "PAPERMOON GIFTS ALEXANDRIA VA", -7425, "Merchandise"),
                (D(2026, 12, 11), "AMZN MKTP US*9XB04TRW", -13907, "Merchandise"),
                (D(2026, 12, 16), "LARKSPUR BOOKS #12 ARLINGTON VA", -6284, "Merchandise"),
                (D(2026, 12, 19), "AMZN MKTP US*F3M8ZD2P", -9951, "Merchandise"),
                (D(2026, 12, 21), "TARGET 00023481 ARLINGTON VA", -8817, "Merchandise")):
            self.add(APX, day, text, cents, "Shopping", bank=bank, tags=("holiday_shopping",))
        grocery = self.add(APX, D(2026, 12, 12), "SAFEWAY #1234 ARLINGTON VA", -9643, "Groceries", bank="Groceries")
        pharmacy = self.add(APX, D(2026, 12, 7), "CVS/PHARMACY #04512 ARLINGTON VA", -2784, "Health",
                            bank="Health Care", tags=("pharmacy", "tax_mark_demo"))
        # A purchase in euros, and the card's fee for it on a line of its own.
        self.add(APX, D(2026, 12, 17), "LIBRAIRIE DU PONT PARIS FR", -3842, "Shopping", post=D(2026, 12, 18),
                 bank="Merchandise", tags=("foreign_currency",))
        self.add(APX, D(2026, 12, 18), "FOREIGN TRANSACTION FEE", -115, "Bank Fees", bank="Fees & Adjustments",
                 tags=("foreign_currency_fee",))
        # Two names too vague to place.
        self.add(APX, D(2026, 12, 10), "NORTHGATE SVCS 0092", -5840, NONE, bank="Services", tags=("vague",))
        self.add(APX, D(2026, 12, 19), "SQ *J M STUDIO", -4500, NONE, bank="Merchandise", tags=("vague",))
        self.receipts_for(large, grocery, pharmacy)
        # The last week of the year (step 10-25): groceries for the holiday, last-minute presents, one of the toys
        # returned, and a purchase that posts on the 31st, so the activity file runs to the month's last day. The
        # amounts are modest on purpose: the week adds no alert to those of the first pack (build_key checks).
        self.add(APX, D(2026, 12, 23), "SAFEWAY #1234 ARLINGTON VA", -4186, "Groceries", bank="Groceries",
                 tags=("holiday_week",))
        self.add(APX, D(2026, 12, 23), "TARGET 00023481 ARLINGTON VA", -5239, "Shopping", bank="Merchandise",
                 tags=("holiday_week", "holiday_shopping"))
        self.add(APX, D(2026, 12, 28), "TINKERTOWN TOYS #31 FAIRFAX VA REFUND", 4290, REFUNDS, bank="Merchandise",
                 tags=("holiday_week", "holiday_return"))
        self.add(APX, D(2026, 12, 30), "SHELL OIL 57442 ARLINGTON VA", -3867, "Transportation", post=MONTH_END,
                 bank="Gas/Automotive", tags=("holiday_week",))

    def summit(self):
        rng = self.rng.fork("summit")
        habits = [
            ("SQ *BLUE BEAN CAFE 4412", "Dining", "", 300, 575, 3400),
            ("CHIPOTLE 2291", "Dining", "", 170, 1150, 3900),
            ("DOORDASH*THAI BASIL", "Dining", "", 90, 2800, 4800),
            ("TST* NAKAMURA RAMEN", "Dining", "", 70, 2400, 4400),
            ("UBER *TRIP", "Transportation", "", 60, 900, 2600),
            ("LYFT *RIDE", "Transportation", "", 60, 900, 2800),
            ("GIANT FOOD #0217 ARLINGTON VA", "Groceries", "", 110, 1800, 7500),
        ]
        self.ordinary(SUM, D(2026, 10, 1), LAST_DAY, habits, rng)
        # December has each of them at least once, and its first and last day a row.
        self.add(SUM, D(2026, 12, 1), "SQ *BLUE BEAN CAFE 4412", -1265, "Dining")
        self.add(SUM, D(2026, 12, 3), "CHIPOTLE 2291", -2718, "Dining")
        self.add(SUM, D(2026, 12, 5), "DOORDASH*THAI BASIL", -4196, "Dining", tags=("food_delivery",))
        self.add(SUM, D(2026, 12, 8), "TST* NAKAMURA RAMEN", -3350, "Dining")
        self.add(SUM, D(2026, 12, 11), "TST* OLIVE & EMBER", -8640, "Dining")
        self.add(SUM, D(2026, 12, 6), "UBER *TRIP", -1840, "Transportation", tags=("rideshare",))
        self.add(SUM, D(2026, 12, 13), "LYFT *RIDE", -2215, "Transportation", tags=("rideshare",))
        self.add(SUM, D(2026, 12, 20), "GIANT FOOD #0217 ARLINGTON VA", -5872, "Groceries")
        self.add(SUM, D(2026, 12, 22), "CHIPOTLE 2291", -1985, "Dining")
        # The same coffee twice on one day: the possible duplicate.
        for _ in range(2):
            self.add(SUM, D(2026, 12, 9), "SQ *BLUE BEAN CAFE 4412", -675, "Dining", tags=("duplicate",), exact=True)
        # Train tickets, charged and reversed two days later. The reversal equals the day-before transfer from
        # checking to savings, to the cent: the second candidate deposit of step 10-16's rival case.
        self.add(SUM, D(2026, 12, 14), "COASTLINER RAIL", -25000, "Transportation", tags=("reversed",))
        self.add(SUM, D(2026, 12, 16), "COASTLINER RAIL REVERSAL", 25000, REFUNDS, tags=("reversal", "rival"))
        # The last week of the year (step 10-25): dinner out on the 24th, and a ride home on the 31st.
        self.add(SUM, D(2026, 12, 24), "TST* OLIVE & EMBER", -9480, "Dining", tags=("holiday_week",))
        self.add(SUM, D(2026, 12, 31), "UBER *TRIP", -2890, "Transportation", tags=("holiday_week", "rideshare"))

    def store_card(self):
        opened = D(2026, 12, 3)
        self.add(NEW, opened, "MERIDIAN DEPT STORE #204 ARLINGTON VA", -31240, "Shopping",
                 tags=("first_purchase", "holiday_shopping"))
        self.add(NEW, opened, "NEW ACCOUNT WELCOME REBATE", 6248, REFUNDS, tags=("opening_credit",))
        self.add(NEW, D(2026, 12, 12), "MERIDIAN DEPT STORE #204 ARLINGTON VA", -14875, "Shopping",
                 tags=("holiday_shopping",))
        self.add(NEW, D(2026, 12, 19), "MERIDIAN.COM ONLINE ORDER", -8620, "Shopping", tags=("holiday_shopping",))
        self.add(NEW, D(2026, 12, 26), "MERIDIAN DEPT STORE #204 ARLINGTON VA", -4680, "Shopping",
                 tags=("holiday_week",))

    def card_payment(self, account, bank_day, card_day, cents, bank_text, card_text):
        self.add(CHK, bank_day, bank_text, -cents, "Transfer", True, tags=("card_payment",))
        self.add(account, card_day, card_text, cents, "Transfer", True, tags=("card_payment",), bank="Payment")

    def owed(self, account, through):
        """What the card owes at the end of `through`, by post date."""
        return -(EDITION_END[account][1] + sum(r.cents for r in self.rows if r.account == account
                                               and r.post <= through))

    def bank(self):
        rng = self.rng.fork("bank")
        pay = lambda: 245000 + rng.between(-150, 150)
        for month in (10, 11, 12):
            first = D(2026, month, 1)
            self.add(CHK, first, "PARKSIDE PROPERTY MGMT RENT WEB PMT", -185000, "Housing")
            self.add(CHK, D(2026, month, 2), "ONLINE TRANSFER TO SAVINGS XXXXXX1002", -50000, "Transfer", True,
                     tags=("savings_transfer",))
            self.add(SAV, D(2026, month, 2), "ONLINE TRANSFER FROM CHECKING XXXXXX1001", 50000, "Transfer", True,
                     tags=("savings_transfer",))
            self.add(CHK, D(2026, month, 15), "CLEARLINE WIRELESS AUTOPAY", -(6790 + rng.between(0, 320)),
                     "Utilities")
            self.add(CHK, D(2026, month, 18), "METRO POWER CO ONLINE PMT",
                     -(9400 + rng.between(0, 2600) + (1800 if month == 12 else 0)), "Utilities")
            self.add(CHK, D(2026, month, 22), "CITY OF ARLINGTON WATER UTIL PMT", -(4300 + rng.between(0, 1100)),
                     "Utilities")
        # Every second Friday, as in edition 1. The payday of 2026-12-25 is paid early, before the holiday. From the
        # year's end the employer pays on the 15th and on the last day of the month: 2026-12-31 is the first of those
        # (step 10-25). It is drawn last, so the paychecks before it are what they were.
        for day in (D(2026, 10, 2), D(2026, 10, 16), D(2026, 10, 30), D(2026, 11, 13), D(2026, 11, 27),
                    D(2026, 12, 11), D(2026, 12, 22), D(2026, 12, 31)):
            self.add(CHK, day, "BRIGHTWAY LOGISTICS PAYROLL PPD ID: 4419920113", pay(), "Income",
                     tags=("paycheck",) if day.month == 12 else ())
        self.add(CHK, D(2026, 12, 18), "BRIGHTWAY LOGISTICS PAYROLL YEAR-END BONUS PPD ID: 4419920113", 320000,
                 "Income", tags=("bonus",))
        self.add(CHK, D(2026, 11, 5), "ATM WITHDRAWAL ARLINGTON VA", -6000, "Cash & ATM")
        self.add(CHK, D(2026, 12, 3), "ATM WITHDRAWAL ARLINGTON VA", -8000, "Cash & ATM", tags=("atm",))
        self.add(CHK, D(2026, 12, 3), "NON-NORTHFIELD ATM FEE", -350, "Bank Fees", tags=("bank_fee",))
        self.add(CHK, D(2026, 10, 24), P2P, -4500, "Person-to-Person Out")
        self.add(CHK, D(2026, 12, 4), P2P, -6000, "Person-to-Person Out", tags=("person_to_person",))
        self.add(CHK, D(2026, 12, 5), "COMMONWEALTH DMV VEH REG RENEWAL", -4875, "Transportation",
                 tags=("vehicle_registration", "tax_mark_demo"))
        self.add(CHK, D(2026, 12, 10), "RIVERBEND FOOD PANTRY DONATION", -15000, NONE,
                 tags=("donation", "tax_mark_demo"))
        self.add(CHK, D(2026, 12, 12), "HILLTOP MEDICAL GROUP PATIENT PMT", -38500, "Health",
                 tags=("medical_bill", "tax_mark_demo"))
        # A second transfer to savings, of the amount the train tickets' reversal will have a day later.
        self.add(CHK, D(2026, 12, 15), "ONLINE TRANSFER TO SAVINGS XXXXXX1002", -25000, "Transfer", True,
                 tags=("savings_transfer", "rival"))
        self.add(SAV, D(2026, 12, 15), "ONLINE TRANSFER FROM CHECKING XXXXXX1001", 25000, "Transfer", True,
                 tags=("savings_transfer", "rival"))
        # Card payments. October's Apex payment clears the September statement late, on the day the next statement
        # opens (edition 1's last statement has no payment); November's clears the rest of October's balance.
        self.card_payment(APX, D(2026, 10, 13), D(2026, 10, 15), APEX_SEPTEMBER_BALANCE, "APEX VISA AUTOPAY",
                          "PAYMENT THANK YOU")
        self.card_payment(APX, D(2026, 11, 9), D(2026, 11, 10), -EDITION_END[APX][1] - APEX_SEPTEMBER_BALANCE,
                          "APEX VISA AUTOPAY", "PAYMENT THANK YOU")
        self.card_payment(APX, D(2026, 12, 9), D(2026, 12, 10), self.owed(APX, D(2026, 11, 14)),
                          "APEX VISA AUTOPAY", "PAYMENT THANK YOU")
        self.card_payment(SUM, D(2026, 10, 25), D(2026, 10, 28), self.owed(SUM, D(2026, 9, 30)),
                          "SUMMIT CARD ONLINE PMT", "ONLINE PAYMENT - THANK YOU")
        self.card_payment(SUM, D(2026, 11, 25), D(2026, 11, 28), self.owed(SUM, D(2026, 10, 31)),
                          "SUMMIT CARD ONLINE PMT", "ONLINE PAYMENT - THANK YOU")
        # December's Summit payment (step 10-25): the 25th is a holiday, so it leaves checking on the 24th and
        # reaches the card on the 28th.
        self.card_payment(SUM, D(2026, 12, 24), D(2026, 12, 28), self.owed(SUM, D(2026, 11, 30)),
                          "SUMMIT CARD ONLINE PMT", "ONLINE PAYMENT - THANK YOU")
        # Savings: the month's interest on the last day, as in edition 1, and in December a bonus-rate credit in
        # mid-month as well (the first pack's only interest, since it ended before the month did).
        balance = EDITION_END[SAV][1]
        for month, last in ((10, 31), (11, 30)):
            balance += sum(r.cents for r in self.rows if r.account == SAV and r.date.month == month)
            interest = int(balance * 0.040 / 12 + 0.5)
            self.add(SAV, D(2026, month, last), "INTEREST PAYMENT", interest, "Interest")
            balance += interest
        self.add(SAV, D(2026, 12, 15), "INTEREST PAID RELATIONSHIP BONUS", 1500, "Interest",
                 tags=("savings_interest",))
        # The one row step 10-25 added before FIRST_PACK_DAY (the owner's decision, plan section 31.2): savings had
        # no row on the 1st, and a CSV file covers its first to its last printed date, so without one the account
        # misses a day of December and the month is partial.
        self.add(SAV, MONTH_START, "INTEREST PAID PRIOR PERIOD ADJUSTMENT", 37, "Interest", tags=(ADDED_ON_THE_FIRST,))
        balance += sum(r.cents for r in self.rows if r.account == SAV and r.date.month == 12)
        self.add(SAV, MONTH_END, "INTEREST PAYMENT", int(balance * 0.040 / 12 + 0.5), "Interest",
                 tags=("savings_interest", "month_end_interest"))

    # ---- receipts

    def receipts_for(self, large, grocery, pharmacy):
        rng = self.rng.fork("receipts")
        subtotal = 202829
        tax = int(subtotal * 6 / 100.0 + 0.5)
        if subtotal + tax != -large.cents:
            raise AssertionError("the electronics receipt does not add up")
        self.receipts.append(("electronics-receipt", "jpg", 0, large, [
            "PIXELWORKS ELECTRONICS", "STORE 118  ARLINGTON VA", "12/13/2026  14:22", "",
            "55IN 4K OLED TELEVISION", "MODEL PX-55Q8A", "SERIAL 7KQ2204418", "QTY 1" + money(subtotal).rjust(21), "",
            "SUBTOTAL" + money(subtotal).rjust(18), "SALES TAX 6.0%" + money(tax).rjust(12),
            "TOTAL" + money(-large.cents).rjust(21), "", "VISA ENDING 2001", "RETURNS WITHIN 30 DAYS",
            "KEEP THIS RECEIPT"]))
        self.receipts.append(("grocery-receipt", "jpg", 3, grocery, [
            "SAFEWAY #1234", "ARLINGTON VA", "12/12/2026  17:48", ""] + self.items(rng, -grocery.cents, [
                "WHOLE MILK 1 GAL", "LARGE EGGS 12CT", "SOURDOUGH BREAD", "BANANAS", "CHICKEN THIGHS", "BABY SPINACH",
                "CHEDDAR CHEESE", "GROUND COFFEE", "ORANGE JUICE", "PASTA SAUCE", "LAUNDRY DETERGENT"], 279, 1049) + [
            "", "ITEMS 11", "TOTAL" + money(-grocery.cents).rjust(21), "VISA ENDING 2001", "THANK YOU"]))
        self.receipts.append(("pharmacy-receipt", "png", 0, pharmacy, [
            "CVS/PHARMACY #04512", "ARLINGTON VA", "12/07/2026  09:15", ""] + self.items(rng, -pharmacy.cents, [
                "RX COPAY", "IBUPROFEN 200MG", "COUGH DROPS 30CT"], 549, 1200) + [
            "", "TOTAL" + money(-pharmacy.cents).rjust(21), "VISA ENDING 2001", "FSA ELIGIBLE ITEMS 2"]))

    @staticmethod
    def items(rng, total, names, low, high):
        """A price for each name, the last one whatever is left of the total."""
        prices = [rng.between(low, high) for _ in names[:-1]]
        prices.append(total - sum(prices))
        if prices[-1] < 100:
            raise AssertionError("the receipt's last item has nothing left: change the price range")
        return [name.ljust(21) + money(cents).rjust(5) for name, cents in zip(names, prices)]

    def generate(self):
        self.apex()
        self.summit()
        self.store_card()
        self.bank()
        return self


# ------------------------------------------------------------------------------------------------ files

def in_order(row):
    return (row.post, 0 if row.cents > 0 or row.account in (APX, SUM, NEW) else 1)


def statement_csv(account, rows, opening):
    lines = []
    balance = opening
    if account in (CHK, SAV):
        lines.append("Date,Description,Debit,Credit,Balance")
        for r in rows:
            balance += r.cents
            lines.append("%s,%s,%s,%s,%s" % (r.date.strftime("%m/%d/%Y"), r.description,
                                             money(-r.cents) if r.cents < 0 else "",
                                             money(r.cents) if r.cents >= 0 else "", money(balance)))
            if balance < 0:
                raise AssertionError("%s is overdrawn on %s" % (account, r.date))
    elif account == APX:
        lines.append("Transaction Date,Post Date,Description,Category,Amount")
        for r in rows:
            balance += r.cents
            lines.append("%s,%s,%s,%s,%s" % (r.date.isoformat(), r.post.isoformat(), r.description, r.bank,
                                             money(-r.cents)))
    else:
        lines.append("Trans. Date,Merchant Name,Amount")
        for r in rows:
            balance += r.cents
            lines.append("%02d-%s-%d,%s,%s" % (r.date.day, MONTHS[r.date.month - 1], r.date.year, r.description,
                                               money(r.cents)))
    return "\n".join(lines) + "\n", balance


def statement_qfx(rows, start, end, opening):
    """The store card's export: OFX 2, as edition 1's Apex files are, with the period and the closing balance."""
    def xml(text):
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

    balance = opening
    out = ['<?xml version="1.0" encoding="UTF-8" standalone="no"?>',
           '<?OFX OFXHEADER="200" VERSION="220" SECURITY="NONE" OLDFILEUID="NONE" NEWFILEUID="NONE"?>',
           "<OFX>", "  <SIGNONMSGSRSV1>", "    <SONRS>",
           "      <STATUS><CODE>0</CODE><SEVERITY>INFO</SEVERITY></STATUS>",
           "      <DTSERVER>%s080000.000</DTSERVER>" % (end + datetime.timedelta(days=1)).strftime("%Y%m%d"),
           "      <LANGUAGE>ENG</LANGUAGE>", "      <FI><ORG>MERIDIAN</ORG><FID>6035</FID></FI>",
           "      <INTU.BID>6035</INTU.BID>", "    </SONRS>", "  </SIGNONMSGSRSV1>", "  <CREDITCARDMSGSRSV1>",
           "    <CCSTMTTRNRS>", "      <TRNUID>1</TRNUID>",
           "      <STATUS><CODE>0</CODE><SEVERITY>INFO</SEVERITY></STATUS>", "      <CCSTMTRS>",
           "        <CURDEF>USD</CURDEF>", "        <CCACCTFROM><ACCTID>%s</ACCTID></CCACCTFROM>" % NEW_ACCOUNT_ID,
           "        <BANKTRANLIST>", "          <DTSTART>%s</DTSTART>" % start.strftime("%Y%m%d"),
           "          <DTEND>%s</DTEND>" % end.strftime("%Y%m%d")]
    for index, r in enumerate(rows):
        balance += r.cents
        stamp = r.post.strftime("%Y%m%d")
        out += ["          <STMTTRN>", "            <TRNTYPE>%s</TRNTYPE>" % ("DEBIT" if r.cents < 0 else "CREDIT"),
                "            <DTPOSTED>%s000000.000</DTPOSTED>" % stamp,
                "            <DTUSER>%s000000.000</DTUSER>" % r.date.strftime("%Y%m%d"),
                "            <TRNAMT>%s</TRNAMT>" % money(r.cents),
                "            <FITID>MD%s%05d</FITID>" % (stamp, 41 + index * 7),
                "            <NAME>%s</NAME>" % xml(r.description), "          </STMTTRN>"]
    out += ["        </BANKTRANLIST>",
            "        <LEDGERBAL><BALAMT>%s</BALAMT><DTASOF>%s</DTASOF></LEDGERBAL>" % (money(balance),
                                                                                      end.strftime("%Y%m%d")),
            "      </CCSTMTRS>", "    </CCSTMTTRNRS>", "  </CREDITCARDMSGSRSV1>", "</OFX>"]
    return "\n".join(out) + "\n", balance


# file name, account, format, first post day, last post day, how the batch import comes to suggest the account
# (AccountMatch, backend). Checking, savings and the closed joint account share one CSV layout, and so do the Summit
# card and the closed Crestline card, so those files are told apart by their names; Apex's layout is its own.
DECEMBER_FILES = [
    ("Northfield-Checking-x1001-2026-12-31.csv", CHK, "CSV", D(2026, 12, 1), LAST_DAY, "LAST_FOUR_IN_NAME"),
    ("Northfield Savings - Transaction History.csv", SAV, "CSV", D(2026, 12, 1), LAST_DAY, "ACCOUNT_NAME"),
    ("Apex_Statement_Closing_2026-12-14.csv", APX, "CSV", D(2026, 11, 15), D(2026, 12, 14), "CONTENT"),
    ("Apex_RecentActivity_2026-12-31.csv", APX, "CSV", D(2026, 12, 15), LAST_DAY, "CONTENT"),
    ("summit-card-3001-activity-2026-12.csv", SUM, "CSV", D(2026, 12, 1), LAST_DAY, "LAST_FOUR_IN_NAME"),
    # The store card's export is asked for the whole month: its dates are the request's, not the first purchase's.
    ("Meridian-Card-Activity.qfx", NEW, "QFX (OFX 2)", D(2026, 12, 1), LAST_DAY, "CONTENT"),
]
SUGGESTED = {"LAST_FOUR_IN_NAME": "the last four digits in the file's name", "ACCOUNT_NAME": "the account's name "
             "in the file's name", "CONTENT": "the file's contents"}
CATCH_UP = [
    (CHK, "2026-10", D(2026, 10, 1), D(2026, 10, 31)), (CHK, "2026-11", D(2026, 11, 1), D(2026, 11, 30)),
    (SAV, "2026-10", D(2026, 10, 1), D(2026, 10, 31)), (SAV, "2026-11", D(2026, 11, 1), D(2026, 11, 30)),
    (APX, "2026-11", D(2026, 10, 15), D(2026, 11, 14)),
    (SUM, "2026-10", D(2026, 10, 1), D(2026, 10, 31)), (SUM, "2026-11", D(2026, 11, 1), D(2026, 11, 30)),
]


def clear(out):
    for name in OWNED:
        if os.path.isdir(os.path.join(out, name)):
            shutil.rmtree(os.path.join(out, name))
    for name in OWNED_FILES:
        if os.path.isfile(os.path.join(out, name)):
            os.remove(os.path.join(out, name))
    os.makedirs(os.path.join(out, "catch-up", "statements"))
    os.makedirs(os.path.join(out, "december"))
    os.makedirs(os.path.join(out, "receipt-text"))


def put(out, name, text):
    with open(os.path.join(out, name), "w", newline="", encoding="utf-8") as f:
        f.write(text)


def write(pack, out):
    """Writes the pack; returns the December files' entries and the catch-up manifest's, for the key."""
    clear(out)
    balance = {account: EDITION_END[account][1] for account in EDITION_END}
    balance[NEW] = 0
    used = set()
    key = ["file,account,date,description,amount,expected_category,is_transfer,tags,rules"]
    manifest = ["file,account,period_start,period_end,opening_balance,closing_balance"]
    december = ["file,account,format,period_start,period_end,opening_balance,closing_balance,transactions,money_in,"
                "money_out,suggested_by"]
    entries = []

    def take(account, start, end, name):
        rows = sorted((r for r in pack.rows if r.account == account and start <= r.post <= end), key=in_order)
        if not rows:
            raise AssertionError("no rows for " + name)
        for r in rows:
            if id(r) in used:
                raise AssertionError("a row is in two files: " + r.description)
            used.add(id(r))
            r.file = name
        return rows

    def key_rows(rows):
        for r in rows:
            known = rule_category(r.description, r.cents)
            if known is not None and known != r.category:
                raise AssertionError("the rules would give %s the category %s, the key says %s"
                                     % (r.description, known, r.category or "none"))
            key.append("%s,%s,%s,%s,%s,%s,%s,%s,%s" % (r.file, r.account, r.date, r.description, money(r.cents),
                                                       r.category, "true" if r.transfer else "false",
                                                       " ".join(r.tags), "yes" if known is not None else "no"))

    for account in ORDER:
        for slug, month, start, end in CATCH_UP:
            if slug != account:
                continue
            name = "statements/%s_%s.csv" % (account, month)
            rows = take(account, start, end, "catch-up/" + name)
            text, closing = statement_csv(account, rows, balance[account])
            put(out, os.path.join("catch-up", name), text)
            manifest.append("%s,%s,%s,%s,%s,%s" % (name, account, start, end, money(balance[account]),
                                                   money(closing)))
            entries.append(("catch-up/" + name, account, "CSV", start, end, balance[account], closing, rows))
            key_rows(rows)
            balance[account] = closing
        for name, slug, kind, start, end, suggested in DECEMBER_FILES:
            if slug != account:
                continue
            rows = take(account, start, end, "december/" + name)
            if account == NEW:
                text, closing = statement_qfx(rows, start, end, balance[account])
            else:
                text, closing = statement_csv(account, rows, balance[account])
            # The period the Import tab will read: a CSV file's is its first and last printed date.
            first, last = (start, end) if account == NEW else (rows[0].post, rows[-1].post)
            if account in (APX, SUM, CHK) and (first, last) != (start, end):
                raise AssertionError("%s does not have a row on its first and last day" % name)
            put(out, os.path.join("december", name), text)
            december.append("%s,%s,%s,%s,%s,%s,%s,%d,%s,%s,%s" % (
                name, account, kind, first, last, money(balance[account]), money(closing), len(rows),
                money(sum(r.cents for r in rows if r.cents > 0)), money(-sum(r.cents for r in rows if r.cents < 0)),
                suggested))
            entries.append(("december/" + name, account, kind, first, last, balance[account], closing, rows))
            key_rows(rows)
            balance[account] = closing
    if len(used) != len(pack.rows):
        left = [r for r in pack.rows if id(r) not in used]
        raise AssertionError("%d rows are in no file, the first: %s %s %s" % (len(left), left[0].account,
                                                                              left[0].post, left[0].description))
    receipts = ["name,format,turned_degrees,file,account,date,description,amount"]
    for name, kind, turned, row, lines in pack.receipts:
        if max(len(line) for line in lines) > 30:
            raise AssertionError("a line of %s is too long to print" % name)
        put(out, os.path.join("receipt-text", name + ".txt"), "\n".join(lines) + "\n")
        receipts.append("%s,%s,%d,%s,%s,%s,%s,%s" % (name, kind, turned, row.file, row.account, row.date,
                                                     row.description, money(row.cents)))
    put(out, os.path.join("catch-up", "statements-manifest.csv"), "\n".join(manifest) + "\n")
    put(out, "december-manifest.csv", "\n".join(december) + "\n")
    put(out, "answer-key.csv", "\n".join(key) + "\n")
    put(out, "receipts.csv", "\n".join(receipts) + "\n")
    put(out, "accounts.csv", "slug,name,institution,type,last_four\n" + ",".join(NEW_ACCOUNT) + "\n")
    put(out, "withheld.csv", "description\n" + P2P + "\n")
    return entries


def digest(out):
    """One SHA-256 over the path and bytes of every file this script writes, in path order."""
    paths = [os.path.join(out, name) for name in OWNED_FILES]
    for name in OWNED:
        for folder, _, names in os.walk(os.path.join(out, name)):
            paths += [os.path.join(folder, n) for n in names]
    total = hashlib.sha256()
    for path in sorted(paths, key=lambda p: os.path.relpath(p, out).replace(os.sep, "/")):
        with open(path, "rb") as f:
            body = hashlib.sha256(f.read()).hexdigest()
        total.update(("%s %s\n" % (os.path.relpath(path, out).replace(os.sep, "/"), body)).encode())
    return total.hexdigest()


# ------------------------------------------------------------------------------------------------ edition 2

def edition_2():
    """Edition 2's rows, generated here and held to its lock: (account, date, description, cents, category, transfer)."""
    lock = base.read_lock()
    folder = tempfile.mkdtemp(prefix="edition-2-")
    try:
        base.write(base.Household(int(lock["seed"])).generate(), folder)
        if base.digest(folder) != lock["sha256"]:
            raise AssertionError("edition 2 as generated here does not match sample-data/edition-2.lock")
        rows = []
        with open(os.path.join(folder, "answer-key.csv")) as f:
            for line in list(f)[1:]:
                c = line.rstrip("\n").split(",")
                amount = Decimal(c[4])
                rows.append(Row(c[1], D(*[int(p) for p in c[2].split("-")]), c[3], int(amount * 100), c[5],
                                c[6] == "true"))
        return rows, lock["sha256"]
    finally:
        shutil.rmtree(folder)


# ------------------------------------------------------------------------------------------------ the app's rules

def cents(value):
    return int(value.quantize(Decimal("1"), rounding=decimal.ROUND_HALF_EVEN))


def month_of(day):
    return (day.year, day.month)


def spent_by_category(rows, test):
    """What the app's totals call spending per expense category: money out as a positive number, transfers aside."""
    out = {}
    for r in rows:
        if not r.transfer and r.category in EXPENSE and test(r):
            out[r.category] = out.get(r.category, 0) - r.cents
    return out


def totals(rows, test):
    """Income, spending and net as GET /api/analytics/monthly reports them, with the key's categories."""
    income = spending = refunds = uncategorized = 0
    by_category = {}
    for r in rows:
        if r.transfer or r.category == "Transfer" or not test(r):
            continue
        if r.category in INCOME or (r.category == NONE and r.cents >= 0):
            income += r.cents
        else:
            spending += r.cents
            name = r.category or "No category in the key"
            by_category[name] = by_category.get(name, 0) + r.cents
            if r.category == REFUNDS:
                refunds += r.cents
            if r.category == NONE:
                uncategorized += r.cents
    return {"income": income, "spending": spending, "net": income + spending, "refunds": refunds,
            "uncategorized": uncategorized, "byCategory": by_category}


def runs(rows):
    """The monthly series of the recurring checks: per account and merchant, charges 25 to 35 days apart."""
    by_key = {}
    for r in sorted((r for r in rows if r.cents < 0 and not r.transfer and r.category != "Transfer"),
                    key=lambda r: (r.date, -r.cents)):
        by_key.setdefault((r.account, merchant_key(r.description)), []).append(r)
    out = []
    for key in sorted(by_key):
        run = []
        for r in by_key[key]:
            if run and not 25 <= (r.date - run[-1].date).days <= 35:
                out.append(run)
                run = []
            run.append(r)
        out.append(run)
    return out


def alerts(rows, first_month, last_month):
    """The alerts the app's five checks raise from first_month to last_month, with their default settings."""
    found = []
    in_range = lambda day: first_month <= month_of(day) <= last_month
    spending = [r for r in rows if r.cents < 0 and not r.transfer and r.category != "Transfer"]
    # Category spike: the month against the average of the three months before it.
    months = list(base.months(first_month, last_month))
    for ym in months:
        now = spent_by_category(rows, lambda r: month_of(r.date) == ym)
        before = [base.previous(ym), base.previous(base.previous(ym)), base.previous(base.previous(base.previous(ym)))]
        for category in sorted(now):
            sums = [spent_by_category(rows, lambda r, m=m: month_of(r.date) == m).get(category, 0) for m in before]
            baseline = cents(Decimal(sum(sums)) / 3)
            if baseline <= 0:
                continue
            threshold = max(cents(Decimal(baseline) * 150 / 100), baseline + 10000)
            if now[category] >= threshold:
                found.append({"type": "CATEGORY_SPIKE", "month": base.label(ym), "subject": category,
                              "observed": money(now[category]), "baseline": money(baseline),
                              "threshold": money(threshold)})
    # Unusually large: at least 500.00 and three times the median of the category's charges of the 180 days before.
    for r in spending:
        if not in_range(r.date) or -r.cents < 50000 or r.category not in EXPENSE:
            continue
        history = sorted(-h.cents for h in spending if h.category == r.category
                         and r.date - datetime.timedelta(days=180) <= h.date < r.date)
        if len(history) < 5:
            continue
        median = history[(len(history) - 1) // 2]
        threshold = max(50000, 3 * median)
        if -r.cents >= threshold:
            found.append({"type": "LARGE_TRANSACTION", "month": base.label(month_of(r.date)),
                          "subject": r.description, "account": r.account, "date": str(r.date),
                          "observed": money(-r.cents), "baseline": money(median), "threshold": money(threshold)})
    # Possible duplicate: the same account, merchant and amount at most a day apart.
    seen = set()
    for index, r in enumerate(spending):
        twins = [t for t in spending if t.account == r.account and t.cents == r.cents
                 and merchant_key(t.description) == merchant_key(r.description) and abs((t.date - r.date).days) <= 1]
        first = min(t.date for t in twins)
        if len(twins) > 1 and in_range(first) and (r.account, merchant_key(r.description), r.cents, first) not in seen:
            seen.add((r.account, merchant_key(r.description), r.cents, first))
            found.append({"type": "POSSIBLE_DUPLICATE", "month": base.label(month_of(first)),
                          "subject": r.description, "account": r.account, "date": str(first),
                          "observed": str(len(twins)), "amount": money(-r.cents)})
    for run in runs(rows):
        # A price increase: a charge at least 0.50 above the two equal charges before it.
        for i in range(2, len(run)):
            if in_range(run[i].date) and run[i - 1].cents == run[i - 2].cents \
                    and -run[i].cents >= -run[i - 1].cents + 50:
                found.append({"type": "RECURRING_PRICE_INCREASE", "month": base.label(month_of(run[i].date)),
                              "subject": run[i].description, "account": run[i].account, "date": str(run[i].date),
                              "observed": money(-run[i].cents), "baseline": money(-run[i - 1].cents)})
        # A new recurring charge: the third charge of a series that began while the account was being watched.
        if len(run) >= 3 and in_range(run[2].date):
            amounts = sorted(-r.cents for r in run[:3])
            median = amounts[1]
            started = min(r.date for r in rows if r.account == run[0].account)
            if all(abs(a - median) * 100 <= median * 20 for a in amounts) and (run[0].date - started).days >= 45:
                found.append({"type": "NEW_RECURRING", "month": base.label(month_of(run[2].date)),
                              "subject": run[2].description, "account": run[2].account, "date": str(run[2].date),
                              "observed": "3", "amount": money(median)})
    order = ["CATEGORY_SPIKE", "LARGE_TRANSACTION", "POSSIBLE_DUPLICATE", "RECURRING_PRICE_INCREASE", "NEW_RECURRING"]
    return sorted(found, key=lambda a: (a["month"], order.index(a["type"]), a["subject"]))


def transfer_candidates(rows):
    """Pairs the app's detection would consider: money out of a bank account, the same amount into another account,
    at most five days apart by post date."""
    recent = [r for r in rows if r.post >= D(2026, 9, 20)]
    pairs = []
    for o in recent:
        if o.cents >= 0 or o.account not in (CHK, SAV):
            continue
        for i in recent:
            if i.cents == -o.cents and i.account != o.account and abs((i.post - o.post).days) <= 5:
                pairs.append((o, i))
    return pairs


def check_transfers(pack, history):
    """Every candidate pair is a transfer the key names, plus the one rival; returns the pairs and the rival."""
    pairs, rival = [], None
    for o, i in transfer_candidates(history + pack.rows):
        if o.transfer and i.transfer:
            pairs.append((o, i))
        elif o.transfer and "rival" in i.tags and "rival" in o.tags:
            rival = (o, i)
        else:
            raise AssertionError("an accidental transfer candidate: %s %s %s and %s %s %s"
                                 % (o.account, o.post, o.description, i.account, i.post, i.description))
    outs = [o for o, _ in pairs]
    ins = [i for _, i in pairs]
    if len(set(map(id, outs))) != len(outs) or len(set(map(id, ins))) != len(ins):
        raise AssertionError("a transfer has two candidates among the key's own transfers")
    flagged = [r for r in pack.rows if r.transfer]
    if len(flagged) != 2 * len([p for p in pairs if p[0] in pack.rows]):
        raise AssertionError("a transfer of the key has no other side")
    if rival is None:
        raise AssertionError("the rival deposit is not a candidate")
    return [p for p in pairs if p[0] in pack.rows], rival


def december_gaps(entries):
    """The days of December each account's statements leave out, as the app's CoverageMap counts them: a statement
    covers its period, the period of a file imported on the Import tab is the one write() recorded (a CSV file's
    first and last printed date, the QFX file's own dates), and a month is COMPLETE when every account expected in
    it covers every one of its days. All five accounts are open, so all five are expected."""
    gaps = {}
    for account in ORDER:
        covered = set()
        for _, slug, _, start, end, _, _, _ in entries:
            day = start
            while slug == account and day <= end:
                covered.add(day)
                day += datetime.timedelta(days=1)
        missing = [MONTH_START + datetime.timedelta(days=n) for n in range((MONTH_END - MONTH_START).days + 1)
                   if MONTH_START + datetime.timedelta(days=n) not in covered]
        if missing:
            gaps[account] = missing
    return gaps


def check_frozen(pack, out):
    """Step 10-21's pack is in this one unchanged: its rows up to FIRST_PACK_DAY, and the catch-up's bytes."""
    kept = sorted("%s,%s,%s,%s" % (r.account, r.date, r.description, money(r.cents)) for r in pack.rows
                  if r.date <= FIRST_PACK_DAY and ADDED_ON_THE_FIRST not in r.tags)
    if len([r for r in pack.rows if ADDED_ON_THE_FIRST in r.tags]) != 1:
        raise AssertionError("one row, and only one, is added on the first day")
    if len(kept) != FROZEN["rows"] or hashlib.sha256(("\n".join(kept) + "\n").encode()).hexdigest() != FROZEN["sha256"]:
        raise AssertionError("a row dated up to %s is not what the first pack had" % FIRST_PACK_DAY)
    total = hashlib.sha256()
    for folder, _, names in sorted(os.walk(os.path.join(out, "catch-up"))):
        for name in sorted(names):
            path = os.path.join(folder, name)
            with open(path, "rb") as f:
                body = hashlib.sha256(f.read()).hexdigest()
            total.update(("%s %s\n" % (os.path.relpath(path, out).replace(os.sep, "/"), body)).encode())
    if total.hexdigest() != FROZEN["catchUp"]:
        raise AssertionError("the catch-up files are not what the first pack had")


def check_last_week(pack, raised, first_packs_seed):
    """What step 10-25 promised of the days after FIRST_PACK_DAY: no merchant the first pack did not have left for
    Corgi or for review, one donation, one unusually large purchase, and no alert of a kind or subject the first
    pack did not raise."""
    unknown = lambda rows: {merchant_key(r.description) for r in rows if rule_category(r.description, r.cents) is None}
    after = [r for r in pack.rows if r.date > FIRST_PACK_DAY or ADDED_ON_THE_FIRST in r.tags]
    before = [r for r in pack.rows if r not in after]
    if not unknown(after) <= unknown(before):
        raise AssertionError("the last week has a merchant the rules do not know: %s"
                             % sorted(unknown(after) - unknown(before)))
    if any(r.category == NONE for r in after):
        raise AssertionError("the last week has a row without a category")
    if len([r for r in pack.rows if "DONATION" in r.description or "donation" in r.tags]) != 1:
        raise AssertionError("the donation is not the only one")
    kinds = sorted((a["type"], a["subject"]) for a in raised)
    if first_packs_seed and kinds != sorted(ALERTS):
        raise AssertionError("the alerts are not the first pack's eight: %s" % kinds)
    for tag in ("holiday_week", "holiday_return", "month_end_interest"):
        if not any(tag in r.tags for r in after):
            raise AssertionError("the last week lacks " + tag)
    if not any("paycheck" in r.tags and r.date == MONTH_END for r in after) \
            or not any("card_payment" in r.tags for r in after):
        raise AssertionError("the last week lacks its paycheck or its card payment")


# The alerts of October to December, by kind and subject: the first pack's, which the last week leaves as they are.
ALERTS = [
    ("CATEGORY_SPIKE", "Dining"), ("CATEGORY_SPIKE", "Health"), ("CATEGORY_SPIKE", "Shopping"),
    ("CATEGORY_SPIKE", "Transportation"), ("LARGE_TRANSACTION", "PIXELWORKS ELECTRONICS #118 ARLINGTON VA"),
    ("POSSIBLE_DUPLICATE", "SQ *BLUE BEAN CAFE 4412"), ("RECURRING_PRICE_INCREASE", "NETFLIX.COM"),
    ("NEW_RECURRING", "CINEMORA STREAMING"),
]


# ------------------------------------------------------------------------------------------------ the answer key

CHECKLIST = [
    ("two paychecks", "paycheck", 2), ("a year-end bonus", "bonus", 1),
    ("a subscription price increase", "price_increase", 1), ("a brand-new subscription", "new_subscription", 1),
    ("a possible duplicate", "duplicate", 2), ("one unusually large purchase", "large_purchase", 1),
    ("holiday shopping", "holiday_shopping", 8), ("a refund for an earlier purchase", "refund", 1),
    ("a charge reversed within days", "reversal", 1), ("a checking-to-savings transfer", "savings_transfer", 4),
    ("a card payment from checking", "card_payment", 2), ("the rival deposit", "rival", 3),
    ("an ATM withdrawal", "atm", 1), ("a bank fee", "bank_fee", 1), ("savings interest", "savings_interest", 1),
    ("a person-to-person payment", "person_to_person", 1), ("a charitable donation", "donation", 1),
    ("a medical bill", "medical_bill", 1), ("a pharmacy purchase", "pharmacy", 1),
    ("a vehicle registration fee", "vehicle_registration", 1), ("rideshares", "rideshare", 2),
    ("food delivery", "food_delivery", 1), ("two vague merchants", "vague", 2),
    ("a foreign-currency purchase", "foreign_currency", 1), ("its fee on its own line", "foreign_currency_fee", 1),
    ("a first purchase on the new card", "first_purchase", 1), ("an opening credit", "opening_credit", 1),
]


def check_list(december):
    """Every scenario of the brief is in the December files (docs/plans/phase-10.md section 27.2)."""
    for what, tag, at_least in CHECKLIST:
        if len([r for r in december if tag in r.tags]) < at_least:
            raise AssertionError("the December files lack " + what)
    in_month = [r for r in december if r.date.month == 12]
    has = lambda words: any(words in r.description for r in in_month)
    for words in ("RENT", "WIRELESS", "POWER CO", "WATER UTIL", "NETFLIX", "Google One", "SHELL OIL", "SAFEWAY",
                  "TRADER JOE", "GIANT FOOD", "BLUE BEAN CAFE", "CHIPOTLE", "DOORDASH", "NAKAMURA RAMEN",
                  "OLIVE & EMBER"):
        if not has(words):
            raise AssertionError("December has no " + words)
    if has("SPOTIFY"):
        raise AssertionError("Spotify is the subscription that does not charge in December")
    unknown = {merchant_key(r.description) for r in december if rule_category(r.description, r.cents) is None}
    if len(unknown) < 8:
        raise AssertionError("fewer than eight merchants the rules do not know")


def md_table(header, rows):
    out = ["| " + " | ".join(header) + " |", "|" + "|".join("---" for _ in header) + "|"]
    out += ["| " + " | ".join(str(c) for c in row) + " |" for row in rows]
    return out


def usd(value):
    text = money(abs(value))
    whole, fraction = text.split(".")
    groups = []
    while len(whole) > 3:
        groups.insert(0, whole[-3:])
        whole = whole[:-3]
    groups.insert(0, whole)
    return ("-" if value < 0 else "") + ",".join(groups) + "." + fraction


def percent(part, whole):
    return str((Decimal(part) * 100 / Decimal(whole)).quantize(Decimal("0.1"), rounding=decimal.ROUND_HALF_EVEN))


def build_key(pack, entries, history, seed, edition_sha):
    """The answer key as Markdown, and the same figures for the tests (expected.json)."""
    everything = history + pack.rows
    december = [r for r in pack.rows if r.file.startswith("december/")]
    in_december = lambda r: month_of(r.date) == (2026, 12)
    in_quarter = lambda r: (2026, 10) <= month_of(r.date) <= (2026, 12)
    month_totals = {base.label((2026, m)): totals(everything, lambda r, m=m: month_of(r.date) == (2026, m))
                    for m in (10, 11, 12)}
    quarter = totals(everything, in_quarter)
    raised = alerts(everything, (2026, 10), (2026, 12))
    pairs, rival = check_transfers(pack, history)
    check_list(december)
    check_last_week(pack, raised, seed == FROZEN["seed"])
    gaps = december_gaps(entries)
    if gaps:
        raise AssertionError("December is not a complete month: %s" % "; ".join(
            "%s lacks %s" % (a, ", ".join(str(d) for d in days)) for a, days in gaps.items()))

    netflix = sorted((r for r in everything if r.description == "NETFLIX.COM"), key=lambda r: r.date)
    steps = [netflix[0]] + [b for a, b in zip(netflix, netflix[1:]) if a.cents != b.cents]
    first_2017 = next(r for r in netflix if r.date.year == 2017)
    groceries = lambda test: -sum(r.cents for r in everything if r.category == "Groceries" and test(r))
    grocery_years = {}
    for r in everything:
        if r.category == "Groceries":
            grocery_years[r.date.year] = grocery_years.get(r.date.year, 0) - r.cents
    dining_2026 = [r for r in everything if r.category == "Dining" and r.date.year == 2026]
    donation = next(r for r in december if "donation" in r.tags)
    marked = [r for r in everything if "donation" in r.tags and r.date.year == 2026]
    duplicate = [r for r in december if "duplicate" in r.tags]
    large = next(r for r in december if "large_purchase" in r.tags)
    purchases = sorted((r for r in everything if in_december(r) and r.cents < 0 and not r.transfer), key=lambda r: r.cents)
    increase = next(r for r in december if "price_increase" in r.tags)
    spotify = next(r for r in pack.rows if "last_charge_before_a_gap" in r.tags)
    cinemora = [r for r in pack.rows if r.description == "CINEMORA STREAMING"]
    nimbus = next(r for r in december if "new_subscription" in r.tags)
    nov, dec = groceries(lambda r: month_of(r.date) == (2026, 11)), groceries(in_december)
    # A series is active while its account's last covered day is at most ACTIVE_DAYS after its last charge.
    apex_covered = max(e[4] for e in entries if e[1] == APX)
    spotify_quiet = (apex_covered - spotify.date).days
    last_week = [r for r in december if r.date > FIRST_PACK_DAY]
    added_first = next(r for r in december if ADDED_ON_THE_FIRST in r.tags)

    known, for_corgi, for_review = {}, {}, {}
    for r in december:
        if r.transfer:
            continue
        name = "AMZN MKTP US*..." if r.description.startswith("AMZN MKTP") else r.description
        if rule_category(r.description, r.cents) is not None:
            known[name] = r.category
        elif r.category == NONE:
            for_review[name] = "a vague name" if "vague" in r.tags else "none of the app's categories is a charity"
        else:
            for_corgi[name] = r.category

    expected = {
        "seed": seed, "edition2": edition_sha, "today": str(TODAY),
        "decemberCoverage": "COMPLETE", "latestCompleteMonth": base.label(month_of(MONTH_END)),
        "taxExport": {"year": 2026, "transactions": len(marked), "total": money(-sum(r.cents for r in marked))},
        "recurringEnded": ["SPOTIFY USA"] if spotify_quiet > ACTIVE_DAYS else [],
        "lastWeek": len(last_week),
        "files": [{"file": name, "account": account, "format": kind, "periodStart": str(start), "periodEnd": str(end),
                   "openingBalance": money(opening), "closingBalance": money(closing), "transactions": len(rows),
                   "moneyIn": money(sum(r.cents for r in rows if r.cents > 0)),
                   "moneyOut": money(-sum(r.cents for r in rows if r.cents < 0))}
                  for name, account, kind, start, end, opening, closing, rows in entries],
        "months": {label: {k: (money(v) if k != "byCategory" else {c: money(a) for c, a in sorted(v.items())})
                           for k, v in t.items()} for label, t in month_totals.items()},
        "quarter": {k: (money(v) if k != "byCategory" else {c: money(a) for c, a in sorted(v.items())})
                    for k, v in quarter.items()},
        "alerts": raised,
        "transfers": [{"outAccount": o.account, "outDate": str(o.date), "inAccount": i.account, "inDate": str(i.date),
                       "amount": money(i.cents)} for o, i in sorted(pairs, key=lambda p: (p[0].date, p[0].account))],
        "rival": {"account": rival[1].account, "date": str(rival[1].date), "description": rival[1].description,
                  "amount": money(rival[1].cents), "transferOutDate": str(rival[0].date)},
        "answers": {
            "spentThisMonth": money(-month_totals["2026-12"]["spending"]),
            "groceriesThisMonth": money(dec), "groceriesLastMonth": money(nov),
            "subscriptionUp": {"merchant": "NETFLIX.COM", "from": money(-netflix[-2].cents),
                               "to": money(-increase.cents), "date": str(increase.date)},
            "duplicate": {"description": duplicate[0].description, "date": str(duplicate[0].date),
                          "amount": money(-duplicate[0].cents), "count": len(duplicate)},
            "biggestPurchase": {"description": purchases[0].description, "date": str(purchases[0].date),
                                "amount": money(-purchases[0].cents)},
            "charityThisYear": money(-sum(r.cents for r in marked)),
            "netflixFirst": money(-netflix[0].cents), "netflixIn2017": money(-first_2017.cents),
            "netflixNow": money(-netflix[-1].cents),
            "dining2026": money(-sum(r.cents for r in dining_2026)), "dining2026Count": len(dining_2026),
            "groceriesAllTime": money(sum(grocery_years.values())),
            "groceriesByYear": {str(y): money(a) for y, a in sorted(grocery_years.items())},
        },
        "rulesKnow": sorted(known), "leftForCorgi": sorted(for_corgi), "leftForReview": sorted(for_review),
    }
    if purchases[0] is not large:
        raise AssertionError("the large purchase is not December's biggest")

    dec_t, oct_t, nov_t = month_totals["2026-12"], month_totals["2026-10"], month_totals["2026-11"]
    lines = [
        "# December 2026 demo pack: answer key",
        "",
        "Written by `scripts/gen-demo-pack.py --write-lock` (seed %d). Nothing here is worked out by hand: change the"
        % seed,
        "generator, not this file. `DecemberDemoPackTest` fails when the two differ, and `DecemberDemoImportTest` holds",
        "the figures below to what the app computes after the import. How to prepare a vault: [README.md](README.md).",
        "",
        "Today is %s. The December files run to %s and cover every day of the month for every account, so December"
        % (TODAY, LAST_DAY),
        "is a complete month in the app, not \"December (partial)\". Of their %d transactions, %d are dated after %s,"
        % (len(december), len(last_week), FIRST_PACK_DAY),
        "where the pack ended before step 10-25. No transaction up to that day changed, and one was added: `%s`,"
        % added_first.description,
        "%s into the %s on %s, without which that account's file would begin on the 2nd." % (
            usd(added_first.cents), NAMES[added_first.account], added_first.date),
        "",
        "**What the figures assume.** Every transaction has the category this key gives it (the generator's",
        "`answer-key.csv`), and the transfers are linked as listed. Right after the import, before Corgi runs, the",
        "merchants under \"Left for Corgi\" have no category: their money out still counts as spending, but a refund",
        "without a category counts as income until it is categorized, so spending is higher by those refunds",
        "(%s in December: the train tickets' reversal). Three December transactions have no category in this key" %
        usd(sum(r.cents for r in december if r.category == REFUNDS
                and rule_category(r.description, r.cents) is None and in_december(r))),
        "(the donation and the two vague names); they count as spending without a category.",
        "",
        "## The files",
        "",
        "Catch-up, imported by `scripts/load-sample-data.sh --catch-up` (the periods and the cards' balances are sent",
        "with each file, so every one reconciles):",
        "",
    ]
    catch_up = [e for e in entries if e[0].startswith("catch-up/")]
    dec_files = [e for e in entries if e[0].startswith("december/")]
    file_row = lambda e: ["`%s`" % os.path.basename(e[0]), NAMES[e[1]], e[2], "%s to %s" % (e[3], e[4]), len(e[7]),
                          usd(sum(r.cents for r in e[7] if r.cents > 0)),
                          usd(-sum(r.cents for r in e[7] if r.cents < 0)), usd(e[5]), usd(e[6])]
    header = ["File", "Account", "Format", "Period", "Transactions", "Money in", "Money out", "Opening balance",
              "Closing balance"]
    lines += md_table(header, [file_row(e) for e in catch_up])
    lines += [
        "",
        "December, in `sample-data/demo-december/december/`, imported by hand. The period is what the Import tab reads:",
        "a CSV file's first and last printed date, the QFX file's own dates.",
        "",
    ]
    lines += md_table(header, [file_row(e) for e in dec_files])
    lines += ["", "Dropped on the Import tab together, each file is suggested its account:", ""]
    lines += md_table(["File", "Suggested account", "By"], [
        ["`%s`" % f[0], NAMES[f[1]] if f[1] != NEW else "none until the account is added (a credit card, last four "
         "%s); then %s" % (NEW_ACCOUNT[4], NAMES[NEW]), SUGGESTED[f[5]]] for f in DECEMBER_FILES])
    lines += [
        "",
        "%d transactions in the six December files, %d in the seven catch-up files." % (
            sum(len(e[7]) for e in dec_files), sum(len(e[7]) for e in catch_up)),
        "",
        "Money in and out are every row of the file, transfers and card payments included; a card's balance is",
        "negative while it owes. The two bank files print a running balance, so they reconcile on import. The three",
        "card CSV files print none and the Import tab sends none, so they are imported with the balance unverified;",
        "the QFX file prints its closing balance only, and a new account has no earlier statement to continue from,",
        "so it is unverified too. The balances above are what each would reconcile to.",
        "",
        "The Apex statement file (closing 2026-12-14) holds the second half of November: November's figures are",
        "complete only once it is imported.",
        "",
        "**A complete month.** The app calls a month complete when every account expected in it (every account from",
        "its first statement on, unless it was closed earlier) has statements covering every day of the month, and",
        "partial when a day is missing; a month none covers has no data. A statement covers its period, and a CSV",
        "file imported on the Import tab covers its first to its last printed date and no more. So each account's",
        "December files begin on the 1st (the Apex statement file, in November) and end on the 31st, the two Apex",
        "files meet without a day between or in both, and the new card's file states %s to %s although" % (
            next(e[3] for e in dec_files if e[1] == NEW), next(e[4] for e in dec_files if e[1] == NEW)),
        "its first purchase is on %s. Leave one file out and December is partial again." % min(
            r.date for r in december if r.account == NEW),
        "",
        "## Totals",
        "",
    ]
    lines += md_table(["", "October", "November", "December", "October to December"], [
        ["Income"] + [usd(t["income"]) for t in (oct_t, nov_t, dec_t, quarter)],
        ["Spending"] + [usd(-t["spending"]) for t in (oct_t, nov_t, dec_t, quarter)],
        ["Net"] + [usd(t["net"]) for t in (oct_t, nov_t, dec_t, quarter)],
        ["Refunds (already in spending)"] + [usd(t["refunds"]) for t in (oct_t, nov_t, dec_t, quarter)],
    ])
    lines += ["", "Spending by category (refunds reduce spending, so they show as a negative line):", ""]
    categories = sorted(set(quarter["byCategory"]), key=lambda c: (c == "No category in the key", c == REFUNDS, c))
    lines += md_table(["Category", "November", "December", "October to December"],
                      [[c, usd(-nov_t["byCategory"].get(c, 0)), usd(-dec_t["byCategory"].get(c, 0)),
                        usd(-quarter["byCategory"].get(c, 0))] for c in categories])
    lines += ["", "## Alerts", "",
              "What the five checks raise for October to December with their default settings, once the categories",
              "above are in place. The large purchase, the duplicate, the price increase and the Shopping spike need",
              "no Corgi run: the rules know those merchants.", ""]
    words = {"CATEGORY_SPIKE": "Category spike", "LARGE_TRANSACTION": "Unusually large",
             "POSSIBLE_DUPLICATE": "Possible duplicate", "RECURRING_PRICE_INCREASE": "Price increase",
             "NEW_RECURRING": "New recurring charge"}

    def alert_row(a):
        if a["type"] == "CATEGORY_SPIKE":
            detail = "%s spent, against an average of %s for the three months before (threshold %s)" % (
                usd_text(a["observed"]), usd_text(a["baseline"]), usd_text(a["threshold"]))
            return [words[a["type"]], a["month"], a["subject"], detail]
        where = "%s, %s" % (NAMES[a["account"]], a["date"])
        if a["type"] == "LARGE_TRANSACTION":
            detail = "%s; the category's median is %s (threshold %s)" % (usd_text(a["observed"]),
                                                                        usd_text(a["baseline"]),
                                                                        usd_text(a["threshold"]))
        elif a["type"] == "POSSIBLE_DUPLICATE":
            detail = "%s charges of %s" % (a["observed"], usd_text(a["amount"]))
        elif a["type"] == "RECURRING_PRICE_INCREASE":
            detail = "%s, after %s" % (usd_text(a["observed"]), usd_text(a["baseline"]))
        else:
            detail = "its third monthly charge, of %s" % usd_text(a["amount"])
        return [words[a["type"]], a["month"], "%s (%s)" % (a["subject"], where), detail]

    lines += md_table(["Alert", "Month", "What", "Basis"], [alert_row(a) for a in raised])
    lines += ["", "## Transfers", "",
              "Each side is in its own file; detection links them as the second side arrives.", ""]
    lines += md_table(["Amount", "Out of", "On", "Into", "On", "The sides are in"], [
        [usd(i.cents), NAMES[o.account], o.date, NAMES[i.account], i.date,
         "`%s` and `%s`" % (os.path.basename(o.file), os.path.basename(i.file))]
        for o, i in sorted(pairs, key=lambda p: (p[0].date, p[0].account))])
    lines += [
        "",
        "**The rival.** The transfer of %s from checking to savings on %s has a second candidate: `%s`, %s into the"
        % (usd(rival[1].cents), rival[0].date, rival[1].description, usd(rival[1].cents)),
        "%s on %s, a day later. Imported as a batch (or one by one in the order of the table above: checking,"
        % (NAMES[rival[1].account], rival[1].date),
        "savings, Apex, Summit, Meridian), checking and savings link first and the reversal shows in the review queue",
        "as a rival of that link; it is not a transfer. Imported with the Summit file before the savings file, the",
        "app links the transfer to the reversal instead, and the savings deposit is the rival.",
        "",
        "## Recurring charges",
        "",
    ]
    lines += md_table(["Charge", "What changes in December"], [
        ["NETFLIX.COM", "%s on %s, after %s since 2022-02: the price increase." % (
            usd(-increase.cents), increase.date, usd(-netflix[-2].cents))],
        ["SPOTIFY USA", "No charge. The last one is %s on %s; it was due around 2026-12-12. %s" % (
            usd(-spotify.cents), spotify.date,
            "The card's statements now run to %s, %d days after that charge and more than the %d a series may go "
            "without one, so it is listed as ended. No alert says so." % (apex_covered, spotify_quiet, ACTIVE_DAYS)
            if spotify_quiet > ACTIVE_DAYS else
            "No alert says so: the series stays active until %d days pass without a charge." % ACTIVE_DAYS)],
        ["GOOGLE *Google One", "%s on 2026-12-20, as every month." % usd(299)],
        ["CINEMORA STREAMING", "%s on %s: its third monthly charge (the first was %s), so the new-recurring alert "
                               "is raised." % (usd(-cinemora[2].cents), cinemora[2].date, cinemora[0].date)],
        ["NIMBUSVAULT CLOUD STORAGE", "%s on %s: brand new, a single charge. It becomes a series, and an alert, with "
                                      "its third charge." % (usd(-nimbus.cents), nimbus.date)],
    ])
    lines += ["", "## Merchants", "",
              "**The rules categorize** (no Corgi run needed): " + "; ".join(
                  "%s (%s)" % (m, c) for m, c in sorted(known.items())) + ".",
              "",
              "**Left for Corgi**, with the category this key expects: " + "; ".join(
                  "%s (%s)" % (m, c) for m, c in sorted(for_corgi.items())) + ".",
              "",
              "**Expected to stay in review**: " + "; ".join(
                  "%s (%s)" % (m, why) for m, why in sorted(for_review.items())) + ".",
              "",
              "`%s` is a payment to a person: its description is never sent to a model." % P2P,
              "",
              "## For the tax-mark demo", ""]
    lines += md_table(["Transaction", "Account", "Date", "Amount", "A fitting type"], [
        [r.description, NAMES[r.account], r.date, usd(-r.cents), kind] for r, kind in (
            (donation, "Charitable donation"),
            (next(r for r in december if "medical_bill" in r.tags), "Medical"),
            (next(r for r in december if "pharmacy" in r.tags), "Medical"),
            (next(r for r in december if "vehicle_registration" in r.tags), "Taxes paid, or Other"))])
    lines += ["", "The app never decides what is deductible; the types are the user's choice.", "",
              "**The 2026 export.** With the donation marked as a charitable donation and nothing else marked, "
              "Transactions → Export for 2026",
              "holds %d transaction and a total of %s." % (len(marked), usd(-sum(r.cents for r in marked))), "",
              "## Receipts", "",
              "Drawn into `sample-data/demo-december/receipts/` (README.md has the command).", ""]
    lines += md_table(["File", "Attach to", "Account", "Date", "Amount", "Look for"], [
        ["`%s.%s`" % (name, kind), row.description, NAMES[row.account], row.date, usd(-row.cents), note]
        for (name, kind, turned, row, _), note in zip(pack.receipts, (
            "the model line, `MODEL PX-55Q8A`", "eleven items; the page is turned three degrees",
            "three items, two of them FSA eligible"))])
    lines += ["", "## Questions for Corgi", ""]
    answers = [
        ("How much did I spend this month?", "`get_month_totals`",
         "%s in December (income %s, net %s). The month is complete: every account's statements run to %s." % (
             usd(-dec_t["spending"]), usd(dec_t["income"]), usd(dec_t["net"]), LAST_DAY)),
        ("What did I spend on groceries this month compared with last month?", "`compare_periods` (or "
         "`get_category_totals` for both months)",
         "%s in December against %s in November: %s %s (%s%%)." % (
             usd(dec), usd(nov), usd(abs(dec - nov)), "more" if dec > nov else "less", percent(dec - nov, nov))),
        ("Which subscription went up?", "`get_alerts` (or `get_recurring_charges`)",
         "Netflix: %s to %s on %s, %s more (%s%%)." % (
             usd(-netflix[-2].cents), usd(-increase.cents), increase.date,
             usd(netflix[-2].cents - increase.cents), percent(netflix[-2].cents - increase.cents, -netflix[-2].cents))),
        ("Were there any duplicate charges this month?", "`get_alerts`",
         "One possible duplicate: %s, %s twice on %s, on the %s." % (
             merchant_key(duplicate[0].description), usd(-duplicate[0].cents), duplicate[0].date,
             NAMES[duplicate[0].account])),
        ("What was my biggest purchase in December?", "`list_transactions` (largest first), or `get_alerts`",
         "%s, %s on %s, on the %s. (Rent, %s, is the next largest money out.)" % (
             large.description, usd(-large.cents), large.date, NAMES[large.account], usd(-purchases[1].cents))),
        ("How much did I give to charity this year?", "`get_yearly_totals` with `taxType`, or `list_transactions` "
         "with `taxType`",
         "%s, in %d transaction (%s on %s), once it is marked tax deductible as a charitable donation. Before the "
         "mark, Corgi has nothing to find: no category is a charity." % (
             usd(-sum(r.cents for r in marked)), len(marked), donation.description, donation.date)),
        ("How much has my Netflix price gone up since 2017?", "`get_recurring_charges` with the merchant",
         "From %s in 2017 to %s now: %s more (%s%%). The steps: %s." % (
             usd(-first_2017.cents), usd(-netflix[-1].cents), usd(first_2017.cents - netflix[-1].cents),
             percent(first_2017.cents - netflix[-1].cents, -first_2017.cents),
             ", ".join("%s from %s" % (usd(-r.cents), r.date.strftime("%Y-%m")) for r in steps))),
        ("How much did I spend on dining in 2026?", "`get_yearly_totals`",
         "%s in %d transactions, January to %s." % (usd(-sum(r.cents for r in dining_2026)), len(dining_2026),
                                                    LAST_DAY)),
        ("How much have I spent on groceries since my data starts?", "`get_yearly_totals`",
         "%s, from %s to %s. By year: %s." % (
             usd(sum(grocery_years.values())), min(r.date for r in everything if r.category == "Groceries"), LAST_DAY,
             ", ".join("%d %s" % (y, usd(a)) for y, a in sorted(grocery_years.items())))),
    ]
    lines += md_table(["Question", "Tool", "Expected answer"], [list(a) for a in answers])
    lines += [""]
    return "\n".join(lines), expected


def usd_text(text):
    return usd(int(Decimal(text) * 100))


# ------------------------------------------------------------------------------------------------ main

def read_lock():
    values = {}
    if os.path.isfile(LOCK):
        with open(LOCK) as f:
            for line in f:
                if "=" in line and not line.startswith("#"):
                    name, value = line.strip().split("=", 1)
                    values[name] = value
    return values


def main():
    parser = argparse.ArgumentParser(description="Generates the December 2026 demo pack.")
    parser.add_argument("--out", default=DEFAULT_OUT, help="where to write (default: sample-data/demo-december)")
    parser.add_argument("--seed", type=int, help="the seed (default: the lock's)")
    parser.add_argument("--write-lock", action="store_true",
                        help="rewrite sample-data/demo-december.lock and docs/demo/december-answer-key.md")
    parser.add_argument("--no-check", action="store_true", help="don't compare the result with the lock and the key")
    parser.add_argument("--key-out", help="write the answer key to this file; the committed one is not compared")
    args = parser.parse_args()
    lock = read_lock()
    seed = args.seed if args.seed is not None else int(lock.get("seed", "20261223"))
    history, edition_sha = edition_2()
    pack = Pack(seed).generate()
    entries = write(pack, args.out)
    if seed == FROZEN["seed"]:
        check_frozen(pack, args.out)
    key, expected = build_key(pack, entries, history, seed, edition_sha)
    put(args.out, "expected.json", json.dumps(expected, indent=1, sort_keys=True) + "\n")
    checksum = digest(args.out)
    december = sum(len(e[7]) for e in entries if e[0].startswith("december/"))
    print("December demo pack: %d transactions in 6 December files, %d in 7 catch-up files, seed %d"
          % (december, len(pack.rows) - december, seed))
    print("Written to %s" % args.out)
    print("SHA-256 %s" % checksum)
    if args.key_out:
        with open(args.key_out, "w", newline="", encoding="utf-8") as f:
            f.write(key)
    if args.write_lock:
        with open(LOCK, "w", newline="") as f:
            f.write("# The December 2026 demo pack: what scripts/gen-demo-pack.py must produce.\n"
                    "# The rows are not committed. Rewritten only by --write-lock, after a deliberate change.\n"
                    "pack=december-2026\nseed=%d\nedition2=%s\ntransactions=%d\nsha256=%s\n"
                    % (seed, edition_sha, len(pack.rows), checksum))
        os.makedirs(os.path.dirname(KEY_DOC), exist_ok=True)
        with open(KEY_DOC, "w", newline="", encoding="utf-8") as f:
            f.write(key)
        print("Lock written: %s" % LOCK)
        print("Answer key written: %s" % KEY_DOC)
    elif not args.no_check:
        if lock.get("sha256") != checksum or lock.get("seed") != str(seed) or lock.get("edition2") != edition_sha:
            print("gen-demo-pack: the result does not match sample-data/demo-december.lock (sha256 %s, seed %s)"
                  % (lock.get("sha256"), lock.get("seed")), file=sys.stderr)
            return 1
        committed = ""
        if os.path.isfile(KEY_DOC):
            with open(KEY_DOC, encoding="utf-8") as f:
                committed = f.read()
        if not args.key_out and committed != key:
            print("gen-demo-pack: docs/demo/december-answer-key.md is not what this script writes; run it with "
                  "--write-lock", file=sys.stderr)
            return 1
        print("Matches the lock.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
