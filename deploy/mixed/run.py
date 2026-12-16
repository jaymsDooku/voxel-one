"""Launch the opt-in pinned loopback trial from the Maven test classpath."""
import argparse
import json
import os
import platform
import resource
from pathlib import Path
import subprocess
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[2]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("mode", choices=["pilot", "full"])
    parser.add_argument("output", type=Path, help="new JSON Lines file")
    parser.add_argument("game", choices=["sandbox","city"])
    parser.add_argument("count", choices=["128","256"])
    args = parser.parse_args()
    if args.game == "sandbox" and args.count != "256":
        parser.error("Sandbox requires 256")
    if args.mode == "full":
        subprocess.run([os.environ.get("MVN", "mvn"), "-pl", "distribution", "-am",
                        "-Dtest=DetailTrialTest,Mixed*Test", "-Dsurefire.failIfNoSpecifiedTests=false",
                        "clean", "test"], cwd=ROOT, check=True)
    report = ROOT / "target/surefire-reports/TEST-dev.jayms.net.DetailTrialTest.xml"
    properties = ET.parse(report).find("properties")
    classpath = properties.find("property[@name='java.class.path']").get("value")
    revision = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=ROOT, text=True).strip()
    dirty = bool(subprocess.check_output(["git", "status", "--porcelain"], cwd=ROOT))
    if dirty and args.mode == "full":
        parser.error("commit the tested revision before running the full trial")
    hardware = {
        "cpu": next(s.split(":",1)[1].strip() for s in Path("/proc/cpuinfo").read_text().splitlines()
                    if s.startswith("model name")),
        "cpuQuota": Path("/sys/fs/cgroup/cpu.max").read_text().strip(),
        "memory": Path("/sys/fs/cgroup/memory.max").read_text().strip(),
        "files": resource.getrlimit(resource.RLIMIT_NOFILE)[0],
        "kernel": platform.release(), "network": "loopback", "storage":
            subprocess.check_output(["stat", "-f", "-c", "%T", "/tmp"], text=True).strip(),
        "heapPerJvm": "3g"
    }
    command = ["java", "-Xmx3g", "-cp", classpath, "dev.jayms.net.MixedTrial", args.mode, args.game, args.count]
    with args.output.open("x") as output:
        print(json.dumps({"phase": "source", "data": {"revision": revision, "dirty": dirty, "hardware": hardware}}),
              file=output, flush=True)
        with subprocess.Popen(command, cwd=ROOT, stdout=output) as process:
            print(f"Generator PID {process.pid}", flush=True)
            try:
                code = process.wait()
            except BaseException:
                process.kill()
                raise
    if code:
        raise SystemExit(code)


if __name__ == "__main__":
    main()
