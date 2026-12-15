CREATE TABLE files (
    path TEXT PRIMARY KEY, module TEXT, subsystem TEXT, lines INTEGER,
    duplicate_lines INTEGER, changes_90d INTEGER, last_commit TEXT
);
CREATE TABLE classes (
    class_name TEXT PRIMARY KEY, path TEXT REFERENCES files, line INTEGER, lines INTEGER
);
CREATE TABLE methods (
    class_name TEXT REFERENCES classes, method_name TEXT, line INTEGER, lines INTEGER,
    cyclomatic INTEGER, cognitive_complexity INTEGER, nesting INTEGER,
    PRIMARY KEY (class_name, method_name, line)
);
CREATE TABLE dependencies (
    path TEXT REFERENCES files, target TEXT REFERENCES files, PRIMARY KEY (path, target)
);
CREATE TABLE duplicates (
    group_id INTEGER, path TEXT REFERENCES files, start_line INTEGER, end_line INTEGER, tokens INTEGER
);
CREATE TABLE subsystems (
    module TEXT, subsystem TEXT, files INTEGER, lines INTEGER, classes INTEGER, methods INTEGER,
    avg_cyclomatic REAL, p95_cyclomatic INTEGER, max_cyclomatic INTEGER,
    total_cognitive INTEGER, high_complexity INTEGER, duplicate_lines INTEGER,
    PRIMARY KEY (module, subsystem)
);
CREATE TABLE snapshots (
    revision TEXT, date TEXT, module TEXT, subsystem TEXT, lines INTEGER, methods INTEGER,
    max_cyclomatic INTEGER, total_cognitive INTEGER, high_complexity INTEGER,
    duplicate_lines INTEGER, PRIMARY KEY (revision, module, subsystem)
);
CREATE VIEW hotspots AS
    SELECT module, subsystem, class_name, method_name, m.line, m.lines, cyclomatic,
           cognitive_complexity, nesting, changes_90d, cognitive_complexity * changes_90d AS score, path
    FROM methods m JOIN classes USING(class_name) JOIN files USING(path);
CREATE VIEW coupling AS
    SELECT f.path, f.module, f.subsystem, count(d.target) AS fan_out
    FROM files f LEFT JOIN dependencies d ON d.path = f.path GROUP BY f.path;
