#!/bin/bash
# Supplemental visual check. Set ROOT to a checkout, OUT to a fresh directory.
# Use the auxiliary rooftop camera patch on the same replay source on both sides.
set -eu
jar="$ROOT/target/voxel-one-1.0-SNAPSHOT-client.jar"
mkdir -p "$OUT/overlay"
sed 's/sky.setFloat("uTime", (float) (System.nanoTime() \/ 1e9 % 10000));/sky.setFloat("uTime", 514.75f);/' \
 "$ROOT/voxel-core/src/main/java/dev/jayms/render/RenderPipeline.java" > "$OUT/overlay/RenderPipeline.java"
grep -q 'setFloat("uTime", 514.75f)' "$OUT/overlay/RenderPipeline.java"
javac -cp "$jar" -d "$OUT/overlay" "$OUT/overlay/RenderPipeline.java"
java -Xmx5g -Drevision="$(git -C "$ROOT" rev-parse HEAD)" -Dclouds=true -Dwidth=640 -Dheight=360 \
 -Dframes=100 -Dactions=3 -Dreference=true -cp "$OUT/overlay:$jar" "$HARNESS" "$OUT/capture"
