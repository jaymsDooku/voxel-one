# Density baselines

From the repository root with Git, JDK 17+ and Maven, run the reduced CI tests or select an experiment explicitly. Use a clean checkout so the recorded HEAD identifies the code under test. Allow 2 GiB of Java heap plus system memory for the packed run.

```sh
mvn -pl voxel-core -Dtest=DensityBenchmarkTest test
mvn -pl voxel-core -Dtest=DensityBenchmark#mesh -DargLine=-Xmx2g test
mvn -pl voxel-core -Dtest=DensityBenchmark#packed -DargLine=-Xmx2g test
```

Selecting `-Dtest=DensityBenchmark` runs both experiments. The CSVs in `voxel-core/target/` include revision, JVM, maximum heap bytes and seed. Timings are single observations, including possible JIT and GC costs. There are no timing gates.

## Isolated chunk geometry

`density-mesh.csv` measures one synchronous `MeshDataGenerator.generate` call per row. Construction, validation and readback are outside the timer. Each full block spans 16³ fine positions. The uniform solid uses 4,096 stone blocks. Adjacent checkerboards alternate stone and air at depth four, filling blocks along X then Y then Z in a 4 × 3 footprint. The additional material case fills eight adjacent blocks with six opaque materials selected per fine cell by Java Random seeded with 748291.

The original external probe at `3f113c82690cd28755fa4bfcb07e0d48ab2b3931` produced these results independently for both V3 and V6 on Linux x86-64. It had no material case or timings.

| Case | Occupied fine cells | Quads | Mesh bytes | Outcome |
| --- | ---: | ---: | ---: | --- |
| Solid | 16,777,216 | 6 | 1,296 | OK |
| Checker 1 | 2,048 | 12,288 | 2,654,208 | OK |
| Checker 8 | 16,384 | 98,304 | 21,233,664 | OK |
| Checker 13 | 26,624 | 159,744 | 34,504,704 | OK |
| Checker 14 | 28,672 | — | — | VERTEX_LIMIT |
| Checker 20 | 40,960 | — | — | VERTEX_LIMIT |

Quads use six indices each. Mesh bytes cover the vertex, index and optional surface array payloads. Scheduler fit compares this sum to the detailed scheduler's completion cap (currently 48 MiB). SCHEDULER_LIMIT means generation succeeded but the payload exceeds that cap. VERTEX_LIMIT and INDEX_LIMIT leave geometry and fit as literal `null` because generation stopped. Later versions may complete those rows. No scheduler, GPU upload, drawing, frame time or total memory usage is measured.

## Independent packed storage

`density-packed.csv` reports allocation and fill time together, then full verification time in reverse slab order. All slabs remain reachable through verification. Each contains 32³ bricks of 8³ slots, with two four-bit codes per byte. The generator uses seed 748291 and puts one air code per 16 slots. Histogram bins run from air (0) through material codes 1–15. Each preset uses the smallest whole number of slabs reaching its occupied target.

| Target | Slabs | Verified slots | Occupied | Payload bytes |
| --- | ---: | ---: | ---: | ---: |
| 10M | 1 | 16,777,216 | 15,728,640 | 8,388,608 |
| 100M | 7 | 117,440,512 | 110,100,480 | 58,720,256 |
| 1B | 64 | 1,073,741,824 | 1,006,632,960 | 536,870,912 |
| 2B | 128 | 2,147,483,648 | 2,013,265,920 | 1,073,741,824 |

The last row reproduces the historical standalone probe (4,194,304 bricks and 134,217,728 air slots). The 1 GiB covers raw packed bytes only. The experiment excludes JVM overhead, arbitrary attributes, indexes, edits, persistence, live world storage, simulation and rendering.
