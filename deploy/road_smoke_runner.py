"""Run road regression scenarios on the assigned X11 display and collect their evidence."""
import argparse
import os
from pathlib import Path
import re
import shutil
import subprocess


def compile_harness(root, classes, classpath, harness):
    source = root / "deploy" / f"{harness}.java"
    if harness == "AviationSmoke":
        # The archived driver uses the airport menu layout from before the extra tool row.
        text = source.read_text().replace("(height()-340)/12", "(height()-340)/13")
        text = text.replace("tool==row-1", "tool==row-2")
        text = re.sub(r"airportMenu\((9|10|11)\)",
                      lambda m: f"airportMenu({int(m.group(1)) + 1})", text)
        source = classes / source.name
        source.write_text(text)
    sources = [source]
    if harness == "LongRoadWorkflowSmoke":
        sources.append(root / "deploy/RoadWorkflowSmoke.java")
    subprocess.run(["javac", "-cp", classpath, "-d", str(classes), *map(str, sources)], check=True)


def collect_evidence(runtime, home, evidence, prefix):
    shutil.copyfile(runtime / "results.json", evidence / f"{prefix}-playtest.json")
    for image in runtime.glob("*.png"):
        if image.name == "initial-state.png":
            continue
        label = image.stem
        for marker in ("road-workflow-", "road-mixed-", "shipping-", "airport-"):
            label = label.replace(marker, "")
        shutil.copyfile(image, evidence / f"{prefix}-{label}.png")
    clips = sorted((home / ".voxel-one/recordings").glob("*.mp4"))
    if not clips:
        raise SystemExit("F10 clip missing")
    clip = clips[-1]
    if not 0 < clip.stat().st_size <= 6_000_000:
        raise SystemExit("F10 clip outside 6 MB limit")
    shutil.copyfile(clip, evidence / f"{prefix}-playtest.mp4")


def run_road_smoke(workflow, road_harness):
    harnesses = {"road": road_harness, "mixed": "MixedRoadWorkflowSmoke",
                 "shipping": "ShippingSmoke", "airport": "AviationSmoke"}
    parser = argparse.ArgumentParser()
    parser.add_argument("--display", required=True)
    parser.add_argument("--scenario", required=True, choices=harnesses)
    args = parser.parse_args()
    if args.display != os.environ.get("DISPLAY"):
        raise SystemExit("Use inherited assigned role DISPLAY")

    root = Path(__file__).resolve().parents[1]
    os.chdir(root)
    prefix = f"{workflow}-{args.scenario}"
    target = root / "target"
    runtime = target / f"{prefix}-runtime"
    home = target / f"{prefix}-home"
    classes = target / f"{prefix}-classes"
    tmp = target / "tmp"
    for directory in (runtime, home):
        shutil.rmtree(directory, ignore_errors=True)
    for directory in (runtime, home, classes, tmp):
        directory.mkdir(parents=True, exist_ok=True)

    jars = [p for p in Path("/tmp/voxel-m2").rglob("*.jar") if "natives-windows" not in p.name]
    classpath = os.pathsep.join(map(str, [target / "classes", classes, *jars]))
    harness = harnesses[args.scenario]
    compile_harness(root, classes, classpath, harness)
    command = ["java", "-Xmx512m", f"-Djava.io.tmpdir={tmp}", f"-Duser.home={home}",
               "-cp", classpath, harness, str(runtime)]
    if args.scenario == "mixed":
        command.append("--mixed-only")

    env = dict(os.environ, LIBGL_ALWAYS_SOFTWARE="1", MESA_SHADER_CACHE_DISABLE="true",
               TMPDIR=str(tmp), XDG_CACHE_HOME=str(home / "cache"))
    env.pop("WAYLAND_DISPLAY", None)
    with (runtime / "private-runtime.txt").open("w") as log:
        result = subprocess.run(command, env=env, stdout=log, stderr=log, timeout=600)
    print(args.scenario, "native exit:", result.returncode)
    if result.returncode:
        failure = runtime / "failure.txt"
        if failure.exists():
            print(failure.read_text())
        raise SystemExit(result.returncode)
    collect_evidence(runtime, home, root / "dashboard/evidence", prefix)
    print("PASS:", args.scenario, "assertions and fresh F10 media saved")
