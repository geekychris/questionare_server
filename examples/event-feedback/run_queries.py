#!/usr/bin/env python3
"""Runs the cells of queries.sql through Trino's REST API (Python 3 standard library only).

    python3 run_queries.py --campaign 7               run every cell except the setup one and print the tables
    python3 run_queries.py --campaign 7 --cell 2      only the cell with that number (0 = the first)

TRINO_URL (default http://localhost:18080) and TRINO_USER (default "example") come from the environment.
The local stack has no Trino authentication; for a Trino that needs it, use a real client and paste the cells.
"""
import argparse
import json
import os
import re
import sys
import time
import urllib.error
import urllib.request

HERE = os.path.dirname(os.path.abspath(__file__))


class TrinoError(Exception):
    pass


def cells(path=None):
    """[(title, sql)] from a notebook-style SQL file: a cell starts at a line beginning with '-- %%'."""
    out, title, buf = [], None, []
    with open(path or os.path.join(HERE, "queries.sql"), encoding="utf-8") as f:
        lines = f.readlines()
    for line in lines:
        m = re.match(r"--\s*%%\s*(.*)", line)
        if m:
            if title is not None:
                out.append((title, "".join(buf).strip()))
            title, buf = m.group(1).strip(), []
        elif title is not None:
            buf.append(line)
    if title is not None:
        out.append((title, "".join(buf).strip()))
    return out


def sql_literal(v):
    """A Trino literal for a Python value (used by load.py to insert the labels)."""
    if v is None:
        return "NULL"
    if isinstance(v, bool):
        return "true" if v else "false"
    if isinstance(v, (int, float)):
        return repr(v)
    if isinstance(v, (list, tuple)):
        return "CAST(ARRAY[%s] AS ARRAY(VARCHAR))" % ", ".join(sql_literal(x) for x in v) if v else "CAST(ARRAY[] AS ARRAY(VARCHAR))"
    return "'" + str(v).replace("'", "''") + "'"


def run(sql, base=None, user=None, timeout=300):
    """Executes one statement; returns (column names, rows)."""
    base = (base or os.environ.get("TRINO_URL", "http://localhost:18080")).rstrip("/")
    user = user or os.environ.get("TRINO_USER", "example")
    req = urllib.request.Request(base + "/v1/statement", data=sql.encode("utf-8"), method="POST",
                                 headers={"X-Trino-User": user, "X-Trino-Catalog": "iceberg", "X-Trino-Schema": "surveys"})
    columns, rows, deadline = None, [], time.time() + timeout
    while True:
        try:
            with urllib.request.urlopen(req, timeout=60) as r:
                doc = json.loads(r.read().decode("utf-8"))
        except urllib.error.HTTPError as e:
            if e.code in (502, 503, 504) and time.time() < deadline:
                time.sleep(1)
                continue
            raise TrinoError("Trino answered HTTP %d" % e.code)
        except urllib.error.URLError as e:
            raise TrinoError("cannot reach Trino at %s: %s" % (base, e.reason))
        if doc.get("error"):
            raise TrinoError(doc["error"].get("message", "query failed"))
        if doc.get("columns") and columns is None:
            columns = [c["name"] for c in doc["columns"]]
        rows.extend(doc.get("data") or [])
        nxt = doc.get("nextUri")
        if not nxt:
            return columns or [], rows
        if time.time() > deadline:
            raise TrinoError("query did not finish in %ds" % timeout)
        if not doc.get("data"):
            time.sleep(0.2)
        req = urllib.request.Request(nxt, method="GET", headers={"X-Trino-User": user})


def scalar(sql, **kw):
    return run(sql, **kw)[1][0][0]


def table(columns, rows):
    cells_ = [[str(c) for c in columns]] + [["" if v is None else str(v) for v in r] for r in rows]
    widths = [max(len(r[i]) for r in cells_) for i in range(len(columns))]
    return "\n".join("  ".join(c.ljust(w) for c, w in zip(r, widths)).rstrip() for r in cells_)


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    ap.add_argument("--campaign", required=True, type=int)
    ap.add_argument("--cell", type=int)
    ap.add_argument("--file", default=os.path.join(HERE, "queries.sql"))
    a = ap.parse_args(argv)
    todo = list(enumerate(cells(a.file)))
    todo = [(i, c) for i, c in todo if (a.cell == i if a.cell is not None else not c[0].startswith("setup"))]
    for i, (title, sql) in todo:
        print("-- cell %d: %s" % (i, title))
        columns, rows = run(sql.replace("${campaign_id}", str(a.campaign)))
        print(table(columns, rows))
        print()
    return 0


if __name__ == "__main__":
    try:
        sys.exit(main())
    except TrinoError as e:
        print("error: %s" % e, file=sys.stderr)
        sys.exit(1)
