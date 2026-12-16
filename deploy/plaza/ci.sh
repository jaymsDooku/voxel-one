#!/bin/bash
# Run inside the dedicated plaza-trial container. Never publish process logs.
set -euo pipefail
mkdir -p "$HOME" /tmp/clips
test "$(cat /sys/fs/cgroup/cpu.max)" = "400000 100000"
test "$(cat /sys/fs/cgroup/memory.max)" = 17179869184
test "$(cat /sys/fs/cgroup/pids.max)" = 4096
test "$(ulimit -n)" -ge 16384
test "$(ulimit -u)" -ge 4096
test -z "$(git status --porcelain)"
if ! mvn -B -ntp -pl distribution -am \
    -Dtest='DetailTrialTest,CrowdViewTest,PlazaFailureTest,TrialRelayTest,ChunkStreamTest,WorldOwnerTest,DurableStoreTest,SpatialIndexTest,Mixed*Test,MobileGatewayTest' \
    -Dsurefire.failIfNoSpecifiedTests=false clean test >/tmp/build.log 2>&1; then
    echo "::error::Build or focused tests failed"
    exit 1
fi

# Missing tests are tolerated in dependency modules. Require this regression here.
python3 - <<'PY'
from xml.etree import ElementTree
report = ElementTree.parse("target/surefire-reports/TEST-dev.jayms.net.ChunkStreamTest.xml")
case = report.find("testcase[@name='plazaKeepaliveObservesDelayedDecisionExactlyOnceWithoutDispatch']")
if case is None or case.find("skipped") is not None:
    raise SystemExit("::error::Delayed receipt regression test did not run")
PY

# Copy only complete JSON records emitted by the synthetic fixture.
retain_trace() {
    python3 - "$1" "$2" <<'PY'
import json
import sys
from pathlib import Path
source, target = map(Path,sys.argv[1:])
phases = {"source","run","admit","window","failedDrain","unresolved","measured","challenge","complete","failure"}
if source.exists():
    with target.open("x") as output:
        for line in source.read_text().splitlines():
            row = json.loads(line)
            if row["phase"] not in phases or not isinstance(row["data"],dict):
                raise ValueError("Unexpected record")
            print(json.dumps(row),file=output)
PY
}

failed=0
matrix() {
    local label=$1 warm=$2 seconds=$3
    shift 3
    local n trace
    for n in 256 128 64; do
        trace="$label-$n.jsonl"
        echo "Running $label with $n participants"
        unset PLAZA_CAPTURE
        if [[ $label == paced1 && $n == 256 ]]; then
            export PLAZA_CAPTURE=/tmp/clips
        fi
        if ! xvfb-run -a -s '-screen 0 1280x800x24 +extension GLX' \
            python3 deploy/plaza/run.py "/tmp/$trace" "$n" --warm "$warm" --seconds "$seconds" "$@" \
            >/tmp/trial.log 2>&1; then
            failed=1
            if grep -q "AssertionError: lost " /tmp/trial.log; then
                echo "::error::$label $n desktop disconnected"
            elif grep -q "unresolved receipts" /tmp/trial.log; then
                echo "::error::$label $n unresolved receipts"
            elif grep -q "state status" /tmp/trial.log; then
                echo "::error::$label $n HTTP state failed"
            else
                echo "::error::$label $n incomplete trial"
            fi
        fi
        retain_trace "/tmp/$trace" "/evidence/$trace"
        test -z "$(git status --porcelain)"
    done
    python3 deploy/plaza/verify.py /evidence/"$label"-*.jsonl || failed=1
}

if [[ ${EXTENDED:-false} == true ]]; then
    for repeat in 1 2 3; do matrix "paced$repeat" 600 300; done
else
    matrix paced1 20 60
fi
matrix stress 20 60 --stress
find /tmp/clips -type f -name '*.mp4' -size +0c -size -6000000c -exec cp {} /evidence/ \;
exit "$failed"
