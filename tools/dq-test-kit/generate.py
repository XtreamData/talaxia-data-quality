#!/usr/bin/env python3
"""Generates the Data Quality test kit's sample table, `customers`, with planted faults, and what profiling it must give.

    python3 tools/dq-test-kit/generate.py

writes, next to this script:
    sql/postgres/01-customers.sql   the table, its rows and a read-only user, for PostgreSQL
    sql/mysql/01-customers.sql      the same for MySQL 8
    expected/customers.json         every figure of DQ 0.2.0's indicators for every column, computed here from the rows

The rows come from a fixed seed, so the files are the same at every run. The expected figures follow the SQL of the
tdq-studio-se indicator definitions (for example, DISTINCT and GROUP BY count NULL as a value), and DQ's own rule for
median and quartiles (linear interpolation, as PERCENTILE_CONT).
"""

import datetime as dt
import json
import math
import random
import re
from decimal import ROUND_HALF_UP, Decimal
from pathlib import Path

HERE = Path(__file__).resolve().parent
N = 10_000
SEED = 2026_11_25
FREQUENCY_VALUES = 20

# pattern frequency: the tdq-studio-se mapping (PostgreSQL, MySQL and the generic SQL have the same one)
PATTERN_FROM = "abcdefghijklmnopqrstuvwxyzçâêîôûéèùïöüABCDEFGHIJKLMNOPQRSTUVWXYZÇÂÊÎÔÛÉÈÙÏÖÜ0123456789"
PATTERN_TO = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA9999999999"
SHAPE = {ord(a): b for a, b in zip(PATTERN_FROM, PATTERN_TO)}

# patterns the kit checks: name, library (system, or the project pattern run.py makes), kind, expression, columns
PATTERNS = [
    ("Email Address", "system", "REGEX", r"^[a-zA-Z0-9._%-]+@[a-zA-Z0-9.-]+\.[a-zA-Z]{2,4}$", ["email"]),
    ("Email Gmail from Google", "system", "SQL", "%@gmail.com", ["email"]),
    ("Phone Number", "system", "REGEX", r"^([a-zA-Z,#/ \.\(\)\-\+\*]*[0-9]){7}[0-9a-zA-Z,#/ \.\(\)\-\+\*]*$", ["phone"]),
    ("DE Postleitzahl (postal code)", "system", "REGEX", r"^[0-9]{5}$", ["postal_code"]),
    ("ISO country code", "project", "REGEX", r"^[A-Z]{2}$", ["country"]),
]

rnd = random.Random(SEED)

# ---------------------------------------------------------------------------------------------------------------- data

FIRST = ["Anna", "Erik", "Maria", "Lars", "Karin", "Johan", "Eva", "Per", "Sara", "Anders", "Åsa", "Björn", "Ingrid",
         "Mikael", "Linnea", "Søren", "Mette", "Jörg", "Helmut", "Aino", "Mikko", "Ola", "Kari", "Emma", "Oliver",
         "Sofia", "Lukas", "Freja", "Noah", "Ella", "Hugo", "Astrid", "Leo", "Maja", "Elias", "Wilma", "Nils"]
LAST = ["Andersson", "Johansson", "Karlsson", "Nilsson", "Eriksson", "Larsson", "Olsson", "Persson", "Svensson",
        "Lind", "Berg", "Hansen", "Jensen", "Nielsen", "Pedersen", "Virtanen", "Korhonen", "Müller", "Schmidt",
        "Smith", "Jones", "Øberg", "Åkesson", "Lindqvist", "Holm", "Dahl", "Sandberg", "Ek", "Strand", "Wiklund"]
DOMAINS = ["gmail.com", "outlook.com", "telia.se", "yahoo.com", "hotmail.com", "online.no", "mail.dk", "posti.fi",
           "web.de", "acme-corp.com", "example.travel"]
CITIES = {"SE": ["Stockholm", "Göteborg", "Malmö", "Uppsala", "Västerås", "Örebro"],
          "NO": ["Oslo", "Bergen", "Trondheim", "Stavanger"], "DK": ["København", "Aarhus", "Odense", "Aalborg"],
          "FI": ["Helsinki", "Espoo", "Tampere", "Turku"], "DE": ["Berlin", "Hamburg", "München", "Köln"],
          "GB": ["London", "Manchester", "Leeds"], "US": ["New York", "Chicago"], "FR": ["Paris", "Lyon"],
          "NL": ["Amsterdam", "Utrecht"], "ES": ["Madrid"], "PL": ["Warszawa"]}


def shuffled_ids():
    ids = list(range(1, N + 1))
    rnd.shuffle(ids)
    return ids


def pick(ids, n):
    """Takes n ids off the list (each fault lands on its own rows)."""
    out = ids[:n]
    del ids[:n]
    return set(out)


def phone_for(country):
    a, b, c, d = rnd.randint(70, 79), rnd.randint(100, 999), rnd.randint(10, 99), rnd.randint(10, 99)
    style = rnd.random()
    code = {"SE": "46", "NO": "47", "DK": "45", "FI": "358", "DE": "49", "GB": "44"}.get(country, "1")
    if style < 0.50:
        return f"+{code} {a} {b} {c} {d}"
    if style < 0.75:
        return f"+{code} {a}{rnd.randint(0, 9)} {b} {c}{d}"
    if style < 0.92:
        return f"0{a}-{b} {c} {d}"
    if style < 0.98:
        return f"(0{a}) {b}-{c}{d}"
    return f"0{a}{b}{c}{d}"


def money(x):
    return Decimal(x).quantize(Decimal("0.01"), rounding=ROUND_HALF_UP)


