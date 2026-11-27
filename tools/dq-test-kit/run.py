#!/usr/bin/env python3
"""The Data Quality test kit: profiles the sample table `customers` on PostgreSQL and MySQL through Data Quality's API
and compares every figure with expected/customers.json; then runs the redundancy analysis orders → customers (on each
database, and across them: orders on PostgreSQL, customers on MySQL) and the dependency analysis of customers, and
compares them with expected/relations.json.

    python3 tools/dq-test-kit/run.py --password <admin password>

It signs in to Data Quality, makes (or reuses) the project "DQ test kit" and a connection per database, an analysis of
all 14 columns with every indicator of DQ 0.2.0 that applies, runs them and prints what differs. Exit code 0 when
every figure matches. Only the Python standard library is needed.

Options (defaults in brackets):
    --url        Data Quality's address [http://localhost:8090]
    --user       an administrator [admin]
    --password   its password [$TALAXIA_DQ_ADMIN_PASSWORD]
    --databases  postgres,mysql [both]
    --pg-host, --pg-port, --mysql-host, --mysql-port
                 where the Data Quality server reaches the sample databases
                 [dq-samples-postgres:5432, dq-samples-mysql:3306: the kit's containers, on the "talaxia" network]
"""

import argparse
import http.cookiejar
import json
import os
import sys
import time
import urllib.error
import urllib.request
from decimal import Decimal, InvalidOperation
from pathlib import Path

HERE = Path(__file__).resolve().parent
PROJECT = "DQ test kit"


class Api:
    def __init__(self, base):
        self.base = base.rstrip("/")
        self.jar = http.cookiejar.CookieJar()
        self.http = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(self.jar))

    def call(self, method, path, body=None):
        data = None if body is None else json.dumps(body).encode()
        req = urllib.request.Request(self.base + path, data=data, method=method)
        req.add_header("Accept", "application/json")
        if data is not None:
            req.add_header("Content-Type", "application/json")
        token = next((c.value for c in self.jar if c.name == "XSRF-TOKEN"), None)
        if token and method != "GET":
            req.add_header("X-XSRF-TOKEN", token)
        try:
            with self.http.open(req, timeout=120) as r:
                text = r.read().decode()
                return json.loads(text) if text else None
        except urllib.error.HTTPError as e:
            detail = e.read().decode()
            try:
                detail = json.loads(detail).get("detail", detail)
            except ValueError:
                pass
            raise SystemExit(f"{method} {path}: {e.code} {detail}")

    def sign_in(self, user, password):
        self.call("GET", "/api/auth/csrf")
        self.call("POST", "/api/auth/login", {"username": user, "password": password})


def connection_body(db, args):
    if db == "postgres":
        return {"name": "kit_postgres", "form": "KNOWN", "databaseType": "postgresql", "host": args.pg_host, "port": args.pg_port,
                "database": "samples", "schema": "public", "username": "dq_reader", "password": "dq_reader", "label": "KIT"}
    return {"name": "kit_mysql", "form": "KNOWN", "databaseType": "mysql", "host": args.mysql_host, "port": args.mysql_port,
            "database": "samples", "username": "dq_reader", "password": "dq_reader", "label": "KIT"}


def pattern_refs(api, pid, expected):
    """The kit's patterns in the library: system ones by name, and the project pattern it makes (once)."""
    lib = api.call("GET", f"/api/projects/{pid}/patterns")
    refs = {}
    for p in expected["patterns"]:
        if p["library"] == "system":
            found = [x for x in lib["system"] if x["name"] == p["name"]]
            if not found:
                raise SystemExit(f"The system pattern {p['name']} is not in Data Quality's library.")
            refs[p["name"]] = found[0]["ref"]
        else:
            found = [x for x in lib["project"] if x["name"] == p["name"]]
            body = {"name": p["name"], "folder": "Test kit", "kind": p["kind"], "description": "Made by tools/dq-test-kit/run.py",
                    "expressions": {"SQL": p["expression"]}}
            made = api.call("PUT", f"/api/projects/{pid}/patterns/{found[0]['id']}", body) if found else api.call("POST", f"/api/projects/{pid}/patterns", body)
            refs[p["name"]] = made["ref"]
    return refs


