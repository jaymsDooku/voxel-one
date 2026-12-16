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
    parser.add_argument("output", type=Path, help="new JSON Lines file")
    parser.add_argument("count", choices=["64","128","256"])
    parser.add_argument("--warm", type=int, default=10)
    parser.add_argument("--seconds", type=int, default=30)
    parser.add_argument("--desktop-hz", type=int, choices=[10,20], default=20)
    parser.add_argument("--stress", action="store_true", help="8-tick bursts with floor in edit chunks")
    args = parser.parse_args()
    os.environ["PLAZA_STRESS"] = "1" if args.stress else "0"
    report = ROOT / "target/surefire-reports/TEST-dev.jayms.net.DetailTrialTest.xml"
    properties = ET.parse(report).find("properties")
    classpath = properties.find("property[@name='java.class.path']").get("value")
    revision = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=ROOT, text=True).strip()
    dirty = bool(subprocess.check_output(["git", "status", "--porcelain"], cwd=ROOT))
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
    command = ["java", "-Xmx3g", f"-Dplaza.hz={args.desktop_hz}", f"-Dplaza.warm={args.warm}", f"-Dplaza.seconds={args.seconds}", "-cp", classpath, "dev.jayms.net.Plaza", args.count]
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