def make_rows():
    rows = []
    countries = (["SE"] * 3412 + ["NO"] * 1980 + ["DK"] * 1544 + ["FI"] * 1201 + ["DE"] * 802 + ["GB"] * 451
                 + ["US"] * 60 + ["FR"] * 50 + ["NL"] * 45 + ["ES"] * 30 + ["PL"] * 20)
    # planted country faults: 'UK' (not an ISO code), lower case, 'XX', NULL
    countries += ["UK"] * 40 + ["se"] * 25 + ["XX"] * 10 + [None] * 330
    assert len(countries) == N, len(countries)
    rnd.shuffle(countries)

    ids = shuffled_ids()
    email_null, email_blank, email_bad = pick(ids, 212), pick(ids, 38), pick(ids, 120)
    email_dup = pick(ids, 300)  # get a copy of another row's address
    ids = shuffled_ids()
    phone_null, phone_blank, phone_bad = pick(ids, 1020), pick(ids, 64), pick(ids, 80)
    ids = shuffled_ids()
    birth_null, birth_default, birth_future = pick(ids, 540), pick(ids, 96), pick(ids, 24)
    ids = shuffled_ids()
    spend_null, spend_zero = pick(ids, 124), pick(ids, 30)
    ids = shuffled_ids()
    first_null, last_padded = pick(ids, 50), pick(ids, 40)
    ids = shuffled_ids()
    credit_null, credit_blank, credit_text = pick(ids, 400), pick(ids, 25), pick(ids, 210)
    ids = shuffled_ids()
    status_case, status_space, status_inactive, status_blocked = pick(ids, 70), pick(ids, 18), pick(ids, 900), pick(ids, 150)
    ids = shuffled_ids()
    points_default = pick(ids, 1800)
    ids = shuffled_ids()
    city_null, postal_null, postal_odd = pick(ids, 260), pick(ids, 300), pick(ids, 90)

    for i in range(1, N + 1):
        country = countries[i - 1]
        first = None if i in first_null else rnd.choice(FIRST)
        last = rnd.choice(LAST)
        if i in last_padded:
            last = rnd.choice([" ", "  "]) + last if rnd.random() < 0.5 else last + " "

        # e-mail
        if i in email_null:
            email = None
        elif i in email_blank:
            email = rnd.choice(["", " ", "   "])
        else:
            user = f"{(first or 'x').lower()}.{last.strip().lower()}{rnd.randint(1, 999)}"
            user = user.replace("å", "a").replace("ä", "a").replace("ö", "o").replace("ø", "o").replace("ü", "u")
            dom = rnd.choice(DOMAINS)
            if i in email_bad:
                email = rnd.choice([f"{user}(at){dom}", f"{user}@{dom.split('.')[0]}", f"{user}.{dom}", f"@{dom}",
                                    f"{user} @{dom}", f"{user}@@{dom}", f"{user.upper()}@{dom.upper()}"])
            else:
                email = f"{user}@{dom}"
        # phone
        if i in phone_null:
            phone = None
        elif i in phone_blank:
            phone = rnd.choice(["", " "])
        elif i in phone_bad:
            phone = rnd.choice(["n/a", "123", "unknown", "0000000000", "+46", "070-ABC 12 34"])
        else:
            phone = phone_for(country)
        # birth date
        if i in birth_null:
            birth = None
        elif i in birth_default:
            birth = dt.date(1900, 1, 1)
        elif i in birth_future:
            birth = dt.date(2031, 5, 14) if rnd.random() < 0.5 else dt.date(2027, rnd.randint(1, 12), rnd.randint(1, 28))
        else:
            year = min(2006, max(1935, int(rnd.gauss(1978, 13))))
            birth = dt.date(year, rnd.randint(1, 12), rnd.randint(1, 28))
        # city, postal code
        city = None if i in city_null or country is None else rnd.choice(CITIES.get(country.upper(), ["Stockholm"]))
        if i in postal_null:
            postal = None
        elif i in postal_odd:
            postal = rnd.choice(["SE-114 55", "11455-", "ABC", "1", "N/A", "114 55 Stockholm"])
        elif country in ("SE", "se"):
            postal = f"{rnd.randint(100, 989)} {rnd.randint(10, 99)}"
        else:
            postal = f"{rnd.randint(1000, 99999)}"
        # annual spend
        if i in spend_null:
            spend = None
        elif i in spend_zero:
            spend = money(0)
        else:
            spend = money(min(45000, math.exp(rnd.gauss(7.0, 0.9))))
        # loyalty points: 0 is the column's default
        points = 0 if i in points_default else int(rnd.paretovariate(1.6) * 100)
        # credit limit: numbers kept as text
        if i in credit_null:
            credit = None
        elif i in credit_blank:
            credit = ""
        elif i in credit_text:
            credit = rnd.choice(["n/a", "5,000", "10 000", "5000 SEK", "unlimited", "-", "1e4", "TBD"])
        else:
            credit = str(rnd.choice([1000, 2000, 5000, 5000, 10000, 10000, 20000, 50000]))
            if rnd.random() < 0.15:
                credit += ".00"
        # status, default 'active'
        if i in status_case:
            status = rnd.choice(["Active", "ACTIVE"])
        elif i in status_space:
            status = "active "
        elif i in status_inactive:
            status = "inactive"
        elif i in status_blocked:
            status = "blocked"
        else:
            status = "active"
        created = dt.datetime(2015, 1, 1) + dt.timedelta(seconds=rnd.randint(0, int((dt.datetime(2026, 11, 1) - dt.datetime(2015, 1, 1)).total_seconds())))
        rows.append(dict(customer_id=i, first_name=first, last_name=last, email=email, phone=phone, birth_date=birth,
                         country=country, city=city, postal_code=postal, annual_spend=spend, loyalty_points=points,
                         credit_limit=credit, status=status, created_at=created))

    # one negative and one very large spend: the summary's range
    rows[4711]["annual_spend"] = money(-120)
    rows[815]["annual_spend"] = money(48900)
    # duplicates: copy addresses of other rows
    sources = [r["email"] for r in rows if r["email"] and "@" in r["email"] and r["email"].strip()]
    for i in sorted(email_dup):
        rows[i - 1]["email"] = rnd.choice(sources[:150])
    return rows


