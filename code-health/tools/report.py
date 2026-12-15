"""Human-readable reports and advisory PR comparisons."""
import sqlite3
from contextlib import closing

from analyse import CONFIG
from database import RANKING, csv_path, write

FIELDS = "files, lines, classes, methods, max_cyclomatic, total_cognitive, high_complexity, duplicate_lines"


def totals(db):
    rows = db.execute("SELECT module, " + FIELDS + " FROM subsystems")
    result = {}
    for module, *values in rows:
        current = result.setdefault(module, [0] * len(values))
        for i, value in enumerate(values):
            current[i] = max(current[i], value) if i == 4 else current[i] + value
    return result


def summary(db, revision):
    heading = ["# Code Health Index", "", f"Production Java at `{revision}`.", "",
               "| Module | Files | Lines | Classes | Methods | Peak cyclomatic | Total cognitive | High | Duplicate lines |",
               "|---|---:|---:|---:|---:|---:|---:|---:|---:|"]
    for module, values in sorted(totals(db).items()):
        heading.append(f"| [{module}]({module}.md) | " + " | ".join(map(str, values)) + " |")
    return heading + ["", "High counts methods that exceed either advisory threshold. "
                      "See [definitions and limitations](../README.md) and [history](../history/snapshots.csv).", ""]


def module_report(db, module, revision):
    lines = [f"# {module} code health", "", f"Production Java at `{revision}`.", "",
             "| Subsystem | Files | Lines | Classes | Methods | Mean cyclomatic | P95 | Peak | Cognitive sum | High | Duplicate lines |",
             "|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|"]
    for row in db.execute("SELECT * FROM subsystems WHERE module=? ORDER BY subsystem", (module,)):
        lines.append("| " + " | ".join(map(str, row[1:])) + " |")
    for title, order in [("Frequently changed files with complex methods", "score"),
                         ("Highest cognitive complexity", "cognitive_complexity")]:
        lines += ["", "## " + title, "",
                  "| Method | Subsystem | Cyclomatic | Cognitive | File changes in 90 days |",
                  "|---|---|---:|---:|---:|"]
        query = f"""SELECT class_name, method_name, path, line, subsystem, cyclomatic,
                           cognitive_complexity, changes_90d FROM hotspots WHERE module=?
                    ORDER BY {order} DESC, cognitive_complexity DESC, path, line, method_name LIMIT ?"""
        for name, method, path, line, group, cyclo, cog, churn in db.execute(query, (module, CONFIG["report_limit"])):
            label = name.split(".")[-1] + "." + method.split("(")[0]
            lines.append(f"| [`{label}`](../../{path}#L{line}) | {group} | {cyclo} | {cog} | {churn} |")
    return lines + ["", "Ranked by cognitive complexity × file changes, then by cognitive complexity alone. "
                    "See [metric definitions](../README.md).", ""]


def reports(out, revision):
    dest = out / "reports"
    dest.mkdir(exist_ok=True)
    with closing(sqlite3.connect(out / "code-health.db")) as db:
        top = db.execute(RANKING + " LIMIT 100")
        write(csv_path(out, "hotspots"), [c[0] for c in top.description], top)
        pages = {"overview": summary(db, revision)}
        for module in CONFIG["modules"]:
            pages[module] = module_report(db, module, revision)
        for page, lines in pages.items():
            (dest / (page + ".md")).write_text("\n".join(lines), encoding="utf-8", newline="\n")


def compare(base, head):
    with closing(sqlite3.connect(base / "code-health.db")) as old, closing(sqlite3.connect(head / "code-health.db")) as new:
        before, after = totals(old), totals(new)
        print("## Code health changes (advisory)\n")
        print("| Module | Files | Lines | Classes | Methods | Peak cyclomatic | Total cognitive | High | Duplicate lines |")
        print("|---|---:|---:|---:|---:|---:|---:|---:|---:|")
        for module in CONFIG["modules"]:
            cells = [f"{b} ({b-a:+})" for a, b in zip(before[module], after[module])]
            print("| " + module + " | " + " | ".join(cells) + " |")
        print("\nValues show the proposed result and change from the PR base. "
              "High counts methods exceeding either complexity threshold. See the artifact for hotspots.")