def analysis_body(db, connection_id, columns, indicators, expected, refs):
    """Every column, with every indicator that applies to its kind (and the default value count where it has one)."""
    chosen = []
    for c in columns:
        e = expected["columns"][c["name"]]
        ids = []
        for g in indicators["groups"]:
            for i in g["indicators"]:
                if c["kind"] in i["kinds"] and i["available"]:
                    if i["id"] == "defaultValueCount" and "defaultValue" not in e:
                        continue
                    ids.append(i["id"])
        patterns = [refs[p["name"]] for p in expected["patterns"] if c["name"] in p["columns"]]
        chosen.append({"name": c["name"], "type": c["type"], "size": c["size"], "scale": c["scale"], "nullable": c["nullable"],
                       "kind": c["kind"], "defaultValue": e.get("defaultValue"), "indicators": ids, "patterns": patterns})
    if db == "postgres":
        where = {"containerKind": "schema", "container": "public"}
    else:
        where = {"containerKind": "catalog", "container": "samples"}
    return {"name": f"Customers on {db}", "folder": "Test kit", "connectionId": connection_id, "table": "customers",
            "columns": chosen, "frequencyValues": expected["frequencyValues"], **where}


def same(expected, actual):
    if expected is None or actual is None:
        return expected is None and actual is None
    try:
        return abs(Decimal(str(expected)) - Decimal(str(actual))) <= Decimal("0.000001")
    except InvalidOperation:
        return str(expected) == str(actual)


def compare_frequency(name, expected, actual):
    """Counts in the same order; values too, except where several share the last count (their order is the database's)."""
    problems = []
    exp_counts = [c for _, c in expected]
    act = [(None if v.get("isNull") else v.get("value"), v["count"]) for v in actual]
    act_counts = [c for _, c in act]
    if exp_counts != act_counts:
        return [f"{name}: counts {act_counts[:8]}... expected {exp_counts[:8]}..."]
    boundary = exp_counts[-1] if exp_counts else None
    known = {(v, c) for v, c in expected}
    for v, c in act:
        if c != boundary and (v, c) not in known:
            problems.append(f"{name}: {v!r} x{c} is not expected")
    return problems


def check(db, detail, expected, refs):
    figures = {(r["column"], r["indicator"]): r for r in detail["results"]}
    problems = []
    rc = figures.get(("", "rowCount"))
    if not rc or not same(expected["rows"], rc["value"]):
        problems.append(f"row count {rc and rc['value']} expected {expected['rows']}")
    checked = 0
    for column, e in expected["columns"].items():
        for key, want in e.items():
            if key in ("kind", "defaultValue"):
                continue
            if key.startswith(("match:", "nomatch:")):
                kind, name = key.split(":", 1)
                key = f"{kind}:{refs[name]}"
            if key.endswith("Table"):
                got = detail["values"].get(column, {}).get(key)
                if got is None:
                    problems.append(f"{column}.{key}: missing")
                else:
                    problems += compare_frequency(f"{column}.{key}", want, got)
                checked += 1
                continue
            r = figures.get((column, key))
            if r is None:
                problems.append(f"{column}.{key}: missing")
            elif not r["ok"]:
                problems.append(f"{column}.{key}: failed: {r['error']}")
            elif not same(want, r["value"]):
                problems.append(f"{column}.{key}: {r['value']} expected {want}")
            checked += 1
    return checked, problems


def drill(api, pid, detail, expected, refs):
    """The rows behind a few figures: as many as the figure says (at most 100), and the right ones."""
    problems = []
    run = detail["run"]["id"]
    email = expected["columns"]["email"]
    cases = [
        ({"column": "email", "kind": "null"}, email["nullCount"], lambda r: r is None),
        ({"column": "email", "kind": "blank"}, email["blankCount"], lambda r: r is not None and r.strip(" ") == ""),
        ({"column": "status", "kind": "default"}, expected["columns"]["status"]["defaultValueCount"], lambda r: r == "active"),
        ({"column": "email", "kind": "nomatch", "pattern": refs["Email Address"]}, email["nomatch:Email Address"], None),
        ({"column": "country", "kind": "value", "indicator": "frequencyTable", "value": "UK"}, 40, lambda r: r == "UK"),
    ]
    for body, count, ok in cases:
        rows = api.call("POST", f"/api/projects/{pid}/runs/{run}/rows", body)
        at = [c.lower() for c in rows["columns"]].index(body["column"])
        want = min(count, 100)
        if len(rows["rows"]) != want or rows["more"] != (count > 100):
            problems.append(f"rows behind {body['column']} {body['kind']}: {len(rows['rows'])} rows, more {rows['more']}; expected {want}")
        bad = [r[at] for r in rows["rows"] if ok and not ok(r[at])]
        if bad:
            problems.append(f"rows behind {body['column']} {body['kind']}: wrong values {bad[:3]}")
    return problems