# ------------------------------------------------------------------------------------------- 0.4.0: dependency, orders

CONFLICTS = 40
ORDERS = 30_000
ORPHANS, NULL_CUSTOMER, WITHOUT_ORDERS = 150, 20, 400


def plant_dependency(rows):
    """postal_code decides city: each postal code keeps the city of its first row, then 40 postal codes (with two rows
    or more) get a second city on one row: a variant spelling (upper case, a trailing space) or another city."""
    r = random.Random(SEED + 1)
    first = {}
    for row in rows:
        p, c = row["postal_code"], row["city"]
        if p is None or c is None:
            continue
        if p in first:
            row["city"] = first[p]
        else:
            first[p] = c
    shared = sorted(p for p in first if sum(1 for row in rows if row["postal_code"] == p and row["city"] is not None) >= 2)
    by_postal = {}
    for row in rows:
        if row["postal_code"] in first and row["city"] is not None:
            by_postal.setdefault(row["postal_code"], []).append(row)
    shared = sorted(p for p, rs in by_postal.items() if len(rs) >= 2)
    others = sorted({c for cs in CITIES.values() for c in cs})
    for k, p in enumerate(r.sample(shared, CONFLICTS)):
        row = by_postal[p][-1]
        city = row["city"]
        variant = [city.upper(), city + " ", r.choice([c for c in others if c != city])][k % 3]
        row["city"] = variant


def make_orders():
    """30,000 orders: every customer but 400 has at least one; 150 orders name a customer that doesn't exist (10001 and
    up), 20 have no customer."""
    r = random.Random(SEED + 2)
    customers = list(range(1, N + 1))
    without = set(r.sample(customers, WITHOUT_ORDERS))
    buyers = [c for c in customers if c not in without]
    ids = buyers + [r.choice(buyers) for _ in range(ORDERS - len(buyers) - ORPHANS - NULL_CUSTOMER)]
    ids += [r.randint(N + 1, N + 500) for _ in range(ORPHANS)] + [None] * NULL_CUSTOMER
    r.shuffle(ids)
    out = []
    for k, c in enumerate(ids):
        day = dt.date(2024, 1, 1) + dt.timedelta(days=r.randint(0, 1035))
        status = r.choices(["paid", "shipped", "cancelled", "returned"], [22, 60, 11, 7])[0]
        out.append(dict(order_id=100_001 + k, customer_id=c, order_date=day, status=status, amount=money(r.uniform(5, 900))))
    return out


def plant_correlations(orders, customers):
    """0.6.0: each order gets its customer's country (none for an unknown customer); orders from the US spend far more
    than the others (six times), and returned orders stop at the end of June 2025."""
    r = random.Random(SEED + 4)
    country = {c["customer_id"]: c["country"] for c in customers}
    for o in orders:
        o["country"] = country.get(o["customer_id"])
        if o["country"] == "US":
            o["amount"] = money(o["amount"] * 6)
        if o["status"] == "returned" and o["order_date"] > dt.date(2025, 6, 30):
            o["order_date"] = dt.date(2024, 1, 1) + dt.timedelta(days=r.randint(0, 546))


ORDER_COLUMNS = [
    ("order_id", "INTEGER NOT NULL PRIMARY KEY", "INT NOT NULL PRIMARY KEY"),
    ("customer_id", "INTEGER", "INT"),
    ("order_date", "DATE NOT NULL", "DATE NOT NULL"),
    ("status", "VARCHAR(12) NOT NULL", "VARCHAR(12) NOT NULL"),
    ("amount", "NUMERIC(10,2) NOT NULL", "DECIMAL(10,2) NOT NULL"),
    ("country", "VARCHAR(2)", "VARCHAR(2)"),
]


def write_orders(orders):
    names = ", ".join(c[0] for c in ORDER_COLUMNS)
    body = "".join(
        f"INSERT INTO orders ({names}) VALUES\n" + ",\n".join("(" + ", ".join(sql_value(o[c[0]]) for c in ORDER_COLUMNS) + ")" for o in orders[i:i + 1000]) + ";\n"
        for i in range(0, len(orders), 1000))
    head = f"""-- Talaxia Data Quality test kit: the sample table `orders`, {ORDERS:,} rows, for redundancy analyses (DQ 0.4.0).
-- Made by tools/dq-test-kit/generate.py (seed {SEED}); do not edit, run the script again.
-- Planted: {ORPHANS} orders whose customer doesn't exist (no foreign key), {NULL_CUSTOMER} orders without a customer,
-- {WITHOUT_ORDERS} customers without an order.
"""
    pg = head + "\nCREATE TABLE orders (\n" + ",\n".join(f"    {c[0]} {c[1]}" for c in ORDER_COLUMNS) + "\n);\n\n" + body + """
GRANT SELECT ON orders TO dq_reader;
ANALYZE orders;
"""
    my = head + "SET NAMES utf8mb4;\nCREATE TABLE orders (\n" + ",\n".join(f"    {c[0]} {c[2]}" for c in ORDER_COLUMNS) \
        + "\n) DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_bin;\n\n" + body + """
GRANT SELECT ON orders TO 'dq_reader'@'%';
ANALYZE TABLE orders;
"""
    (HERE / "sql/postgres/02-orders.sql").write_text(pg, encoding="utf-8")
    (HERE / "sql/mysql/02-orders.sql").write_text(my, encoding="utf-8")


DEPENDENCIES = [("postal_code", "city"), ("customer_id", "email")]


