#!/usr/bin/env python3
"""Pull a campaign's responses into a local SQLite table: a runnable stand-in for a warehouse loader.

    API_TOKEN=... python3 load.py --base http://localhost:8080 --campaign 12 --db responses.db
    python3 load.py --file part.jsonl --db responses.db          # from a saved export, no server needed

What it shows (docs/EXPORT.md "Warehouse loop"):
  * paging with the X-Next-Cursor header (the cursor is kept in the database, so a re-run only asks for new rows);
  * UPSERT by submission_id: with "allow edits" on, an edited submission comes back after the cursor
    (its rows get new ids), and must replace the old row, not be inserted twice;
  * the row is the wide JSON line as it is (answers by machine name, respondent pseudonym "r-<id>", attr_* columns
    when the campaign carries recipient attributes). There is never an email or a name in it.
Standard library only (urllib, sqlite3, json, argparse).
"""
import argparse
import json
import os
import sqlite3
import urllib.request


def connect(path):
    db = sqlite3.connect(path)
    db.execute("""CREATE TABLE IF NOT EXISTS responses (
        campaign_id INTEGER NOT NULL, submission_id TEXT NOT NULL, submitted_at TEXT, respondent TEXT, edited_at TEXT,
        data TEXT NOT NULL, PRIMARY KEY (campaign_id, submission_id))""")
    db.execute("CREATE TABLE IF NOT EXISTS cursors (campaign_id INTEGER PRIMARY KEY, after INTEGER NOT NULL)")
    return db


def upsert(db, row):
    db.execute(
        """INSERT INTO responses (campaign_id, submission_id, submitted_at, respondent, edited_at, data)
           VALUES (?, ?, ?, ?, ?, ?)
           ON CONFLICT (campaign_id, submission_id) DO UPDATE SET
             submitted_at = excluded.submitted_at, respondent = excluded.respondent,
             edited_at = excluded.edited_at, data = excluded.data""",
        (row["campaign_id"], row["submission_id"], row.get("submitted_at"), row.get("respondent"),
         row.get("edited_at"), json.dumps(row, sort_keys=True)))


def load_lines(db, text):
    n = 0
    for line in text.splitlines():
        if line.strip():
            upsert(db, json.loads(line))
            n += 1
    return n


def pull(db, base, campaign, token, limit=1000):
    """Pages through the export from the stored cursor; returns the number of rows read."""
    row = db.execute("SELECT after FROM cursors WHERE campaign_id = ?", (campaign,)).fetchone()
    after = row[0] if row else 0
    total = 0
    while True:
        url = f"{base}/api/campaigns/{campaign}/export?format=jsonl&limit={limit}&after={after}"
        req = urllib.request.Request(url, headers={"Authorization": f"Bearer {token}"})
        with urllib.request.urlopen(req) as resp:
            body = resp.read().decode("utf-8")
            nxt = resp.headers.get("X-Next-Cursor", "")
        total += load_lines(db, body)
        if nxt:
            after = int(nxt)
            db.execute("INSERT INTO cursors (campaign_id, after) VALUES (?, ?) "
                       "ON CONFLICT (campaign_id) DO UPDATE SET after = excluded.after", (campaign, after))
            db.commit()
        else:
            break
    db.commit()
    return total


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--db", default="responses.db")
    ap.add_argument("--file", help="load a saved JSON Lines export instead of calling the server")
    ap.add_argument("--base", default=os.environ.get("BASE", "http://localhost:8080"))
    ap.add_argument("--campaign", type=int)
    ap.add_argument("--token", default=os.environ.get("API_TOKEN", ""))
    args = ap.parse_args()
    db = connect(args.db)
    if args.file:
        with open(args.file, encoding="utf-8") as f:
            n = load_lines(db, f.read())
        db.commit()
    else:
        if not args.campaign or not args.token:
            ap.error("--campaign and API_TOKEN (or --token) are needed to pull from a server")
        n = pull(db, args.base.rstrip("/"), args.campaign, args.token)
    total = db.execute("SELECT COUNT(*) FROM responses").fetchone()[0]
    print(f"read {n} rows, table now holds {total}")


if __name__ == "__main__":
    main()