def upsert(api, pid, body):
    analyses = {a["name"]: a for a in api.call("GET", f"/api/projects/{pid}/analyses")["analyses"]}
    if body["name"] in analyses:
        return api.call("PUT", f"/api/projects/{pid}/analyses/{analyses[body['name']]['id']}", body)
    return api.call("POST", f"/api/projects/{pid}/analyses", body)


def run_to_end(api, pid, analysis):
    run = api.call("POST", f"/api/projects/{pid}/analyses/{analysis['id']}/runs")
    started = time.time()
    while True:
        detail = api.call("GET", f"/api/projects/{pid}/runs/{run['id']}")
        if detail["run"]["status"] not in ("QUEUED", "RUNNING"):
            return detail
        if time.time() - started > 1800:
            raise SystemExit("The run did not end within 30 minutes.")
        time.sleep(1)


def where(db):
    return {"containerKind": "schema", "container": "public"} if db == "postgres" else {"containerKind": "catalog", "container": "samples"}


def check_figures(detail, column, expected):
    figures = {(r["column"], r["indicator"]): r for r in detail["results"]}
    problems = []
    for key, want in expected.items():
        if key in ("fd:largest", "splits"):
            continue
        r = figures.get((column, key))
        if r is None:
            problems.append(f"{column or '(table)'}.{key}: missing")
        elif not r["ok"]:
            problems.append(f"{column or '(table)'}.{key}: failed: {r['error']}")
        elif not same(want, r["value"]):
            problems.append(f"{column or '(table)'}.{key}: {r['value']} expected {want}")
    return len(expected), problems


def redundancy(api, pid, name, conn_a, db_a, conn_b, db_b, rel):
    """orders (A) in customers (B) and back; the rows behind not found and null keys."""
    body = {"name": name, "folder": "Test kit", "kind": "redundancy", "connectionId": conn_a, "table": "orders", "columns": [], **where(db_a),
            "redundancy": {"connectionId": conn_b, "table": "customers", "columnsA": ["customer_id"], "columnsB": ["customer_id"],
                           "directions": "BOTH", **where(db_b)}}
    detail = run_to_end(api, pid, upsert(api, pid, body))
    r = detail["run"]
    print(f"  {name}: run {r['id']} {r['status']} in {r['millis'] / 1000:.1f} s, score {r.get('score') or 0:.2f} %")
    want = rel["redundancy"]
    checked, problems = check_figures(detail, "", want)
    for direction, kind, count, test in (("ab", "notFound", want["red:ab:notFound"], lambda v: v is not None and int(v) > 10000),
                                         ("ab", "nullKey", want["red:ab:nullKey"], lambda v: v is None),
                                         ("ba", "notFound", want["red:ba:notFound"], None)):
        rows = api.call("POST", f"/api/projects/{pid}/runs/{r['id']}/rows", {"column": direction, "kind": kind})
        if len(rows["rows"]) != min(count, 100) or rows["more"] != (count > 100):
            problems.append(f"rows behind {direction} {kind}: {len(rows['rows'])} rows, more {rows['more']}; expected {min(count, 100)}")
        if test:
            at = [c.lower() for c in rows["columns"]].index("customer_id")
            bad = [x[at] for x in rows["rows"] if not test(x[at])]
            if bad:
                problems.append(f"rows behind {direction} {kind}: wrong customer_id {bad[:3]}")
        checked += 1
    return checked, problems