CORRELATIONS = [("NUMERIC", ["country"], "amount"), ("DATE", ["status"], "order_date"), ("NOMINAL", ["status", "country"], None)]


def plain(d):
    """A worked-out figure as Data Quality writes it: at most 6 decimals (half up), no trailing zeros."""
    v = d.quantize(Decimal("0.000001"), rounding=ROUND_HALF_UP) if -d.as_tuple().exponent > 6 else d
    v = v.normalize()
    return "0" if v == 0 else format(v, "f")


def expected_correlations(orders):
    """The correlations of orders: amount by country, order date by status, status × country (with its grid)."""
    out = {"frequencyValues": FREQUENCY_VALUES, "items": []}
    for kind, groups, measure in CORRELATIONS:
        key = " \u00d7 ".join(groups + ([measure] if measure else []))
        by = {}
        for o in orders:
            by.setdefault(tuple(o[g] for g in groups), []).append(o)
        def stats(rows):
            e = {"rows": len(rows)}
            if measure:
                vals = [x[measure] for x in rows if x[measure] is not None]
                e["measured"] = len(vals)
                if kind == "NUMERIC":
                    e["min"], e["max"] = shown(min(vals)) if vals else None, shown(max(vals)) if vals else None
                    e["avg"] = plain(Decimal(sum(vals)) / Decimal(len(vals))) if vals else None
                else:
                    e["first"], e["last"] = shown(min(vals)) if vals else None, shown(max(vals)) if vals else None
            return e
        whole = stats(orders)
        item = {"key": key, "kind": kind, "groupBy": groups, "measure": measure, "corr:rows": whole["rows"], "corr:groups": len(by)}
        for k in ("measured", "min", "avg", "max", "first", "last"):
            if k in whole:
                item["corr:" + k] = whole[k]
        ranked = sorted(by.items(), key=lambda kv: -len(kv[1]))[:FREQUENCY_VALUES]
        label = lambda parts: None if all(p is None for p in parts) else " · ".join("(null)" if p is None else str(p) for p in parts)
        item["top"] = [[label(parts), len(rows)] for parts, rows in ranked]
        item["stats"] = {str(label(parts)): stats(rows) for parts, rows in ranked}
        if kind == "NOMINAL" and len(groups) == 2:
            def top(g):
                c = {}
                for o in orders:
                    if o[g] is not None:
                        c[o[g]] = c.get(o[g], 0) + 1
                return [v for v, _ in sorted(c.items(), key=lambda kv: -kv[1])[:10]]
            rows_, cols_ = top(groups[0]), top(groups[1])
            cells = [[sum(1 for o in orders if o[groups[0]] == a and o[groups[1]] == b) for b in cols_] for a in rows_]
            item["grid"] = {"rows": rows_, "cols": cols_, "cells": cells}
        out["items"].append(item)
    (HERE / "expected/correlations.json").write_text(json.dumps(out, indent=1, ensure_ascii=False) + "\n", encoding="utf-8")
    return out


RULES = [
    # name, library, condition, join (table, columns of A, columns of B) or None, table it checks
    ("Known status", "installation", "status IN ('active', 'inactive', 'blocked')", None, "customers"),
    ("Born before 2027", "project", "birth_date < '2027-01-01'", None, "customers"),
    ("E-mail has an @", "project", "email LIKE '%@%'", None, "customers"),
    ("Customer exists", "project", None, ("customers", ["customer_id"], ["customer_id"]), "orders"),
    ("Customer is active", "project", "b.status = 'active'", ("customers", ["customer_id"], ["customer_id"]), "orders"),
]


def expected_rules(rows, orders):
    """The figures of the table analyses: customers against three rules, orders against two join rules (one database, and
    across the two). A row fails when the condition is false or unknown (a null)."""
    by_id = {r["customer_id"]: r for r in rows}
    checks = {
        "Known status": lambda r: r["status"] in ("active", "inactive", "blocked"),
        "Born before 2027": lambda r: r["birth_date"] is not None and r["birth_date"] < dt.date(2027, 1, 1),
        "E-mail has an @": lambda r: r["email"] is not None and "@" in r["email"],
        "Customer exists": lambda o: o["customer_id"] in by_id,
        "Customer is active": lambda o: o["customer_id"] in by_id and by_id[o["customer_id"]]["status"] == "active",
    }
    out = {"rules": [{"name": n, "library": lib, "condition": c, "join": None if j is None else {"table": j[0], "columnsA": j[1], "columnsB": j[2]},
                      "table": t} for n, lib, c, j, t in RULES], "analyses": {}}
    for table, data in (("customers", rows), ("orders", orders)):
        names = [n for n, _, _, _, t in RULES if t == table]
        e = {"rowCount": len(data), "rules": {}}
        for n in names:
            met = sum(1 for x in data if checks[n](x))
            e["rules"][n] = {"rule:rows": len(data), "rule:met": met, "rule:failed": len(data) - met}
        e["rules:allMet"] = sum(1 for x in data if all(checks[n](x) for n in names))
        out["analyses"][table] = e
    (HERE / "expected/rules.json").write_text(json.dumps(out, indent=1, ensure_ascii=False) + "\n", encoding="utf-8")
    return out


def strength(determinants, pairs):
    if pairs == 0:
        return "100"
    v = (Decimal(determinants * 100) / Decimal(pairs)).quantize(Decimal("0.000001"), rounding=ROUND_HALF_UP).normalize()
    return format(v, "f")


