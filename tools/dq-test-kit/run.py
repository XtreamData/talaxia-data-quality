#!/usr/bin/env python3
"""The Data Quality test kit: profiles the sample table `customers` on PostgreSQL and MySQL through Data Quality's API
and compares every figure with expected/customers.json.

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


def analysis_body(db, connection_id, columns, indicators, expected):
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
        chosen.append({"name": c["name"], "type": c["type"], "size": c["size"], "scale": c["scale"], "nullable": c["nullable"],
                       "kind": c["kind"], "defaultValue": e.get("defaultValue"), "indicators": ids})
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


def check(db, detail, expected):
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
            if key in ("frequencyTable", "lowFrequencyTable"):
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

        kind, container = ("schema", "public") if db == "postgres" else ("catalog", "samples")
        q = f"kind={kind}&container={container}&table=customers"
        columns = api.call("GET", f"/api/projects/{pid}/connections/{conn['id']}/columns?{q}")
        indicators = api.call("GET", f"/api/indicators?flavour={urllib.request.quote(conn['flavour'])}")
        body = analysis_body(db, conn["id"], columns, indicators, expected)
        analyses = {a["name"]: a for a in api.call("GET", f"/api/projects/{pid}/analyses")["analyses"]}
        if body["name"] in analyses:
            analysis = api.call("PUT", f"/api/projects/{pid}/analyses/{analyses[body['name']]['id']}", body)
        else:
            analysis = api.call("POST", f"/api/projects/{pid}/analyses", body)

        run = api.call("POST", f"/api/projects/{pid}/analyses/{analysis['id']}/runs")
        started = time.time()
        while True:
            detail = api.call("GET", f"/api/projects/{pid}/runs/{run['id']}")
            if detail["run"]["status"] not in ("QUEUED", "RUNNING"):
                break
            if time.time() - started > 1800:
                raise SystemExit("The run did not end within 30 minutes.")
            time.sleep(1)
        r = detail["run"]
        print(f"  {db}: run {r['id']} {r['status']} in {r['millis'] / 1000:.1f} s, {r['queriesTotal']} queries, score {r['score']:.1f} %"
              if r.get("score") is not None else f"  {db}: run {r['id']} {r['status']}: {r.get('message')}")
        checked, problems = check(db, detail, expected)
        if problems:
            failed = True
            print(f"  {db}: {len(problems)} of {checked} figures differ:")
            for x in problems:
                print("    - " + x)
        else:
            print(f"  {db}: all {checked} figures match")
    sys.exit(1 if failed else 0)


if __name__ == "__main__":
    main()