def dependency(api, pid, db, conn, rel):
    pairs = [{"determinant": k.split(" \u2192 ")[0], "dependent": k.split(" \u2192 ")[1]} for k in rel["dependency"]]
    body = {"name": f"Customer dependencies on {db}", "folder": "Test kit", "kind": "dependency", "connectionId": conn, "table": "customers",
            "columns": [], "frequencyValues": rel["frequencyValues"], "dependency": {"pairs": pairs}, **where(db)}
    detail = run_to_end(api, pid, upsert(api, pid, body))
    r = detail["run"]
    print(f"  {body['name']}: run {r['id']} {r['status']} in {r['millis'] / 1000:.1f} s, score {r.get('score') or 0:.4f} %")
    checked, problems = 0, []
    for key, want in rel["dependency"].items():
        n, p = check_figures(detail, key, want)
        checked += n
        problems += p
        got = detail["values"].get(key, {}).get("fd:largest")
        if want["fd:largest"]:
            if got is None:
                problems.append(f"{key} largest conflicts: missing")
                continue
            problems += compare_frequency(f"{key} largest conflicts", want["fd:largest"], got)
            for k, v in enumerate(got):
                split = want["splits"].get(v.get("value"))
                actual = sorted([[x.get("value"), x["count"]] for x in detail["values"][key].get(f"fd:split:{k}", [])], key=lambda x: (-x[1], str(x[0])))
                if split is not None and actual != split:
                    problems.append(f"{key} conflict {v.get('value')}: {actual} expected {split}")
                checked += 1
            first = got[0]
            rows = api.call("POST", f"/api/projects/{pid}/runs/{r['id']}/rows", {"column": key, "kind": "conflict", "value": first["value"]})
            if len(rows["rows"]) != min(first["count"], 100):
                problems.append(f"rows behind conflict {first['value']}: {len(rows['rows'])} expected {first['count']}")
            checked += 1
    return checked, problems


MATCH = {
    "keyColumns": ["contact_id"], "dateColumn": "updated_at",
    "blocking": [{"column": "postal_code", "function": "exact"}],
    "rules": [
        {"name": "person", "threshold": 0.88, "confident": 0.95, "columns": [
            {"column": "first_name", "function": "jaroWinkler", "weight": 1},
            {"column": "last_name", "function": "jaroWinkler", "weight": 1},
            {"column": "birth_date", "function": "exact", "weight": 1, "nulls": "ANY"},
            {"column": "email", "function": "levenshtein", "weight": 0.5, "nulls": "ANY"}]},
        {"name": "contact", "threshold": 0.9, "confident": 0.97, "columns": [
            {"column": "email", "function": "levenshtein", "weight": 2},
            {"column": "birth_date", "function": "exact", "weight": 1},
            {"column": "phone", "function": "levenshtein", "weight": 1, "nulls": "ANY"}]},
    ]}


def matching(api, pid, db, conn, contacts):
    """contacts: the groups found against the people planted: recall (pairs of one person's rows grouped together) and
    rows in a wrong group (a group holding rows of two people); then a group's rows, fetched by key."""
    body = {"name": f"Contacts duplicates on {db}", "folder": "Test kit", "kind": "match", "connectionId": conn, "table": "contacts",
            "columns": [], "match": MATCH, **where(db)}
    detail = run_to_end(api, pid, upsert(api, pid, body))
    r = detail["run"]
    figures = {x["indicator"]: x["value"] for x in detail["results"]}
    print(f"  {body['name']}: run {r['id']} {r['status']} in {r['millis'] / 1000:.1f} s, {figures.get('match:groups')} groups, "
          f"{figures.get('match:rowsInGroups')} rows in groups, {figures.get('match:review')} to review")
    problems = []
    if r["status"] != "SUCCEEDED":
        return 1, [f"the run {r['status']}: {r.get('message')}"]
    if int(figures["match:rowsRead"]) != contacts["rows"]:
        problems.append(f"rows read {figures['match:rowsRead']} expected {contacts['rows']}")
    page = api.call("GET", f"/api/projects/{pid}/runs/{r['id']}/groups?limit=5000")
    group_of = {}
    for g in page["groups"]:
        for key in g["keys"]:
            group_of[key[0]] = g["no"]
    person = contacts["person"]
    pairs = found = 0
    for ids in contacts["duplicates"]:
        for i in range(len(ids)):
            for j in range(i + 1, len(ids)):
                pairs += 1
                a, b = group_of.get(str(ids[i])), group_of.get(str(ids[j]))
                found += a is not None and a == b
    recall = found / pairs
    members = {}
    for k, g in group_of.items():
        members.setdefault(g, set()).add(person[k])
    wrong = sum(1 for k, g in group_of.items() if len(members[g]) > 1)
    share = wrong / contacts["rows"]
    print(f"  {body['name']}: recall {recall:.1%} ({found} of {pairs} pairs), rows in a wrong group {wrong} ({share:.2%})")
    if recall < contacts["recallAtLeast"]:
        problems.append(f"recall {recall:.1%} below {contacts['recallAtLeast']:.0%}")
    if share > contacts["wrongAtMost"]:
        problems.append(f"rows in a wrong group {share:.2%} above {contacts['wrongAtMost']:.0%}")
    first = page["groups"][0]
    rows = api.call("POST", f"/api/projects/{pid}/runs/{r['id']}/groups/{first['no']}/rows")
    if len(rows["rows"]) != min(first["size"], 100) or any(x is None for x in rows["rows"]) or rows["master"] < 0:
        problems.append(f"rows of group {first['no']}: {len(rows['rows'])} rows, master {rows['master']}")
    return 4, problems