def expected_relations(rows, orders):
    """The figures of the redundancy (orders.customer_id in customers.customer_id, both ways) and dependency analyses."""
    ids = {r["customer_id"] for r in rows}
    ordered = {o["customer_id"] for o in orders if o["customer_id"] is not None}
    ab_null = sum(1 for o in orders if o["customer_id"] is None)
    ab_missing = sum(1 for o in orders if o["customer_id"] is not None and o["customer_id"] not in ids)
    out = {"redundancy": {"rowCount": len(orders), "red:bRows": len(rows),
                          "red:ab:rows": len(orders), "red:ab:found": len(orders) - ab_null - ab_missing, "red:ab:notFound": ab_missing,
                          "red:ab:nullKey": ab_null,
                          "red:ba:rows": len(rows), "red:ba:found": sum(1 for i in ids if i in ordered),
                          "red:ba:notFound": sum(1 for i in ids if i not in ordered), "red:ba:nullKey": 0},
           "frequencyValues": FREQUENCY_VALUES, "dependency": {}}
    for a, b in DEPENDENCIES:
        def text(v, name):
            return None if v is None else text_of(v, "TEXT", name) if isinstance(v, str) else v
        kept = [(text(r[a], a), text(r[b], b)) for r in rows if r[a] is not None and r[b] is not None]
        dependents = {}
        rows_of = {}
        for x, y in kept:
            dependents.setdefault(x, {}).setdefault(y, 0)
            dependents[x][y] += 1
            rows_of[x] = rows_of.get(x, 0) + 1
        conflicts = {x: ys for x, ys in dependents.items() if len(ys) > 1}
        pairs = sum(len(ys) for ys in dependents.values())
        largest = sorted(((x, rows_of[x]) for x in conflicts), key=lambda kv: -kv[1])[:FREQUENCY_VALUES]
        out["dependency"][f"{a} \u2192 {b}"] = {
            "fd:skipped": len(rows) - len(kept), "fd:determinants": len(dependents), "fd:pairs": pairs,
            "fd:strength": strength(len(dependents), pairs), "fd:conflicts": len(conflicts),
            "fd:conflictRows": sum(rows_of[x] for x in conflicts),
            "fd:largest": [[shown(x), c] for x, c in largest],
            "splits": {str(shown(x)): sorted([[shown(y), c] for y, c in conflicts[x].items()], key=lambda v: (-v[1], str(v[0]))) for x, _ in largest},
        }
    path = HERE / "expected/relations.json"
    path.write_text(json.dumps(out, indent=1, ensure_ascii=False) + "\n", encoding="utf-8")
    return out


# ------------------------------------------------------------------------------------------------- 0.5.0: contacts

CONTACTS = 3000
NEAR, EXACT, MISSES = 300, 60, 40
STREETS = ["Storgatan", "Kungsgatan", "Drottninggatan", "Skolgatan", "Parkvägen", "Kyrkogatan", "Hamngatan", "Bergsvägen",
           "Ringvägen", "Sjögatan", "Torggatan", "Ängsvägen"]
CONTACT_COLUMNS = [
    ("contact_id", "INTEGER NOT NULL PRIMARY KEY", "INT NOT NULL PRIMARY KEY"),
    ("first_name", "VARCHAR(40)", "VARCHAR(40)"),
    ("last_name", "VARCHAR(60)", "VARCHAR(60)"),
    ("email", "VARCHAR(120)", "VARCHAR(120)"),
    ("phone", "VARCHAR(30)", "VARCHAR(30)"),
    ("street", "VARCHAR(80)", "VARCHAR(80)"),
    ("postal_code", "VARCHAR(10)", "VARCHAR(10)"),
    ("city", "VARCHAR(60)", "VARCHAR(60)"),
    ("birth_date", "DATE", "DATE"),
    ("updated_at", "TIMESTAMP NOT NULL", "DATETIME NOT NULL"),
]


def typo(r, word):
    """One edit a person makes: two letters swapped, one dropped, one doubled, one wrong."""
    if len(word) < 4:
        return word + word[-1]
    i = r.randint(1, len(word) - 2)
    kind = r.choice(["swap", "drop", "double", "wrong"])
    if kind == "swap":
        return word[:i] + word[i + 1] + word[i] + word[i + 2:]
    if kind == "drop":
        return word[:i] + word[i + 1:]
    if kind == "double":
        return word[:i] + word[i] + word[i:]
    return word[:i] + r.choice("aeiounrst") + word[i + 1:]


