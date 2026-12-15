# Code Health Index

Start with the [overview](reports/overview.md), [voxel-core](reports/voxel-core.md) or
[voxel-sandbox](reports/voxel-sandbox.md). Each report identifies the measured commit.
Use the rankings to choose code to read. A high score by itself is not a reason to split a method.

## Query the committed snapshot

From the repository root, run this with Python 3.10 or newer. It uses the standard library
and requires neither a Java build nor network access.

```sh
python3 code-health/health.py database
python3 - <<'PY'
import sqlite3
db = sqlite3.connect("code-health/code-health.db")
for row in db.execute("""
    SELECT class_name, method_name, cognitive_complexity, changes_90d, score
    FROM hotspots WHERE module = 'voxel-core' AND subsystem = 'graphics'
    ORDER BY score DESC, path, line LIMIT 10
"""):
    print(*row)
PY
```

[CSV tables](index/) and [milestone history](history/snapshots.csv) are versioned.
SQLite is a disposable local cache. [schema.sql](schema.sql) defines the tables and
two views. The `hotspots` view includes every measured method. Its CSV preview shows
the first 100. The `coupling` view counts distinct outgoing source-file edges.

## Measure and compare

Use a full Git checkout, JDK 17, Maven 3.9+ and Python 3.10+. Maven resolves PMD
and its dependencies on first use. The standalone [POM](pom.xml) stays outside the
game reactor. Analysis reads tracked production Java sources under the two modules'
`src/main/java` trees. Commit source edits first so the revision identifies the measured code.
Tests, resources, shaders and other modules are outside this snapshot.

```sh
# Preview the current commit without editing any tracked reports.
python3 code-health/health.py refresh --out code-health/target/current

# Measure an earlier commit with the same rules and compare module totals.
git worktree add --detach ../health-base HEAD~1
python3 code-health/health.py refresh --source ../health-base --out code-health/target/base
python3 code-health/health.py compare --base code-health/target/base --out code-health/target/current
git worktree remove ../health-base

# Refresh tracked reports at a milestone and review the changes before committing.
python3 code-health/health.py refresh
python3 -m unittest discover -s code-health/tests
```

A refresh replaces the detail tables and keeps one history row per revision and
subsystem. Refreshing the same revision replaces its rows. Resolve snapshot conflicts
by preserving historical rows and regenerating current details on the merged source.
When changing rules or PMD versions, measure both sides again before comparing trends.

[CI](../.github/workflows/code-health.yml) measures the proposed merge and base on
relevant pull requests. The job summary shows deltas. Pushes to master and manual
runs generate a fresh artifact. CI never writes to a branch. Metric increases are
advisory. Execution or test errors fail the job.

## Reading the numbers

- [Subsystem rules](subsystems.json) match paths below `dev/jayms/` without the
  `.java` suffix. First match wins, case matters and `*` can span directories.
  Unmatched sources appear under `unclassified`. Classifications are editable
  architectural conventions. For example, rendering lives in graphics while
  terrain generation and meshing live in terrain.
- Lines are physical source lines including comments and blanks. Class and method
  spans include both endpoints and may overlap. Module totals count each file once.
  Classes include interfaces, records, enums and nested or anonymous types.
- [PMD Java metrics](https://docs.pmd-code.org/latest/pmd_java_metrics_index.html)
  measure cyclomatic and cognitive complexity for explicit methods and ordinary
  constructors with bodies. Compact record constructors, initializers, implicit
  methods and separate lambda entries are excluded. Nesting counts enclosing
  conditionals (including ternaries), loops, switches and catches. Else-if counts
  as nested. P95 uses nearest rank. Earlier ad hoc decision counts use a different
  definition and should not be mixed into this history.
- [Configuration](config.json) flags each method once if cyclomatic complexity
  exceeds 20 or cognitive complexity exceeds 25. These are starting thresholds.
  Read the method and its callers, check aggregate complexity and preserve hot-path
  performance when acting on a finding.
- PMD CPD looks for matching Java token runs of at least 100 tokens across both
  modules. Duplicate lines count the union of participating line ranges per file.
  A zero means no matches at this threshold. Match group numbers are local to a run.
- Churn counts non-merge commits touching the current file path in the 90 days
  ending at the measured commit time. Renames start a new path. All methods in
  the file share that count. Hotspot score multiplies cognitive complexity by file
  churn. The separate cognitive ranking also surfaces complex but rarely changed code.
- Dependencies approximate source-level coupling from explicit imports and
  unambiguous type names in the same package or wildcard imports. This includes
  unused explicit imports and can miss fully qualified names and static references.
  The graph does not model calls, reflection or runtime dependencies.
