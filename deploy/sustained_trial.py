"""Launch the opt-in pinned loopback trial from the Maven test classpath."""
import argparse
import json
from pathlib import Path
import subprocess
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("mode", choices=["pilot", "full"])
    parser.add_argument("output", type=Path, help="new JSON Lines file")
    args = parser.parse_args()
    report = ROOT / "target/surefire-reports/TEST-dev.jayms.net.SustainedTrialTest.xml"
    properties = ET.parse(report).find("properties")
    classpath = properties.find("property[@name='java.class.path']").get("value")
    revision = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=ROOT, text=True).strip()
    dirty = bool(subprocess.check_output(["git", "status", "--porcelain"], cwd=ROOT))
    if dirty and args.mode == "full":
        parser.error("commit the tested revision before running the full trial")
    command = ["java", "-Xmx1g", "-cp", classpath, "dev.jayms.net.SustainedTrial", args.mode]
    with args.output.open("x") as output:
        print(json.dumps({"phase": "source", "data": {"revision": revision, "dirty": dirty}}),
              file=output, flush=True)
        with subprocess.Popen(command, cwd=ROOT, stdout=output) as process:
            print(f"Generator PID {process.pid}", flush=True)
            try:
                code = process.wait(timeout=360 if args.mode == "pilot" else 8400)
            except BaseException:
                process.kill()
                raise
    if code:
        raise SystemExit(code)


if __name__ == "__main__":
    main()