def make_contacts():
    """A CRM import: 2,600 people, then 300 near-duplicates of some (a typo, another e-mail, swapped names, capitals, a
    missing e-mail, a reformatted phone or street), 60 exact copies, and 40 near-misses: other people who look alike (a
    relative at the same address, or a namesake in the same postal code). Each row's person is kept in the expected file."""
    r = random.Random(SEED + 3)
    postals = sorted({f"{r.randint(100, 989)} {r.randint(10, 99)}" for _ in range(1600)})[:1500]
    base = []
    for k in range(CONTACTS - NEAR - EXACT - MISSES):
        first, last = r.choice(FIRST), r.choice(LAST)
        local = r.choice([f"{first}.{last}", f"{first[0]}{last}", f"{first}{r.randint(1, 99)}"]).lower()
        base.append(dict(first_name=first, last_name=last,
                         email=None if r.random() < 0.05 else f"{local}@{r.choice(DOMAINS)}",
                         phone=None if r.random() < 0.08 else f"+46 7{r.randint(0, 9)} {r.randint(100, 999)} {r.randint(10, 99)} {r.randint(10, 99)}",
                         street=f"{r.choice(STREETS)} {r.randint(1, 80)}", postal_code=r.choice(postals), city=r.choice(CITIES["SE"]),
                         birth_date=None if r.random() < 0.06 else dt.date(1940, 1, 1) + dt.timedelta(days=r.randint(0, 25000)),
                         person=k))
    rows = [dict(b) for b in base]
    people = len(base)

    def stamp():
        return dt.datetime(2020, 1, 1) + dt.timedelta(seconds=r.randint(0, 6 * 365 * 86400))

    duplicates = []
    for b in r.sample(base, NEAR):
        d = dict(b)
        change = r.choice(["first", "last", "email", "swap", "noemail", "capitals", "street"])
        if change == "first":
            d["first_name"] = typo(r, d["first_name"])
        elif change == "last":
            d["last_name"] = typo(r, d["last_name"])
        elif change == "email" and d["email"]:
            d["email"] = d["email"].split("@")[0] + "@" + r.choice([x for x in DOMAINS if x not in d["email"]])
        elif change == "swap":
            d["first_name"], d["last_name"] = d["last_name"], d["first_name"]
        elif change == "noemail":
            d["email"] = None
            d["first_name"] = typo(r, d["first_name"])
        elif change == "capitals":
            d["first_name"], d["last_name"] = d["first_name"].upper(), d["last_name"].upper()
            if d["phone"]:
                d["phone"] = "0" + d["phone"][4:].replace(" ", "-", 1)
        else:
            d["street"] = d["street"].replace("gatan", "g.").replace("vägen", "v.")
        d["kind"] = "near:" + change
        rows.append(d)
    for b in r.sample(base, EXACT):
        d = dict(b)
        d["kind"] = "exact"
        rows.append(d)
    misses = []
    for b in r.sample(base, MISSES):
        people += 1
        if r.random() < 0.5:
            # a relative at the same address
            first = r.choice([x for x in FIRST if x[0] != b["first_name"][0]])
            d = dict(b, first_name=first, email=f"{first}.{b['last_name']}@{r.choice(DOMAINS)}".lower(),
                     phone=f"+46 7{r.randint(0, 9)} {r.randint(100, 999)} {r.randint(10, 99)} {r.randint(10, 99)}",
                     birth_date=dt.date(1940, 1, 1) + dt.timedelta(days=r.randint(0, 25000)), person=people)
        else:
            # a namesake in the same postal code, another street
            d = dict(b, email=f"{b['first_name'][0]}{b['last_name']}{r.randint(100, 999)}@{r.choice(DOMAINS)}".lower(),
                     phone=f"+46 8 {r.randint(100, 999)} {r.randint(10, 99)} {r.randint(10, 99)}", street=f"{r.choice(STREETS)} {r.randint(81, 120)}",
                     birth_date=dt.date(1940, 1, 1) + dt.timedelta(days=r.randint(0, 25000)), person=people)
        d["kind"] = "miss"
        rows.append(d)
    r.shuffle(rows)
    for k, row in enumerate(rows):
        row["contact_id"] = 50_001 + k
        row["updated_at"] = stamp()
    return rows


def write_contacts(rows):
    names = ", ".join(c[0] for c in CONTACT_COLUMNS)
    body = "".join(
        f"INSERT INTO contacts ({names}) VALUES\n" + ",\n".join("(" + ", ".join(sql_value(x[c[0]]) for c in CONTACT_COLUMNS) + ")" for x in rows[i:i + 500]) + ";\n"
        for i in range(0, len(rows), 500))
    head = f"""-- Talaxia Data Quality test kit: the sample table `contacts`, {CONTACTS:,} rows, for match analyses (DQ 0.5.0).
-- Made by tools/dq-test-kit/generate.py (seed {SEED}); do not edit, run the script again.
-- Planted: {NEAR} near-duplicates (a typo, another e-mail, swapped names, capitals, a missing e-mail, a shortened street),
-- {EXACT} exact copies, {MISSES} near-misses (a relative at the same address, a namesake in the same postal code).
"""
    pg = head + "\nCREATE TABLE contacts (\n" + ",\n".join(f"    {c[0]} {c[1]}" for c in CONTACT_COLUMNS) + "\n);\n\n" + body + """
GRANT SELECT ON contacts TO dq_reader;
ANALYZE contacts;
"""
    my = head + "SET NAMES utf8mb4;\nCREATE TABLE contacts (\n" + ",\n".join(f"    {c[0]} {c[2]}" for c in CONTACT_COLUMNS) \
        + "\n) DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_bin;\n\n" + body + """
GRANT SELECT ON contacts TO 'dq_reader'@'%';
ANALYZE TABLE contacts;
"""
    (HERE / "sql/postgres/03-contacts.sql").write_text(pg, encoding="utf-8")
    (HERE / "sql/mysql/03-contacts.sql").write_text(my, encoding="utf-8")
    persons = {}
    for x in rows:
        persons.setdefault(x["person"], []).append(x["contact_id"])
    out = {"rows": len(rows), "people": len(persons),
           "duplicates": sorted(sorted(ids) for ids in persons.values() if len(ids) > 1),
           "kinds": {str(x["contact_id"]): x["kind"] for x in rows if "kind" in x},
           "person": {str(x["contact_id"]): x["person"] for x in rows},
           "recallAtLeast": 0.95, "wrongAtMost": 0.02}
    (HERE / "expected/contacts.json").write_text(json.dumps(out, indent=None, ensure_ascii=False) + "\n", encoding="utf-8")
    return out