def correlations(api, pid, db, conn, corr):
    """orders: amount by country, order date by status, status × country with its grid; the rows behind a group."""
    items = [{"kind": i["kind"], "groupBy": i["groupBy"], "measure": i["measure"]} for i in corr["items"]]
    body = {"name": f"Orders correlations on {db}", "folder": "Test kit", "kind": "correlation", "connectionId": conn, "table": "orders",
            "columns": [], "frequencyValues": corr["frequencyValues"], "correlation": {"items": items}, **where(db)}
    detail = run_to_end(api, pid, upsert(api, pid, body))
    r = detail["run"]
    print(f"  {body['name']}: run {r['id']} {r['status']} in {r['millis'] / 1000:.1f} s, {r['queriesTotal']} queries")
    figures = {(x["column"], x["indicator"]): x for x in detail["results"]}
    checked, problems = 0, []
    for item in corr["items"]:
        key = item["key"]
        for k, want in item.items():
            if not k.startswith("corr:"):
                continue
            got = figures.get((key, k))
            checked += 1
            if got is None or not got["ok"]:
                problems.append(f"{key} {k}: {'missing' if got is None else 'failed: ' + str(got['error'])}")
            elif not same(want, got["value"]):
                problems.append(f"{key} {k}: {got['value']} expected {want}")
        top = detail["values"].get(key, {}).get("corr:top")
        if top is None:
            problems.append(f"{key}: no groups kept")
            continue
        problems += compare_frequency(f"{key} groups", item["top"], top)
        for v in top:
            want = item["stats"].get(str(None if v.get("isNull") else v.get("value")))
            if want is None:
                continue
            extra = v.get("extra") or {}
            for k in ("measured", "min", "avg", "max", "first", "last"):
                if k in want and not same(want[k], extra.get(k)):
                    problems.append(f"{key} group {v.get('value')} {k}: {extra.get(k)} expected {want[k]}")
            checked += 1
        if "grid" in item:
            got = (detail["values"].get(key, {}).get("corr:grid") or [{}])[0].get("extra") or {}
            g = item["grid"]
            if got.get("rows") != g["rows"] or got.get("cols") != g["cols"] or got.get("cells") != g["cells"]:
                problems.append(f"{key} grid: rows {got.get('rows')} cols {got.get('cols')} differ from the expected")
            checked += 1
        first = top[0]
        parts = (first.get("extra") or {}).get("parts")
        rows = api.call("POST", f"/api/projects/{pid}/runs/{r['id']}/rows", {"column": key, "kind": "group", "parts": parts})
        if len(rows["rows"]) != min(first["count"], 100):
            problems.append(f"rows behind {key} {first.get('value')}: {len(rows['rows'])} expected {min(first['count'], 100)}")
        checked += 1
    return checked, problems


def rule_refs(api, pid, rules, extra=()):
    """The kit's rules in the libraries (made once, kept up to date): name → ref."""
    lib = api.call("GET", f"/api/projects/{pid}/rules")
    refs = {}
    for r in list(rules) + list(extra):
        body = {"name": r["name"], "folder": "Test kit", "criticality": 4, "condition": r["condition"], "join": r["join"],
                "description": "Made by tools/dq-test-kit/run.py"}
        if r.get("library") == "installation":
            found = [x for x in lib["installation"] if x["name"] == r["name"]]
            made = api.call("PUT", f"/api/admin/rules/{found[0]['id']}", body) if found else api.call("POST", "/api/admin/rules", body)
        else:
            found = [x for x in lib["project"] if x["name"] == r["name"]]
            made = api.call("PUT", f"/api/projects/{pid}/rules/{found[0]['id']}", body) if found else api.call("POST", f"/api/projects/{pid}/rules", body)
        refs[r["name"]] = made["ref"]
    return refs


