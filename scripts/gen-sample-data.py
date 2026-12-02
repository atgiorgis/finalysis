#!/usr/bin/env python3
"""Generates the synthetic sample data, edition 2 (docs/plans/phase-10.md section 14; QA-01, QA-04).

Ten years of one fictional household: 2016-10 to 2026-09, six accounts, about 10,000 transactions. The last six
months are edition 1 itself: the committed files of sample-data/statements/ are copied byte for byte, and their
manifest and answer-key rows are kept as they are. Everything before 2026-04 is generated here.

    scripts/gen-sample-data.py                  write sample-data/edition-2/ and check it against the lock
    scripts/gen-sample-data.py --out DIR        write somewhere else
    scripts/gen-sample-data.py --write-lock     after a deliberate change: rewrite sample-data/edition-2.lock
    scripts/gen-sample-data.py --stats          also print counts per account, year and category

The rows are not committed: this script, the seed and the checksum (sample-data/edition-2.lock) are. The same
seed gives the same bytes on any Python 3.8 or later: the random numbers come from the generator below (never from
Python's random module, whose methods have changed between versions) and money is integer cents throughout.

Output, in the layout of edition 1:
    statements/<account>_<yyyy-mm>.csv   each bank's own CSV layout
    statements-manifest.csv              file, account, period, opening and closing balance
    answer-key.csv                       every transaction with its category, transfer flag and anomaly
    accounts.csv                         the six accounts, two of them closed before 2026-04
    withheld.csv                         descriptions that are never sent to a model on purpose (payments to a person)

Every business, person, town, number and card issuer generated here is fictional. Python's standard library only.
"""

import argparse
import calendar
import datetime
import hashlib
import os
import shutil
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SAMPLE = os.path.join(ROOT, "sample-data")
LOCK = os.path.join(SAMPLE, "edition-2.lock")
DEFAULT_OUT = os.path.join(SAMPLE, "edition-2")

FIRST = (2016, 10)          # the first generated month
LAST = (2026, 3)            # the last generated month; edition 1 starts at 2026-04
D = datetime.date

# slug, name, institution, type, last four, closed on
ACCOUNTS = [
    ("northfield-checking", "Northfield Bank Checking", "Northfield Bank", "CHECKING", "1001", ""),
    ("northfield-savings", "Northfield Bank Savings", "Northfield Bank", "SAVINGS", "1002", ""),
    ("apex-visa", "Apex Rewards Visa", "Apex", "CREDIT_CARD", "2001", ""),
    ("summit-card", "Summit Cash Card", "Summit", "CREDIT_CARD", "3001", ""),
    ("harborline-joint", "Harborline Joint Checking", "Harborline Bank", "CHECKING", "4410", "2026-03-31"),
    ("crestline-card", "Crestline Platinum Card", "Crestline", "CREDIT_CARD", "7781", "2024-06-30"),
]
CHK, SAV, APX, SUM, JNT, CRS = [a[0] for a in ACCOUNTS]

# What edition 1 opens with (sample-data/statements-manifest.csv); the generated months must end exactly here.
V1_OPENING = {CHK: 320000, SAV: 800000, APX: -84217, SUM: -51240}

# Words of edition 1's merchants whose dev questions total "all my data" (sample-data/chat/dev.yml: d-s01, d-s02,
# d-s04, d-s05, d-s08). No generated description may contain one, or those answers would change on edition 2.
RESERVED = ("LYFT", "UBER", "DOORDASH", "CVS", "CHIPOTLE", "SKYWAVE", "PHARMACY", "PARKSIDE", "BEST BUY")


# ------------------------------------------------------------------------------------------------ random numbers

class Rng:
    """SplitMix64: a few lines, the same on every Python."""

    MASK = (1 << 64) - 1

    def __init__(self, seed):
        self.state = seed & self.MASK

    def u64(self):
        self.state = (self.state + 0x9E3779B97F4A7C15) & self.MASK
        z = self.state
        z = ((z ^ (z >> 30)) * 0xBF58476D1CE4E5B9) & self.MASK
        z = ((z ^ (z >> 27)) * 0x94D049BB133111EB) & self.MASK
        return z ^ (z >> 31)

    def below(self, n):
        return self.u64() % n

    def between(self, low, high):
        """An integer from low to high, both included."""
        return low + self.below(high - low + 1)

    def unit(self):
        return (self.u64() >> 11) / float(1 << 53)

    def pick(self, items):
        return items[self.below(len(items))]

    def weighted(self, items, weights):
        point = self.below(sum(weights))
        for item, weight in zip(items, weights):
            if point < weight:
                return item
            point -= weight
        return items[-1]

    def fork(self, label):
        """An independent stream for one part of the data, so a change in one part leaves the others as they were."""
        digest = hashlib.sha256(("%d/%s" % (self.state, label)).encode()).digest()
        return Rng(int.from_bytes(digest[:8], "big"))


# ------------------------------------------------------------------------------------------------ dates and money

def months(first, last):
    y, m = first
    while (y, m) <= last:
        yield y, m
        y, m = (y + 1, 1) if m == 12 else (y, m + 1)


def previous(ym):
    y, m = ym
    return (y - 1, 12) if m == 1 else (y, m - 1)


def following(ym):
    y, m = ym
    return (y + 1, 1) if m == 12 else (y, m + 1)


def last_day(ym):
    return calendar.monthrange(ym[0], ym[1])[1]


def label(ym):
    return "%04d-%02d" % ym