COLUMNS = [
    # name, PostgreSQL type, MySQL type, kind, default (as SQL text) or None
    ("customer_id", "INTEGER NOT NULL PRIMARY KEY", "INT NOT NULL PRIMARY KEY", "NUMBER", None),
    ("first_name", "VARCHAR(40)", "VARCHAR(40)", "TEXT", None),
    ("last_name", "VARCHAR(60) NOT NULL", "VARCHAR(60) NOT NULL", "TEXT", None),
    ("email", "VARCHAR(120)", "VARCHAR(120)", "TEXT", None),
    ("phone", "VARCHAR(30)", "VARCHAR(30)", "TEXT", None),
    ("birth_date", "DATE", "DATE", "DATE", None),
    ("country", "CHAR(2)", "CHAR(2)", "TEXT", None),
    ("city", "VARCHAR(60)", "VARCHAR(60)", "TEXT", None),
    ("postal_code", "VARCHAR(20)", "VARCHAR(20)", "TEXT", None),
    ("annual_spend", "NUMERIC(12,2)", "DECIMAL(12,2)", "NUMBER", None),
    ("loyalty_points", "INTEGER NOT NULL DEFAULT 0", "INT NOT NULL DEFAULT 0", "NUMBER", "0"),
    ("credit_limit", "VARCHAR(20)", "VARCHAR(20)", "TEXT", None),
    ("status", "VARCHAR(12) NOT NULL DEFAULT 'active'", "VARCHAR(12) NOT NULL DEFAULT 'active'", "TEXT", "active"),
    ("created_at", "TIMESTAMP NOT NULL", "DATETIME NOT NULL", "DATE", None),
]


def sql_value(v):
    if v is None:
        return "NULL"
    if isinstance(v, (int, Decimal)):
        return str(v)
    if isinstance(v, dt.datetime):
        return f"'{v:%Y-%m-%d %H:%M:%S}'"
    if isinstance(v, dt.date):
        return f"'{v:%Y-%m-%d}'"
    return "'" + str(v).replace("'", "''") + "'"


HEADER = """-- Talaxia Data Quality test kit: the sample table `customers`, 10,000 rows with planted faults.
-- Made by tools/dq-test-kit/generate.py (seed {seed}); do not edit, run the script again.
-- Planted: nulls, blanks, duplicate and badly formed e-mails, phone numbers in many formats and some not phone numbers,
-- birth dates at the default 1900-01-01 and in the future, ISO country codes that are not ('UK', 'XX', 'se'), a
-- negative spend, numbers stored as text (credit_limit), status values that differ by case or a trailing space.
"""


def write_sql(rows):
    names = ", ".join(c[0] for c in COLUMNS)
    batches = [rows[i:i + 500] for i in range(0, len(rows), 500)]

    def inserts():
        out = []
        for b in batches:
            values = ",\n".join("(" + ", ".join(sql_value(r[c[0]]) for c in COLUMNS) + ")" for r in b)
            out.append(f"INSERT INTO customers ({names}) VALUES\n{values};\n")
        return "".join(out)

    body = inserts()
    pg_cols = ",\n".join(f"    {c[0]} {c[1]}" for c in COLUMNS)
    pg = HEADER.format(seed=SEED) + f"""
CREATE TABLE customers (
{pg_cols}
);
COMMENT ON TABLE customers IS 'Data Quality test kit: customers with planted faults (tools/dq-test-kit)';

{body}
-- profiling only reads: a user that can only read, to test with
DO $$ BEGIN
  IF NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'dq_reader') THEN
    CREATE ROLE dq_reader LOGIN PASSWORD 'dq_reader';
  END IF;
END $$;
GRANT USAGE ON SCHEMA public TO dq_reader;
GRANT SELECT ON customers TO dq_reader;
ANALYZE customers;
"""
    my_cols = ",\n".join(f"    {c[0]} {c[2]}" for c in COLUMNS)
    my = HEADER.format(seed=SEED) + f"""-- utf8mb4_0900_bin: compares as PostgreSQL does ('Active' <> 'active', 'active ' <> 'active'), so both databases
-- give the same figures. With MySQL's default collation (utf8mb4_0900_ai_ci) values differing only by case count as one.
SET NAMES utf8mb4;
CREATE TABLE customers (
{my_cols}
) DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_bin COMMENT = 'Data Quality test kit: customers with planted faults (tools/dq-test-kit)';

{body}
-- profiling only reads: a user that can only read, to test with
CREATE USER IF NOT EXISTS 'dq_reader'@'%' IDENTIFIED BY 'dq_reader';
GRANT SELECT ON customers TO 'dq_reader'@'%';
ANALYZE TABLE customers;
"""
    for path, text in ((HERE / "sql/postgres/01-customers.sql", pg), (HERE / "sql/mysql/01-customers.sql", my)):
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(text, encoding="utf-8")


# ---------------------------------------------------------------------------------------------------- expected figures

def text_of(v, kind, name):
    """The value as the database gives it back (CHAR(2) without its padding)."""
    if v is None:
        return None
    if name == "country":
        return v.rstrip(" ")
    return v


def blank(v):
    return v is not None and v.strip(" ") == ""


def num(x):
    """A figure for the JSON: whole numbers as integers, others as text with up to 6 decimals."""
    if isinstance(x, Decimal):
        if x == x.to_integral_value():
            return int(x)
        return format(x.quantize(Decimal("0.000001"), rounding=ROUND_HALF_UP).normalize(), "f")
    return x


def percentile(sorted_values, p):
    n = len(sorted_values)
    pos = Decimal(p) * (n - 1)
    lo = int(pos)
    frac = pos - lo
    a = Decimal(sorted_values[lo])
    if lo + 1 >= n or frac == 0:
        return a
    return a + frac * (Decimal(sorted_values[lo + 1]) - a)


def shown(v):
    if v is None:
        return None
    if isinstance(v, dt.datetime):
        return f"{v:%Y-%m-%d %H:%M:%S}"
    if isinstance(v, dt.date):
        return f"{v:%Y-%m-%d}"
    return str(v)


def tables(e, prefix, grouped):
    """A frequency table and its low frequency table of values grouped by their shape or a part of the date."""
    counts = {}
    for v in grouped:
        counts[v] = counts.get(v, 0) + 1
    e[prefix + "FrequencyTable"] = [[v, c] for v, c in sorted(counts.items(), key=lambda kv: -kv[1])[:FREQUENCY_VALUES]]
    e[prefix + "LowFrequencyTable"] = [[v, c] for v, c in sorted(counts.items(), key=lambda kv: kv[1])[:FREQUENCY_VALUES]]