def table_rules(api, pid, name, conn, db, table, names, refs, want):
    """A table analysis: each rule's counts, the rows that meet all, and the rows that fail the first rule."""
    body = {"name": name, "folder": "Test kit", "kind": "rules", "connectionId": conn, "table": table, "columns": [],
            "rules": {"refs": [refs[n] for n in names]}, **where(db)}
    detail = run_to_end(api, pid, upsert(api, pid, body))
    r = detail["run"]
    print(f"  {name}: run {r['id']} {r['status']} in {r['millis'] / 1000:.1f} s, score {r.get('score') or 0:.2f} %")
    figures = {(x["column"], x["indicator"]): x for x in detail["results"]}
    checked, problems = 0, []
    def check(column, key, value):
        nonlocal checked
        got = figures.get((column, key))
        checked += 1
        if got is None or not got["ok"]:
            problems.append(f"{column or '(table)'} {key}: {'missing' if got is None else 'failed: ' + str(got['error'])}")
        elif not same(value, got["value"]):
            problems.append(f"{column or '(table)'} {key}: {got['value']} expected {value}")
    check("", "rowCount", want["rowCount"])
    check("", "rules:allMet", want["rules:allMet"])
    for n in names:
        for k, v in want["rules"][n].items():
            check(refs[n], k, v)
    first = names[0]
    failed = want["rules"][first]["rule:failed"]
    rows = api.call("POST", f"/api/projects/{pid}/runs/{r['id']}/rows", {"column": refs[first], "kind": "failed"})
    checked += 1
    if len(rows["rows"]) != min(failed, 100) or rows["more"] != (failed > 100):
        problems.append(f"rows failing {first}: {len(rows['rows'])}, more {rows['more']}; expected {min(failed, 100)}")
    return checked, problems


