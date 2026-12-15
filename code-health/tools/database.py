"""Serialize measured rows as Git-friendly CSV and rebuild the local SQL cache."""
import csv
from pathlib import Path
import sqlite3
import tempfile

HOME = Path(__file__).resolve().parents[1]
TABLES = ("files", "classes", "methods", "dependencies", "duplicates", "subsystems", "snapshots")
RANKING = "SELECT * FROM hotspots ORDER BY score DESC, cognitive_complexity DESC, path, line, method_name"


def csv_path(out, table):
    return out / ("history" if table == "snapshots" else "index") / (table + ".csv")


def write(path, columns, rows):
    path.parent.mkdir(parents=True, exist_ok=True)
    with path.open("w", encoding="utf-8", newline="") as stream:
        writer = csv.writer(stream, lineterminator="\n")
        writer.writerow(columns)
        writer.writerows(rows)


def read(path):
    with path.open(encoding="utf-8", newline="") as stream:
        reader = csv.reader(stream)
        return next(reader), list(reader)


def columns(db, table):
    return [row[1] for row in db.execute(f"PRAGMA table_info({table})")]


def snapshot(out, revision, date, tables):
    path = csv_path(out, "snapshots")
    previous = read(path)[1] if path.exists() else []
    rows = [r for r in previous if r[0] != revision]
    for module, group, _, lines, _, methods, _, _, peak, cognitive, high, copied in tables["subsystems"]:
        rows.append((revision, date, module, group, lines, methods, peak, cognitive, high, copied))
    tables["snapshots"] = rows
    with sqlite3.connect(":memory:") as db:
        db.executescript((HOME / "schema.sql").read_text())
        for table in TABLES:
            rows = tables[table]
            if table != "snapshots":
                rows = sorted(rows)
            write(csv_path(out, table), columns(db, table), rows)


def rebuild(out):
    """Only replace a working cache after all tables and foreign keys validate."""
    out.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=out) as tmp:
        path = Path(tmp) / "index.db"
        db = sqlite3.connect(path)
        try:
            db.execute("PRAGMA foreign_keys = ON")
            db.executescript((HOME / "schema.sql").read_text())
            for table in TABLES:
                header, rows = read(csv_path(out, table))
                if header != columns(db, table):
                    raise ValueError(f"Wrong columns in {table}")
                params = ",".join("?" for _ in header)
                db.executemany(f"INSERT INTO {table} VALUES ({params})", rows)
            db.commit()
        finally:
            db.close()
        path.replace(out / "code-health.db")
