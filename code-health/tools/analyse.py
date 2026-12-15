"""Turn PMD and Git facts into a portable, deterministic code health snapshot."""
import collections
import fnmatch
import json
import math
import os
from pathlib import Path
import subprocess

HOME = Path(__file__).resolve().parents[1]
CONFIG = json.loads((HOME / "config.json").read_text())
RULES = json.loads((HOME / "subsystems.json").read_text())
ROOTS = [f"{module}/src/main/java" for module in CONFIG["modules"]]


def git(root, *args):
    return subprocess.check_output(["git", "-C", root, *args], encoding="utf-8")


def subsystem(path):
    module = path.split("/")[0]
    name = path.removeprefix(f"{module}/src/main/java/dev/jayms/").removesuffix(".java")
    for group, patterns in RULES[module].items():
        if any(fnmatch.fnmatchcase(name, pattern) for pattern in patterns):
            return group
    return "unclassified"


def history(root, timestamp):
    """Follow current paths, counting non-merge commits once per file."""
    changes = collections.Counter()
    latest = {}
    cutoff = int(timestamp) - 90 * 86400
    # Full history includes merged branches whose net diff is empty. NUL separators
    # preserve Unicode paths regardless of the user's core.quotePath setting.
    log = git(root, "log", "--full-history", "--no-merges", "--no-renames", "--name-only",
              "-z", "--format=%H %ct", "HEAD", "--", *ROOTS)
    for entry in log.split("\0"):
        entry = entry.removeprefix("\n")
        if not entry:
            continue
        if not entry.startswith(tuple(ROOTS)):
            revision, when = entry.split()
        elif entry.endswith(".java"):
            latest.setdefault(entry, revision)
            if cutoff <= int(when) <= int(timestamp):
                changes[entry] += 1
    return changes, latest


def measure(root, paths):
    target = HOME / "target"
    target.mkdir(exist_ok=True)
    manifest = target / "sources"
    manifest.write_text("".join(p + "\n" for p in paths), encoding="utf-8")
    subprocess.run(["mvn.cmd" if os.name == "nt" else "mvn", "-q", "-B", "-f", HOME / "pmd.xml",
                    "org.apache.maven.plugins:maven-dependency-plugin:3.8.1:build-classpath",
                    "-Dmdep.outputFile=target/classpath"], check=True)
    cp = (target / "classpath").read_text().strip()
    subprocess.run(["javac", "-encoding", "UTF-8", "-cp", cp, "-d", target,
                    HOME / "tools/Measure.java"], check=True)
    output = subprocess.check_output(["java", "-Dfile.encoding=UTF-8", "-cp", str(target) + os.pathsep + cp,
                                      "Measure", root, manifest, str(CONFIG["cpd_tokens"])], encoding="utf-8")
    return [row.split("\t") for row in output.splitlines()]


def dependencies(packages, classes, imports, references):
    """File edges for explicit imports and uniquely matched source type names."""
    owners = {name: path for name, path, *_ in classes if "$" not in name}
    edges = set()
    for path, package in packages.items():
        scopes = {package}
        explicit = set()
        for name, wildcard in imports[path]:
            if wildcard:
                scopes.add(name)
            # Static member and nested type imports belong to the enclosing source file.
            while name and name not in owners:
                name = name.rpartition(".")[0]
            if name:
                explicit.add(name.rsplit(".", 1)[-1])
                edges.add((path, owners[name]))
        for ref in references[path] - explicit:
            candidates = {owners[f"{s}.{ref}"] for s in scopes if f"{s}.{ref}" in owners}
            if len(candidates) == 1:
                edges.add((path, candidates.pop()))
    return sorted((a, b) for a, b in edges if a != b)


def collect(root):
    if git(root, "rev-parse", "--is-shallow-repository").strip() == "true":
        raise ValueError("Full Git history required for churn. Run git fetch --unshallow.")
    revision, date, timestamp = git(root, "show", "-s", "--format=%H %cs %ct", "HEAD").split()
    paths = sorted(p for p in git(root, "ls-files", "-z", "--", *ROOTS).split("\0") if p.endswith(".java"))
    for directory in ROOTS:
        if not any(p.startswith(directory + "/") for p in paths):
            raise ValueError(f"No tracked Java sources in {directory}")
    if git(root, "status", "--porcelain", "--", *ROOTS):
        raise ValueError("Commit Java source changes before recording a revision.")
    changes, latest = history(root, timestamp)
    tables = collections.defaultdict(list)
    packages = {}
    duplicates = collections.defaultdict(set)
    imports = collections.defaultdict(list)
    references = collections.defaultdict(set)
    for kind, *row in measure(root, paths):
        if kind == "file":
            packages[row[0]] = row[1]
        elif kind == "import":
            imports[row[0]].append((row[1], row[2] == "true"))
        elif kind == "type":
            references[row[0]].add(row[1])
        elif kind == "class":
            path, name, first, last = row
            tables["classes"].append((name, path, int(first), int(last) - int(first) + 1))
        elif kind == "method":
            path, name, signature, first, last, cyclo, cognitive, nesting = row
            tables["methods"].append((name, signature, int(first), int(last) - int(first) + 1,
                                      int(cyclo), int(cognitive), int(nesting)))
        elif kind == "copy":
            group, path, first, last, tokens = row
            duplicates[path].update(range(int(first), int(last) + 1))
            tables["duplicates"].append((int(group), path, int(first), int(last), int(tokens)))
        else:
            raise ValueError(f"Unexpected analyser output {kind!r}")
    if set(packages) != set(paths):
        raise ValueError(f"PMD file mismatch: {set(paths) ^ set(packages)}")
    for path in paths:
        lines = len((root / path).read_bytes().splitlines())
        tables["files"].append((path, path.split("/")[0], subsystem(path), lines,
                                len(duplicates[path]), changes[path], latest.get(path, "")))
    tables["dependencies"] = dependencies(packages, tables["classes"], imports, references)
    tables["subsystems"] = aggregate(tables)
    return revision, date, tables


def aggregate(tables):
    groups = collections.defaultdict(list)
    keys = {}
    for path, module, group, lines, copied, *_ in tables["files"]:
        keys[path] = (module, group)
        groups[keys[path]].append((lines, copied))
    owners = {name: keys[path] for name, path, *_ in tables["classes"]}
    counts = collections.Counter(owners.values())
    methods = collections.defaultdict(list)
    for name, _, _, _, cyclo, cog, _ in tables["methods"]:
        methods[owners[name]].append((cyclo, cog))
    rows = []
    for key, files in sorted(groups.items()):
        values = methods[key]
        scores = sorted(c for c, _ in values) or [0]
        high = sum(c > CONFIG["high_cyclomatic"] or g > CONFIG["high_cognitive"] for c, g in values)
        rows.append((*key, len(files), sum(n for n, _ in files), counts[key], len(values),
                     round(sum(scores) / len(scores), 2), scores[math.ceil(.95 * len(scores)) - 1],
                     scores[-1], sum(g for _, g in values), high, sum(n for _, n in files)))
    return rows