def main():
    p = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    p.add_argument("--url", default="http://localhost:8090")
    p.add_argument("--user", default="admin")
    p.add_argument("--password", default=os.environ.get("TALAXIA_DQ_ADMIN_PASSWORD"))
    p.add_argument("--databases", default="postgres,mysql")
    p.add_argument("--pg-host", default="dq-samples-postgres")
    p.add_argument("--pg-port", type=int, default=5432)
    p.add_argument("--mysql-host", default="dq-samples-mysql")
    p.add_argument("--mysql-port", type=int, default=3306)
    args = p.parse_args()
    if not args.password:
        raise SystemExit("Give the administrator's password: --password, or TALAXIA_DQ_ADMIN_PASSWORD.")
    expected = json.loads((HERE / "expected/customers.json").read_text(encoding="utf-8"))

    api = Api(args.url)
    api.sign_in(args.user, args.password)
    project = next((x for x in api.call("GET", "/api/admin/projects") if x["name"] == PROJECT), None)
    if project is None:
        project = api.call("POST", "/api/admin/projects", {"name": PROJECT, "description": "Made by tools/dq-test-kit/run.py"})
    pid = project["id"]
    print(f"Project {PROJECT} ({pid}) on {args.url}")

    refs = pattern_refs(api, pid, expected)
    rel = json.loads((HERE / "expected/relations.json").read_text(encoding="utf-8"))
    contacts = json.loads((HERE / "expected/contacts.json").read_text(encoding="utf-8"))
    corr = json.loads((HERE / "expected/correlations.json").read_text(encoding="utf-8"))
    ru = json.loads((HERE / "expected/rules.json").read_text(encoding="utf-8"))
    rrefs = rule_refs(api, pid, ru["rules"])
    customer_rules = [x["name"] for x in ru["rules"] if x["table"] == "customers"]
    order_rules = [x["name"] for x in ru["rules"] if x["table"] == "orders"]
    connected = {}
    failed = False
    for db in [d.strip() for d in args.databases.split(",") if d.strip()]:
        body = connection_body(db, args)
        existing = {c["name"]: c for c in api.call("GET", f"/api/projects/{pid}/connections")}
        if body["name"] in existing:
            conn = api.call("PUT", f"/api/projects/{pid}/connections/{existing[body['name']]['id']}", body)
        else:
            conn = api.call("POST", f"/api/projects/{pid}/connections", body)
        test = api.call("POST", f"/api/projects/{pid}/connections/{conn['id']}/test")
        if not test["ok"]:
            print(f"  {db}: the connection test failed: {test['message']}")
            failed = True
            continue
        print(f"  {db}: {test['product']} {test['productVersion']}" + ("  (warning: this user can write)" if test.get("canWrite") else ""))
        connected[db] = conn["id"]

        kind, container = ("schema", "public") if db == "postgres" else ("catalog", "samples")
        q = f"kind={kind}&container={container}&table=customers"
        columns = api.call("GET", f"/api/projects/{pid}/connections/{conn['id']}/columns?{q}")
        indicators = api.call("GET", f"/api/indicators?flavour={urllib.request.quote(conn['flavour'])}")
        body = analysis_body(db, conn["id"], columns, indicators, expected, refs)
        detail = run_to_end(api, pid, upsert(api, pid, body))
        r = detail["run"]
        print(f"  {db}: run {r['id']} {r['status']} in {r['millis'] / 1000:.1f} s, {r['queriesTotal']} queries, score {r['score']:.1f} %"
              if r.get("score") is not None else f"  {db}: run {r['id']} {r['status']}: {r.get('message')}")
        checked, problems = check(db, detail, expected, refs)
        problems += drill(api, pid, detail, expected, refs)
        if problems:
            failed = True
            print(f"  {db}: {len(problems)} of {checked} figures differ:")
            for x in problems:
                print("    - " + x)
        else:
            print(f"  {db}: all {checked} figures match")

        # 0.4.0: redundancy and functional dependency
        n1, p1 = redundancy(api, pid, f"Orders to customers on {db}", conn["id"], db, conn["id"], db, rel)
        n2, p2 = dependency(api, pid, db, conn["id"], rel)
        failed |= report(db + " redundancy and dependency", n1 + n2, p1 + p2)

        # 0.5.0: match analysis
        n3, p3 = matching(api, pid, db, conn["id"], contacts)
        failed |= report(db + " matching", n3, p3)

        # 0.6.0: correlation analysis
        n4, p4 = correlations(api, pid, db, conn["id"], corr)
        failed |= report(db + " correlations", n4, p4)

        # 0.7.0: business rules
        n5, p5 = table_rules(api, pid, f"Customer rules on {db}", conn["id"], db, "customers", customer_rules, rrefs, ru["analyses"]["customers"])
        n6, p6 = table_rules(api, pid, f"Order rules on {db}", conn["id"], db, "orders", order_rules, rrefs, ru["analyses"]["orders"])
        failed |= report(db + " business rules", n5 + n6, p5 + p6)

    if "postgres" in connected and "mysql" in connected:
        n, p = redundancy(api, pid, "Orders on postgres to customers on mysql", connected["postgres"], "postgres", connected["mysql"], "mysql", rel)
        failed |= report("across connections", n, p)
        # a rule whose joined table is on the other database: only "a matching row exists"
        across = {"name": "Customer exists in MySQL", "condition": None,
                  "join": {"connectionId": connected["mysql"], "containerKind": "catalog", "container": "samples", "table": "customers",
                           "columnsA": ["customer_id"], "columnsB": ["customer_id"]}}
        rrefs.update(rule_refs(api, pid, [], [across]))
        exists = ru["analyses"]["orders"]["rules"]["Customer exists"]
        want = {"rowCount": ru["analyses"]["orders"]["rowCount"], "rules:allMet": exists["rule:met"], "rules": {"Customer exists in MySQL": exists}}
        n, p = table_rules(api, pid, "Order rules across connections", connected["postgres"], "postgres", "orders", ["Customer exists in MySQL"], rrefs, want)
        failed |= report("rules across connections", n, p)
    sys.exit(1 if failed else 0)


def report(what, checked, problems):
    if problems:
        print(f"  {what}: {len(problems)} of {checked} figures differ:")
        for x in problems:
            print("    - " + x)
        return True
    print(f"  {what}: all {checked} figures match")
    return False


if __name__ == "__main__":
    main()