def money(cents):
    sign = "-" if cents < 0 else ""
    return "%s%d.%02d" % (sign, abs(cents) // 100, abs(cents) % 100)


def price_level(ym):
    """Prices relative to 2026: about 2.7% a year lower for each year back."""
    years = (2026 - ym[0]) + (4 - ym[1]) / 12.0
    return 1.027 ** (-years)


class Txn:
    __slots__ = ("account", "date", "description", "cents", "category", "transfer", "anomaly", "post", "bank")

    def __init__(self, account, date, description, cents, category, transfer=False, anomaly="", post=None, bank=""):
        self.account = account
        self.date = date
        self.description = description
        self.cents = cents          # negative: money out of the household, on every account (the app's convention)
        self.category = category
        self.transfer = transfer
        self.anomaly = anomaly
        self.post = post or date    # Apex prints a post date; its statements go by it
        self.bank = bank            # Apex prints its own category


# ------------------------------------------------------------------------------------------------ merchants

class Merchant:
    def __init__(self, description, category, bank, low, high, first=None, last=None, weight=10):
        self.description = description
        self.category = category
        self.bank = bank
        self.low = low              # amount range in 2026 cents
        self.high = high
        self.first = first or FIRST
        self.last = last or LAST
        self.weight = weight

    def alive(self, ym):
        return self.first <= ym <= self.last


DINING_NAMES = [
    "COPPER KETTLE", "LUNA", "MARIGOLD", "IRON SKILLET", "BLUE DOOR", "TWO OWLS", "RED CLOVER", "SALT & EMBER",
    "FIG TREE", "LITTLE HARBOR", "GOLDEN LANTERN", "STONE OVEN", "WILD THYME", "PAPER CRANE", "OLD MILL",
    "SILVER SPOON", "HAPPY GOAT", "NORTH FORK", "TIN ROOF", "CEDAR POST", "GREEN DOOR", "LAZY RIVER", "BRICKYARD",
    "FIREFLY", "JUNIPER", "MOONRISE", "PEPPERCORN", "QUARTER MOON", "RUSTY ANCHOR", "TANGERINE", "VELVET FOX",
    "WANDERING OX", "YELLOW FINCH", "ZEPHYR", "ASH & OAK", "BARLEY HOUSE", "CROOKED PINE", "DRIFTWOOD",
    "ELDERFLOWER", "FOXGLOVE", "GRANARY", "HONEYCOMB", "INDIGO", "JACKRABBIT", "KITE & KEY", "LAMPLIGHT",
    "MAPLE LEAF", "NIGHTINGALE", "ORCHARD", "PLUM STREET", "QUIET CORNER", "RIVERSTONE", "SPARROW", "THISTLE",
    "UPTOWN", "VINEYARD ROW", "WHISTLE STOP", "YARDBIRD", "BLACK SHEEP", "CORNER POST", "DAPPLED SUN", "EAST GATE",
    "FERN HOLLOW", "GOOSE CREEK",
]
# Half of these words have a seed rule (V15); the other half reach the model.
DINING_TYPES = [
    "CAFE", "KITCHEN", "GRILL", "SMOKEHOUSE", "PIZZA", "NOODLE BAR", "BISTRO", "CANTINA", "DINER", "CREAMERY",
    "SUSHI", "BREWING CO", "TAQUERIA", "BBQ", "BAKERY", "EATERY", "DELI", "POKE", "TAVERN", "GELATO", "COFFEE",
    "DUMPLING HOUSE", "BAGELS", "CHOPHOUSE",
]
PROCESSORS = ["", "SQ *", "TST* ", ""]


def build_merchants(rng):
    """Every generated purchase merchant, with the months it exists. About 150, beside edition 1's own."""
    pools = {}

    def spread(entries, category, bank, years_low, years_high, always=2):
        """Gives each entry a lifetime; the first `always` live the whole time, the rest come and go."""
        out = []
        for index, (description, low, high) in enumerate(entries):
            if index < always:
                first, last = FIRST, LAST
            else:
                start = rng.between(0, 113 - 12)
                length = rng.between(years_low * 12, years_high * 12)
                all_months = list(months(FIRST, LAST))
                first = all_months[start]
                last = all_months[min(start + length, len(all_months) - 1)]
            out.append(Merchant(description, category, bank, low, high, first, last,
                                weight=30 if index < always else rng.between(4, 16)))
        pools[category + "/" + bank] = out
        return out

    dining = []
    for index, name in enumerate(DINING_NAMES):
        kind = DINING_TYPES[index % len(DINING_TYPES)]
        prefix = PROCESSORS[index % len(PROCESSORS)]
        coffee = kind in ("CAFE", "COFFEE", "BAKERY", "BAGELS", "CREAMERY", "GELATO")
        dining.append(("%s%s %s" % (prefix, name, kind), 450 if coffee else 1400, 1900 if coffee else 6800))
    spread(dining, "Dining", "Restaurants", 1, 5, always=3)

    spread([
        ("HARVEST LANE MARKET #12 MARLOW NC", 2400, 14500), ("GREENBASKET GROCERY MARLOW NC", 1800, 12000),
        ("FAIRMONT FOODS #204 MARLOW NC", 2200, 13500), ("SUNNYSIDE FRESH MART", 900, 6500),
        ("OLDE TOWN GROCERS", 1500, 9000), ("PIEDMONT PANTRY CO-OP", 1200, 8800),
        ("CORNERSTONE SUPERMARKET #7", 2000, 12500), ("WILLOW CREEK ORGANICS", 1400, 9500),
        ("DELLWOOD PROVISIONS", 1100, 7000), ("BLUE HERON FARMSTAND", 800, 4200),
        ("LA COSECHA MERCADO", 900, 6000), ("NINE MILE BUTCHER SHOP", 1600, 7800),
        ("HONEYBROOK FARMERS MARKET", 700, 3800), ("SALTMARSH SEAFOOD CO", 1500, 6400),
    ], "Groceries", "Groceries", 2, 6, always=3)

    spread([
        ("HOLLIS HARDWARE #31", 900, 9800), ("BRAMBLE & FINCH HOME GOODS", 1500, 14000),
        ("NORTHWIND OUTFITTERS", 2500, 16000), ("PIXELWORKS ELECTRONICS", 1900, 24000),
        ("LARKSPUR BOOKS", 900, 5200), ("TINKERTOWN TOYS", 1100, 7400), ("MAPLE ST APPAREL", 1800, 12000),
        ("DAPPLEWOOD FURNITURE", 6000, 42000), ("KESTREL SPORTING CO", 1500, 13000),
        ("FERNHILL GARDEN CENTER", 900, 8800), ("LOOMCRAFT FABRICS", 700, 5600), ("BRIGHTPAW PET SUPPLY", 1400, 7600),
        ("OAK & IVY STATIONERS", 500, 3800), ("MERIDIAN DEPT STORE #118", 2000, 15500),
        ("TALLOW & WICK CANDLE CO", 900, 4400), ("COBBLESTONE SHOE CO", 3500, 13500),
        ("LITTLE ACORN KIDS", 1200, 7800), ("STARLING OPTICS ONLINE", 2400, 16000),
        ("WESTBROOK APPLIANCE", 4500, 38000), ("PAPERMOON GIFTS", 800, 5200), ("ORBITAL GAMES", 1500, 6900),
        ("HEARTHSIDE KITCHENWARE", 1600, 9900), ("SUNDIAL WATCH REPAIR", 1500, 6500),
        ("QUILL & SADDLE LEATHER", 2500, 14000), ("TRUEBLUE PAINT SUPPLY", 1400, 8700),
        ("NEEDLE & THIMBLE TAILORS", 1500, 6800),
    ], "Shopping", "Merchandise", 1, 6, always=3)

    spread([
        ("REDROCK FUEL #311 MARLOW NC", 2600, 6200), ("PETROLINE 2207 MARLOW NC", 2400, 6000),
        ("CITYPARK PARKING GARAGE", 400, 2200), ("MARLOW AREA TRANSIT", 275, 2750),
        ("QUIKLUBE AUTO REPAIR", 3900, 42000), ("TREADWELL TIRE & BRAKE", 6500, 52000),
        ("SPARKLE BAY CAR WASH", 900, 2400), ("GREENLIGHT FUEL STOP 18", 2500, 5900),
        ("METROLOT PARKING", 300, 1800), ("NC DIVISION OF MOTOR VEHICLES", 3800, 9500),
        ("SKYBRIDGE AIRLINES", 14000, 52000), ("COASTLINER RAIL", 2400, 9800),
    ], "Transportation", "Gas/Automotive", 2, 6, always=2)

    spread([
        ("RIVERBEND FAMILY DENTAL", 2500, 24000), ("OAKLINE URGENT CARE", 3500, 17500),
        ("MARLOW EYE OPTOMETRY", 4000, 28000), ("STILLWATER PHYSICAL THERAPY", 3000, 9000),
        ("LANTERN HILL PEDIATRICS", 2500, 12000), ("CLEARBROOK DERMATOLOGY", 3500, 16000),
        ("HILLTOP MEDICAL GROUP", 2000, 15000), ("EVERWELL LABS", 1500, 9500),
        ("SUNRISE CHIROPRACTIC", 3000, 7500), ("BLUE RIDGE ALLERGY ASSOC", 2500, 11000),
    ], "Health", "Health Care", 2, 6, always=2)

    pools["Tolls/Gas/Automotive"] = [Merchant("TRIANGLE TOLL AUTHORITY", "Tolls", "Gas/Automotive", 125, 650)]
    return pools


# A subscription: description, bank label, the day it bills, and its price from each month on (None: it has ended).
SUBSCRIPTIONS = [
    ("NETFLIX.COM", 6, [((2016, 10), 999), ((2017, 11), 1099), ((2019, 2), 1299), ((2020, 11), 1399),
                        ((2022, 2), 1549)]),
    ("SPOTIFY USA", 12, [((2016, 10), 999), ((2023, 8), 1099), ((2024, 7), 1199)]),
    ("GOOGLE *Google One", 20, [((2019, 3), 199), ((2024, 3), 299)]),
    ("STREAMHAUS PLUS", 3, [((2018, 2), 799), ((2019, 9), 899), ((2021, 6), None)]),
    ("PAGEFLIP AUDIOBOOKS", 17, [((2019, 1), 1495), ((2022, 4), None)]),
    ("CLOUDNEST STORAGE", 9, [((2017, 5), 99), ((2019, 3), None)]),
    ("KINDLEWOOD NEWS DIGITAL", 24, [((2020, 3), 1200), ((2022, 3), 1400), ((2024, 3), 1600), ((2025, 9), None)]),
    ("MELODIA HIFI", 27, [((2021, 7), 1499), ((2023, 7), None)]),
    ("PUZZLEBOX GAMES PASS", 14, [((2022, 9), 999), ((2024, 1), 1199), ((2025, 2), None)]),
    ("TRAILHEAD MAPS PRO", 22, [((2023, 4), 399), ((2026, 1), None)]),
    ("LINGUAFLOW PREMIUM", 8, [((2017, 9), 699), ((2018, 12), None)]),
]

RATE_APX, RATE_SUM, RATE_CRS = 15, 15, 21     # purchases a month on each card, before seasons
PARTNER_PAY = 26000       # the second income's first net pay, in cents

P2P_OUT = ["ZELLE PAYMENT TO MARISOL T EVERHART", "ZELLE PAYMENT TO DESMOND K ALDER"]
P2P_IN = ["ZELLE PAYMENT FROM ROSALIND P WEXFORD"]


def price_at(schedule, ym):
    price = None
    started = False
    for since, cents in schedule:
        if ym >= since:
            price, started = cents, True
    return price if started else None


def raised(schedule, ym):
    """Whether this is the first month of a higher price."""
    return any(since == ym and index > 0 and cents is not None and schedule[index - 1][1] is not None
               and cents > schedule[index - 1][1] for index, (since, cents) in enumerate(schedule))


# ------------------------------------------------------------------------------------------------ the household

class Household:
    def __init__(self, seed):
        self.seed = seed
        self.rng = Rng(seed)
        self.txns = []
        self.keys = set()
        self.pools = build_merchants(self.rng.fork("merchants"))
        self.closing = {}           # (account, month) -> the card statement's closing balance, in cents
        self.withheld = sorted(P2P_OUT + P2P_IN)

    # ---- adding rows

    def add(self, account, date, description, cents, category, transfer=False, anomaly="", post=None, bank=""):
        upper = description.upper()
        for word in RESERVED:
            if word in upper:
                raise ValueError("a generated description uses a reserved word: " + description)
        if "," in description or '"' in description:
            raise ValueError("a description may not hold a comma or a quote: " + description)
        while (account, date, description, cents) in self.keys:
            cents += -1 if cents < 0 else 1     # never two identical rows: edition 1 owns the only duplicate
        self.keys.add((account, date, description, cents))
        txn = Txn(account, date, description, cents, category, transfer, anomaly, post, bank)
        self.txns.append(txn)
        return txn

    def apart(self, date, cents, step):
        """An amount no other transfer has within a week, so each transfer has one possible other side."""
        while any(t.transfer and abs(t.cents) == cents and abs((t.date - date).days) <= 7 for t in self.txns):
            cents += step
        return cents

    # ---- cards

    def purchases(self, account, ym, count, mix, rng, last_day_allowed=None):
        """`count` purchases in the month, from the pools named in `mix` (pool, weight)."""
        level = price_level(ym)
        days = last_day_allowed or last_day(ym)
        for _ in range(count):
            pool = rng.weighted([m[0] for m in mix], [m[1] for m in mix])
            alive = [m for m in self.pools[pool] if m.alive(ym)]
            merchant = rng.weighted(alive, [m.weight for m in alive])
            date = D(ym[0], ym[1], rng.between(1, days))
            span = merchant.high - merchant.low
            # Two draws averaged: most purchases near the middle of the merchant's range.
            amount = merchant.low + (rng.below(span + 1) + rng.below(span + 1)) // 2
            cents = max(100, int(round(amount * level)))
            self.card_row(account, date, merchant.description, -cents, merchant.category, merchant.bank, rng)

    def card_row(self, account, date, description, cents, category, bank, rng, anomaly="", transfer=False):
        post = date
        if account == APX and not transfer:
            post = date + datetime.timedelta(days=rng.between(0, 2))
            if post > D(2026, 3, 14):
                post = D(2026, 3, 14)
        return self.add(account, date, description, cents, category, transfer, anomaly, post, bank)

    def subscriptions(self, ym, rng):
        for description, day, schedule in SUBSCRIPTIONS:
            cents = price_at(schedule, ym)
            if cents is None:
                continue
            # Edition 1 bills its three on the Apex card; the others were on the old card until it closed.
            v1 = description in ("NETFLIX.COM", "SPOTIFY USA", "GOOGLE *Google One")
            account = APX if v1 or ym >= (2024, 5) else CRS
            if account == APX and ym == LAST and day > 12:
                continue
            self.card_row(account, D(ym[0], ym[1], day), description, -cents, "Subscriptions", "Services", rng,
                          anomaly="price_increase" if raised(schedule, ym) else "")

    def amazon(self, ym, rng):
        level = price_level(ym)
        boost = 2 if ym[1] in (11, 12) else 1
        for _ in range(rng.between(1, 2) * boost):
            code = "".join(rng.pick("ABCDEFGHJKLMNPQRSTUVWXYZ0123456789") for _ in range(6))
            day = rng.between(1, 12 if ym == LAST else last_day(ym))
            self.card_row(APX, D(ym[0], ym[1], day), "AMZN MKTP US*" + code,
                          -int(round(rng.between(1200, 14500) * level)), "Shopping", "Merchandise", rng)

    def refunds_and_fraud(self, ym, rng):
        if rng.below(100) < 9 and ym != LAST:
            merchant = rng.pick([m for m in self.pools["Shopping/Merchandise"] if m.alive(ym)])
            account = rng.pick([APX, CRS] if ym < (2024, 5) else [APX])
            cents = int(round(rng.between(merchant.low, merchant.high) * price_level(ym)))
            self.card_row(account, D(ym[0], ym[1], rng.between(3, 26)), merchant.description + " REFUND", cents,
                          "Refunds & Rebates", "Merchandise", rng, anomaly="refund")
        if ym == (2023, 5):
            self.card_row(APX, D(2023, 5, 14), "GLOBALTEK DIGITAL SVCS", -48713, "Shopping", "Merchandise", rng,
                          anomaly="fraud")
            self.card_row(APX, D(2023, 5, 19), "GLOBALTEK DIGITAL SVCS DISPUTE REFUND", 48713, "Refunds & Rebates",
                          "Merchandise", rng, anomaly="fraud_reversal")

    def cards(self):
        rng = self.rng.fork("cards")
        season_shop = {11: 1.5, 12: 2.0, 1: 0.7}
        season_dine = {6: 1.2, 7: 1.3, 8: 1.3, 12: 1.2, 1: 0.8, 2: 0.9}
        for ym in months(FIRST, LAST):
            old_card = ym <= (2024, 5)
            carry = 1.0 if old_card else 1.45       # after the old card closed, the other two carry its spending
            shop = season_shop.get(ym[1], 1.0)
            dine = season_dine.get(ym[1], 1.0)
            jitter = lambda rate: int(round(rate * (0.85 + 0.3 * rng.unit())))
            # Apex: the household's main card.
            apex_days = 12 if ym == LAST else None
            self.purchases(APX, ym, jitter(RATE_APX * carry * (0.45 if ym == LAST else 1)), [
                ("Groceries/Groceries", 60), ("Transportation/Gas/Automotive", 22),
                ("Shopping/Merchandise", int(12 * shop)), ("Health/Health Care", 6)], rng, apex_days)
            self.amazon(ym, rng)
            # Summit: eating out and getting around.
            self.purchases(SUM, ym, jitter(RATE_SUM * carry * dine), [
                ("Dining/Restaurants", 74), ("Groceries/Groceries", 12), ("Transportation/Gas/Automotive", 8),
                ("Tolls/Gas/Automotive", 6)], rng)
            # Crestline: the older card, a bit of everything, until it is closed.
            if old_card:
                self.purchases(CRS, ym, jitter(RATE_CRS * (shop + dine) / 2), [
                    ("Dining/Restaurants", 30), ("Groceries/Groceries", 26), ("Shopping/Merchandise", int(24 * shop)),
                    ("Transportation/Gas/Automotive", 12), ("Health/Health Care", 8)], rng)
            self.subscriptions(ym, rng)
            self.refunds_and_fraud(ym, rng)
        self.end_on_edition_1(APX, D(2026, 2, 15), D(2026, 3, 14), 84217, rng)
        self.end_on_edition_1(SUM, D(2026, 3, 1), D(2026, 3, 31), 51240, rng)

    def end_on_edition_1(self, account, start, end, owed, rng):
        """Makes the last generated statement close at what edition 1 opens with: its purchases total `owed`."""
        def in_period(t):
            return t.account == account and start <= t.post <= end and not t.transfer
        rows = [t for t in self.txns if in_period(t)]
        total = -sum(t.cents for t in rows)
        # Drop the largest purchases until there is room for a last one of at least $15.
        for txn in sorted(rows, key=lambda t: t.cents):
            if total <= owed - 1500:
                break
            if txn.category == "Subscriptions":
                continue
            self.txns.remove(txn)
            self.keys.discard((txn.account, txn.date, txn.description, txn.cents))
            total += txn.cents
        merchant = self.pools["Groceries/Groceries"][0]
        date = end - datetime.timedelta(days=2)
        self.add(account, date, merchant.description, -(owed - total), merchant.category, post=end, bank=merchant.bank)

    def card_statements(self):
        """Each card statement's closing balance, and the payment that clears it a few weeks later."""
        rng = self.rng.fork("payments")
        for account, pay_day, card_text, bank_text in (
                (APX, 9, "PAYMENT THANK YOU", "APEX VISA AUTOPAY"),
                (SUM, 25, "ONLINE PAYMENT - THANK YOU", "SUMMIT CARD ONLINE PMT"),
                (CRS, 20, "PAYMENT RECEIVED - THANK YOU", "CRESTLINE CARD ONLINE PMT")):
            balance = 0
            for ym in months(FIRST, LAST):
                if account == CRS and ym > (2024, 6):
                    break
                start, end = period(account, ym)
                net = sum(t.cents for t in self.txns if t.account == account and start <= t.post <= end)
                paid = 0
                if balance < 0:
                    paid = -balance
                    day = D(ym[0], ym[1], pay_day)
                    self.add(CHK, day, bank_text, -paid, "Transfer", True)
                    on_card = day + datetime.timedelta(days=rng.between(1, 3))
                    self.add(account, on_card, card_text, paid, "Transfer", True, post=on_card, bank="Payment")
                balance = balance + net + paid
                self.closing[(account, ym)] = balance
            if account != CRS and balance != V1_OPENING[account]:
                raise AssertionError("%s closes at %s, edition 1 opens at %s"
                                     % (account, money(balance), money(V1_OPENING[account])))
            if account == CRS and balance != 0:
                raise AssertionError("the old card is closed owing " + money(balance))

    # ---- the bank accounts

    def paydays(self):
        day = D(2026, 4, 3)         # edition 1's first payday; every second Friday before it
        out = []
        while True:
            day -= datetime.timedelta(days=14)
            if (day.year, day.month) < FIRST:
                return list(reversed(out))
            out.append(day)

    def payroll(self, rng):
        for day in self.paydays():
            ym = (day.year, day.month)
            if day < D(2021, 9, 1):
                base = int(round(161000 * 1.03 ** (ym[0] - 2016 - (0 if ym[1] >= 10 and ym[0] == 2016 else 0))))
                text = "HALVORSEN FREIGHT PAYROLL PPD ID: 7720045518"
            else:
                base = {2021: 198500, 2022: 204500, 2023: 210600, 2024: 216900, 2025: 223400, 2026: 245000}[ym[0]]
                text = "BRIGHTWAY LOGISTICS PAYROLL PPD ID: 4419920113"
            self.add(CHK, day, text, base + rng.between(-150, 150), "Income")
            # The second income, into the joint account on the Fridays between; it ends with the move.
            other = day - datetime.timedelta(days=7)
            if (other.year, other.month) >= FIRST:
                years = other.year - 2016 - (0 if other.month >= 9 else 1)
                self.add(JNT, other, "MARLOW COUNTY SCHOOLS PAYROLL", int(round(PARTNER_PAY * 1.025 ** years))
                         + rng.between(-120, 120), "Income")

    def joint_bills(self, ym, rng):
        """The joint account's bills for one month: (day, description, cents, category, anomaly)."""
        y, m = ym
        bills = []
        winter = {12: 1.45, 1: 1.6, 2: 1.5, 3: 1.15, 11: 1.15}.get(m, 1.0)
        summer = {6: 1.25, 7: 1.5, 8: 1.45, 9: 1.15}.get(m, 1.0)
        level = price_level(ym)
        if ym <= (2019, 5):
            rent = 115000 + 3500 * max(0, (y - 2016) - (0 if m >= 10 else 1))
            bills.append((1, "ELMHURST COMMONS APTS RENT WEB PMT", rent, "Housing",
                          "price_increase" if m == 10 and y > 2016 else ""))
        else:
            escrow = 141236 + 2650 * max(0, (y - 2019) - (0 if m >= 6 else 1))
            bills.append((1, "CEDAR RIDGE MORTGAGE PMT", escrow, "Mortgage",
                          "price_increase" if m == 6 and y > 2019 else ""))
            bills.append((5, "WILLOW GLEN HOA DUES", 8500 + 500 * ((y - 2019) // 2), "HOA & Condo Fees", ""))
            bills.append((16, "BLUEFLAME NATURAL GAS", int(round((2400 + rng.between(0, 900)) * winter * winter
                                                                  * level)), "Utilities", ""))
        bills.append((18, "TALLGRASS ELECTRIC COOP", int(round((7800 + rng.between(0, 2600)) * max(winter, summer)
                                                               * level)), "Utilities", ""))
        bills.append((22, "CITY OF MARLOW WATER UTIL PMT", int(round((4300 + rng.between(0, 1400)) * summer * level)),
                      "Utilities", ""))
        if ym < (2022, 3):
            price = 4999 + 500 * max(0, (y - 2017) + (1 if m >= 3 else 0)) if ym >= (2017, 3) else 4999
            bills.append((12, "NORTHSTAR BROADBAND INTERNET", price, "Utilities",
                          "price_increase" if m == 3 and y >= 2017 else ""))
        else:
            price = 7000 + 500 * max(0, (y - 2023) + (1 if m >= 3 else 0)) if ym >= (2023, 3) else 7000
            bills.append((12, "FIBERHILL INTERNET AUTOPAY", price, "Utilities",
                          "price_increase" if m == 3 and y >= 2023 else ""))
        if (2017, 3) <= ym <= (2022, 2):
            bills.append((8, "LAKESHORE AUTO FINANCE LOAN PMT", 31842, "Transportation", ""))
        premium = 8900 + 420 * max(0, (y - 2016) - (0 if m >= 10 else 1))
        bills.append((26, "GRANITE MUTUAL AUTO INSURANCE", premium, "Transportation",
                      "price_increase" if m == 10 and y > 2016 else ""))
        if (2017, 1) <= ym <= (2020, 3):
            bills.append((3, "IRONWORKS FITNESS CLUB", 2999, "Health", ""))
        if (2021, 5) <= ym <= (2023, 10):
            bills.append((3, "PEAKFORM YOGA STUDIO", 4500 if ym < (2022, 5) else 4900, "Health",
                          "price_increase" if ym == (2022, 5) else ""))
        if ym < (2018, 7):
            bills.append((last_day(ym), "MONTHLY MAINTENANCE FEE", 800, "Bank Fees", ""))
        return bills

    def banks(self):
        rng = self.rng.fork("banks")
        self.payroll(rng)
        savings_plan = lambda ym: 15000 if ym < (2019, 1) else 20000 if ym < (2022, 1) else 40000 \
            if ym < (2025, 1) else 50000
        # Large one-off payments, straight from savings.
        wires = {(2019, 5): (28, "WIRE TRANSFER OUT CEDAR RIDGE TITLE CO", 1500000, "Mortgage"),
                 (2022, 6): (14, "WIRE TRANSFER OUT STORMGUARD ROOFING", 680000, "Housing"),
                 (2026, 2): (10, "WIRE TRANSFER OUT HEARTHSTONE REMODELING", 1400000, "Housing")}
        checking, joint = 240000, 120000
        self.opening = {CHK: checking, JNT: joint, APX: 0, SUM: 0, CRS: 0}
        savings_rows = []           # (date, description, cents, category, transfer); interest comes afterwards
        for ym in months(FIRST, LAST):
            y, m = ym
            level = price_level(ym)
            # The joint account: this month's bills, and the transfer from checking that covers them.
            bills = self.joint_bills(ym, rng)
            paid_in = sum(t.cents for t in self.txns if t.account == JNT and t.category == "Income"
                          and (t.date.year, t.date.month) == ym)
            first_pay = min([t.date.day for t in self.txns if t.account == JNT and t.category == "Income"
                             and (t.date.year, t.date.month) == ym] or [99])
            early = sum(b[2] for b in bills if b[0] < first_pay)
            need = max(sum(b[2] for b in bills) + 60000 - joint - paid_in, early + 20000 - joint)
            funding = max(0, -(-need // 5000) * 5000)
            if funding:
                funding = self.apart(D(y, m, 1), funding + (5000 if funding == savings_plan(ym) else 0), 5000)
                self.add(CHK, D(y, m, 1), "ONLINE TRANSFER TO HARBORLINE JOINT XXXXXX4410", -funding, "Transfer", True)
                self.add(JNT, D(y, m, 1), "ONLINE TRANSFER FROM NORTHFIELD CHK XXXXXX1001", funding, "Transfer", True)
            for day, text, cents, category, anomaly in bills:
                self.add(JNT, D(y, m, min(day, last_day(ym))), text, -cents, category, anomaly=anomaly)
            joint += funding + paid_in - sum(b[2] for b in bills)
            if joint > 250000 and ym != LAST:
                back = self.apart(D(y, m, 28), ((joint - 120000) // 5000) * 5000, -5000)
                self.add(JNT, D(y, m, 28), "ONLINE TRANSFER TO NORTHFIELD CHK XXXXXX1001", -back, "Transfer", True)
                self.add(CHK, D(y, m, 28), "ONLINE TRANSFER FROM HARBORLINE JOINT XXXXXX4410", back, "Transfer", True)
                joint -= back
            if ym == LAST:
                # The joint account is closed: what is left goes back to checking.
                self.add(JNT, D(y, m, 27), "ONLINE TRANSFER TO NORTHFIELD CHK XXXXXX1001", -joint, "Transfer", True)
                self.add(CHK, D(y, m, 27), "ONLINE TRANSFER FROM HARBORLINE JOINT XXXXXX4410", joint, "Transfer", True)
                joint = 0
            # Checking: the phone, cash, the odd payment to a person, the monthly saving.
            phone = int(round((6400 + rng.between(0, 700)) * level))
            self.add(CHK, D(y, m, 15), "CLEARLINE WIRELESS AUTOPAY", -phone, "Utilities")
            for _ in range(rng.between(1, 2)):
                self.add(CHK, D(y, m, rng.between(2, 27)), "ATM WITHDRAWAL MARLOW NC",
                         -rng.pick([4000, 6000, 8000, 10000]), "Cash & ATM")
            if rng.below(100) < 34:
                self.add(CHK, D(y, m, rng.between(4, 26)), rng.pick(P2P_OUT), -rng.between(40, 120) * 100,
                         "Person-to-Person Out")
            if rng.below(100) < 7:
                self.add(CHK, D(y, m, rng.between(4, 26)), P2P_IN[0], rng.between(20, 90) * 100,
                         "Person-to-Person In")
            if ym == LAST:
                self.add(CHK, D(y, m, 24), "TWO RIVERS MOVING & STORAGE", -238500, "Housing")
            plan = savings_plan(ym)
            self.add(CHK, D(y, m, 2), "ONLINE TRANSFER TO SAVINGS XXXXXX1002", -plan, "Transfer", True)
            savings_rows.append((D(y, m, 2), "ONLINE TRANSFER FROM CHECKING XXXXXX1001", plan, "Transfer", True))
            if ym in wires:
                day, text, cents, category = wires[ym]
                savings_rows.append((D(y, m, day), text, -cents, category, False))
            # Keep checking between a floor and a cap with transfers to and from savings.
            rows = sorted((t for t in self.txns if t.account == CHK and (t.date.year, t.date.month) == ym),
                          key=in_order)
            low, running = checking, checking
            for txn in rows:
                running += txn.cents
                low = min(low, running)
            if low < 40000:
                top_up = self.apart(D(y, m, 1), -(-(40000 - low) // 10000) * 10000, 10000)
                self.add(CHK, D(y, m, 1), "ONLINE TRANSFER FROM SAVINGS XXXXXX1002", top_up, "Transfer", True)
                savings_rows.append((D(y, m, 1), "ONLINE TRANSFER TO CHECKING XXXXXX1001", -top_up, "Transfer", True))
                running += top_up
            if ym == LAST:
                # The last generated month ends exactly where edition 1 begins.
                sweep = running - V1_OPENING[CHK]
            else:
                sweep = self.apart(D(y, m, 28), ((running - 350000) // 10000) * 10000, -10000) \
                    if running > 520000 else 0
            if sweep > 0:
                self.add(CHK, D(y, m, 28), "ONLINE TRANSFER TO SAVINGS XXXXXX1002", -sweep, "Transfer", True)
                savings_rows.append((D(y, m, 28), "ONLINE TRANSFER FROM CHECKING XXXXXX1001", sweep, "Transfer", True))
            elif sweep < 0:
                self.add(CHK, D(y, m, 28), "ONLINE TRANSFER FROM SAVINGS XXXXXX1002", -sweep, "Transfer", True)
                savings_rows.append((D(y, m, 28), "ONLINE TRANSFER TO CHECKING XXXXXX1001", sweep, "Transfer", True))
            checking = running - sweep
        if checking != V1_OPENING[CHK]:
            raise AssertionError("checking closes at " + money(checking))
        self.savings(savings_rows)

    def savings(self, rows):
        """Savings earns interest on its balance, so its opening balance is solved for: the one that ends on 8,000."""
        def rate(ym):
            y = ym[0]
            return 0.009 if y <= 2017 else 0.019 if y <= 2019 else 0.005 if y <= 2021 else 0.015 if y == 2022 \
                else 0.042 if y <= 2024 else 0.040

        def run(opening):
            balance, interest = opening, {}
            for ym in months(FIRST, LAST):
                balance += sum(r[2] for r in rows if (r[0].year, r[0].month) == ym)
                interest[ym] = int(balance * rate(ym) / 12 + 0.5) if balance > 0 else 0
                balance += interest[ym]
            return balance, interest

        low, high = -5000000, 10000000
        while high - low > 1:
            middle = (low + high) // 2
            if run(middle)[0] < V1_OPENING[SAV]:
                low = middle
            else:
                high = middle
        closing, interest = run(high)
        if abs(closing - V1_OPENING[SAV]) > 5 or high >= 9999999:
            raise AssertionError("savings can't end on edition 1's opening: off by " + money(closing - V1_OPENING[SAV]))
        interest[LAST] -= closing - V1_OPENING[SAV]     # at most a cent or two, from rounding
        self.opening[SAV] = high
        for date, text, cents, category, transfer in rows:
            self.add(SAV, date, text, cents, category, transfer)
        for ym in months(FIRST, LAST):
            self.add(SAV, D(ym[0], ym[1], last_day(ym)), "INTEREST PAYMENT", interest[ym], "Interest")

    def generate(self):
        self.cards()
        self.card_statements()
        self.banks()
        return self


def in_order(txn):
    """A statement's order: by day, and on a bank account money in before money out on the same day."""
    return (txn.post, 0 if txn.cents > 0 or txn.account in (APX, SUM, CRS) else 1)


def period(account, ym):
    """A statement's first and last day. Apex closes on the 14th; the others go by the calendar month."""
    if account == APX:
        before = previous(ym)
        return D(before[0], before[1], 15), D(ym[0], ym[1], 14)
    return D(ym[0], ym[1], 1), D(ym[0], ym[1], last_day(ym))


# ------------------------------------------------------------------------------------------------ writing

def statement_csv(account, rows, opening):
    """One statement in its bank's layout, and its closing balance."""
    lines = []
    balance = opening
    if account in (CHK, SAV, JNT):
        lines.append("Date,Description,Debit,Credit,Balance")
        for t in rows:
            balance += t.cents
            debit = money(-t.cents) if t.cents < 0 else ""
            credit = money(t.cents) if t.cents >= 0 else ""
            lines.append("%s,%s,%s,%s,%s" % (t.date.strftime("%m/%d/%Y"), t.description, debit, credit,
                                             money(balance)))
    elif account == APX:
        lines.append("Transaction Date,Post Date,Description,Category,Amount")
        for t in rows:
            balance += t.cents
            lines.append("%s,%s,%s,%s,%s" % (t.date.isoformat(), t.post.isoformat(), t.description, t.bank,
                                             money(-t.cents)))
    else:
        lines.append("Trans. Date,Merchant Name,Amount")
        for t in rows:
            balance += t.cents
            lines.append("%s,%s,%s" % (t.date.strftime("%d-%b-%Y"), t.description, money(t.cents)))
    return "\n".join(lines) + "\n", balance


def write(household, out):
    if os.path.isdir(out):
        shutil.rmtree(out)
    os.makedirs(os.path.join(out, "statements"))
    with open(os.path.join(SAMPLE, "statements-manifest.csv")) as f:
        v1_manifest = [line.rstrip("\n") for line in f][1:]
    with open(os.path.join(SAMPLE, "answer-key.csv")) as f:
        v1_key = [line.rstrip("\n") for line in f][1:]
    manifest = ["file,account,period_start,period_end,opening_balance,closing_balance"]
    key = ["file,account,date,description,amount,expected_category,is_transfer,anomaly"]
    for account, _, _, _, _, closed in ACCOUNTS:
        balance = household.opening[account]
        mine = [t for t in household.txns if t.account == account]
        for ym in months(FIRST, LAST):
            start, end = period(account, ym)
            if closed and start > D(*[int(p) for p in closed.split("-")]):
                break
            rows = sorted((t for t in mine if start <= t.post <= end), key=in_order)
            if not rows:
                raise AssertionError("no rows for %s in %s" % (account, label(ym)))
            name = "statements/%s_%s.csv" % (account, label(ym))
            text, closing = statement_csv(account, rows, balance)
            if account in (CHK, SAV, JNT) and min(running(rows, balance)) < 0:
                raise AssertionError("%s is overdrawn in %s" % (account, label(ym)))
            with open(os.path.join(out, name), "w", newline="") as f:
                f.write(text)
            manifest.append("%s,%s,%s,%s,%s,%s" % (name, account, start, end, money(balance), money(closing)))
            for t in rows:
                key.append("%s,%s,%s,%s,%s,%s,%s,%s" % (name, account, t.date, t.description, money(t.cents),
                                                        t.category, "true" if t.transfer else "false", t.anomaly))
            balance = closing
        if closed:
            if balance != 0:
                raise AssertionError("%s is closed with %s left" % (account, money(balance)))
            continue
        if balance != V1_OPENING[account]:
            raise AssertionError("%s ends at %s, not at edition 1's opening" % (account, money(balance)))
        # Edition 1, as committed: the same files, manifest rows and key rows.
        for line in v1_manifest:
            cells = line.split(",")
            if cells[1] == account and cells[0].startswith("statements/"):
                shutil.copyfile(os.path.join(SAMPLE, cells[0]), os.path.join(out, cells[0]))
                manifest.append(line)
        key.extend(line for line in v1_key if line.split(",")[1] == account)
    files = {"statements-manifest.csv": manifest, "answer-key.csv": key,
             "accounts.csv": ["slug,name,institution,type,last_four,closed_on"] + [",".join(a) for a in ACCOUNTS],
             "withheld.csv": ["description"] + household.withheld}
    for name, lines in files.items():
        with open(os.path.join(out, name), "w", newline="") as f:
            f.write("\n".join(lines) + "\n")
    return len(key) - 1, len(manifest) - 1


def running(rows, opening):
    balance, out = opening, [opening]
    for t in rows:
        balance += t.cents
        out.append(balance)
    return out


def digest(out):
    """One SHA-256 over every file's path and bytes, in path order."""
    total = hashlib.sha256()
    for folder, _, names in sorted(os.walk(out)):
        for name in sorted(names):
            path = os.path.join(folder, name)
            with open(path, "rb") as f:
                body = hashlib.sha256(f.read()).hexdigest()
            total.update(("%s %s\n" % (os.path.relpath(path, out).replace(os.sep, "/"), body)).encode())
    return total.hexdigest()


def merchant_stems(out):
    """Distinct merchants, roughly as the app's cleaning sees them: the description without store and city tails."""
    stems = set()
    with open(os.path.join(out, "answer-key.csv")) as f:
        for line in list(f)[1:]:
            cells = line.split(",")
            if cells[6] == "true":
                continue
            words = cells[3].replace("REFUND", "").split()
            stem = " ".join(w for w in words if not any(c.isdigit() for c in w) and w not in ("ARLINGTON", "VA",
                            "MARLOW", "NC", "DISPUTE"))
            stems.add(stem.split("*")[0] if stem.startswith("AMZN") else stem)
    return stems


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
    parser = argparse.ArgumentParser(description="Generates the synthetic sample data, edition 2.")
    parser.add_argument("--out", default=DEFAULT_OUT, help="where to write (default: sample-data/edition-2)")
    parser.add_argument("--seed", type=int, help="the seed (default: the lock's)")
    parser.add_argument("--write-lock", action="store_true", help="rewrite sample-data/edition-2.lock")
    parser.add_argument("--no-check", action="store_true", help="don't compare the result with the lock")
    parser.add_argument("--stats", action="store_true", help="print counts per account, year and category")
    args = parser.parse_args()
    lock = read_lock()
    seed = args.seed if args.seed is not None else int(lock.get("seed", "20261202"))
    household = Household(seed).generate()
    transactions, files = write(household, args.out)
    checksum = digest(args.out)
    merchants = len(merchant_stems(args.out))
    print("Edition 2: %d transactions in %d statements, %d merchants, seed %d" % (transactions, files, merchants, seed))
    print("Written to %s" % args.out)
    print("SHA-256 %s" % checksum)
    if args.stats:
        stats(args.out, household)
    if args.write_lock:
        with open(LOCK, "w", newline="") as f:
            f.write("# Edition 2 of the synthetic sample data: what scripts/gen-sample-data.py must produce.\n"
                    "# The rows are not committed. Rewritten only by --write-lock, after a deliberate change.\n"
                    "edition=2\nseed=%d\ntransactions=%d\nstatements=%d\nmerchants=%d\nsha256=%s\n"
                    % (seed, transactions, files, merchants, checksum))
        print("Lock written: %s" % LOCK)
    elif not args.no_check:
        if lock.get("sha256") != checksum or lock.get("seed") != str(seed):
            print("gen-sample-data: the result does not match sample-data/edition-2.lock (sha256 %s, seed %s)"
                  % (lock.get("sha256"), lock.get("seed")), file=sys.stderr)
            return 1
        print("Matches the lock.")
    return 0


def stats(out, household):
    by = {}
    with open(os.path.join(out, "answer-key.csv")) as f:
        for line in list(f)[1:]:
            c = line.rstrip("\n").split(",")
            for name in ("account " + c[1], "year " + c[2][:4], "category " + c[5]):
                by[name] = by.get(name, 0) + 1
    for name in sorted(by):
        print("  %-40s %6d" % (name, by[name]))
    print("  opening balances: " + ", ".join("%s %s" % (a, money(c)) for a, c in sorted(household.opening.items())))


if __name__ == "__main__":
    sys.exit(main())