def expected(rows):
    out = {"table": "customers", "rows": N, "frequencyValues": FREQUENCY_VALUES, "columns": {},
           "patterns": [{"name": n, "library": lib, "kind": k, "expression": x, "columns": c} for n, lib, k, x, c in PATTERNS]}
    for name, _, _, kind, default in COLUMNS:
        values = [text_of(r[name], kind, name) if kind == "TEXT" else r[name] for r in rows]
        e = {"kind": kind}
        nulls = sum(v is None for v in values)
        e["nullCount"] = nulls
        counts = {}
        for v in values:
            counts[v] = counts.get(v, 0) + 1
        e["distinctCount"] = len(counts)  # NULL counts as one value, as SELECT DISTINCT does
        e["uniqueCount"] = sum(1 for c in counts.values() if c == 1)
        e["duplicateCount"] = sum(1 for c in counts.values() if c > 1)
        if default is not None:
            e["defaultValue"] = default
            e["defaultValueCount"] = sum(1 for v in values if v is not None and str(v) == default)
        if kind == "TEXT":
            e["blankCount"] = sum(blank(v) for v in values)
            lengths = {
                "": [len(v) for v in values if v is not None and not blank(v)],
                "WithBlank": [len(v) for v in values if v is not None],
                "WithNull": [len(v or "") for v in values if not blank(v)],
                "WithBlankAndNull": [len(v or "") for v in values],
            }
            for suffix, ls in lengths.items():
                if ls:
                    e["minLength" + suffix] = min(ls)
                    e["maxLength" + suffix] = max(ls)
                    e["avgLength" + suffix] = num(Decimal(sum(ls)) / Decimal(len(ls)))
        present = sorted(v for v in values if v is not None)
        if kind == "NUMBER":
            dec = [Decimal(v) for v in present]
            e["minimum"], e["maximum"] = num(dec[0]), num(dec[-1])
            e["sum"] = num(sum(dec))
            e["mean"] = num(sum(dec) / len(dec))
            e["lowerQuartile"] = num(percentile(dec, "0.25"))
            e["median"] = num(percentile(dec, "0.5"))
            e["upperQuartile"] = num(percentile(dec, "0.75"))
            e["iqr"] = num(percentile(dec, "0.75") - percentile(dec, "0.25"))
            e["range"] = num(dec[-1] - dec[0])
        if kind == "DATE":
            e["minimum"], e["maximum"] = shown(present[0]), shown(present[-1])
        ranked = sorted(counts.items(), key=lambda kv: -kv[1])
        e["frequencyTable"] = [[shown(v), c] for v, c in ranked[:FREQUENCY_VALUES]]
        e["lowFrequencyTable"] = [[shown(v), c] for v, c in sorted(counts.items(), key=lambda kv: kv[1])[:FREQUENCY_VALUES]]
        if kind == "TEXT":
            tables(e, "pattern", [None if v is None else v.translate(SHAPE) for v in values])
        if kind == "DATE":
            def part(v, p):
                if v is None:
                    return None
                if p == "year":
                    return f"{v.year:04d}"
                if p == "quarter":
                    return f"{v.year:04d}-Q{(v.month - 1) // 3 + 1}"
                if p == "month":
                    return f"{v.year:04d}-{v.month:02d}"
                iy, iw, _ = v.isocalendar()
                return f"{iy:04d}-W{iw:02d}"
            for p in ("year", "quarter", "month", "week"):
                tables(e, p, [part(v, p) for v in values])
        for pname, _, pkind, expr, cols in PATTERNS:
            if name not in cols:
                continue
            present = [v for v in values if v is not None and not blank(v)]
            if pkind == "SQL":
                rx = re.compile("^" + re.escape(expr).replace("%", ".*").replace("_", ".") + "$", re.S)
                ok = sum(1 for v in present if rx.match(v))
            else:
                rx = re.compile(expr)
                ok = sum(1 for v in present if rx.search(v))
            e["match:" + pname] = ok
            e["nomatch:" + pname] = len(present) - ok
        out["columns"][name] = e
    path = HERE / "expected/customers.json"
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(out, indent=1, ensure_ascii=False) + "\n", encoding="utf-8")
    return out


if __name__ == "__main__":
    rows = make_rows()
    plant_dependency(rows)
    write_sql(rows)
    e = expected(rows)
    orders = make_orders()
    plant_correlations(orders, rows)
    write_orders(orders)
    corr = expected_correlations(orders)
    rel = expected_relations(rows, orders)
    contacts = write_contacts(make_contacts())
    ru = expected_rules(rows, orders)
    for name, c in e["columns"].items():
        print(f"{name:15} nulls {c['nullCount']:5}  blanks {c.get('blankCount', '-'):>5}  distinct {c['distinctCount']:6}  duplicates {c['duplicateCount']:5}")
    for i in corr["items"]:
        print(f"correlation {i['key']}: {i['corr:groups']} groups", {k: v for k, v in i.items() if k.startswith("corr:") and k != "corr:groups"})
    for t, e in ru["analyses"].items():
        print(f"rules on {t}: all met {e['rules:allMet']} of {e['rowCount']}", {n: v["rule:failed"] for n, v in e["rules"].items()})
    print("orders in customers:", {k: v for k, v in rel["redundancy"].items() if k.startswith("red:")})
    print(f"contacts: {contacts['rows']} rows, {contacts['people']} people, {len(contacts['duplicates'])} people with duplicates")
    for k, d in rel["dependency"].items():
        print(f"{k}: strength {d['fd:strength']}, {d['fd:conflicts']} conflicts, {d['fd:conflictRows']} rows, {d['fd:skipped']} skipped")
