package dev.jayms.net;

import java.lang.management.ManagementFactory;
import java.nio.file.Path;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordingFile;

import static java.lang.System.nanoTime;

/** One owner callback per four executed stripes. Queue and flush maxima
 * are per-frame and can overlap across writers. */
final class CeilingProfile implements MultiplayerServer.Streams {
    public boolean regionTrial() { return true; }

    private final LongAccumulator queue = new LongAccumulator(Long::max,0);
    private final LongAccumulator write = new LongAccumulator(Long::max,0);
    private final LongAdder frames = new LongAdder();
    private List<List<Long>> rows = new ArrayList<>();
    private long last, cpu;

    public void delivered(int id,long queued,long started,long flushed,boolean lastFrame) {
        frames.increment();
        queue.accumulate(started-queued);
        write.accumulate(flushed-started);
    }

    public synchronized void crowd(WorldOwner.Window w,CrowdWork.Sample s) {
        long now = nanoTime();
        long used = ManagementFactory.getThreadMXBean().getCurrentThreadCpuTime();
        if (last != 0) rows.add(List.of(now-last, used-cpu, w.busy(), w.late(), w.skipped(),
                (long)w.depth(),w.age(),s.refreshNanos(),s.probed(),s.ranked(),
                s.pickupNanos(),s.collisionNanos(),s.planNanos()));
        cpu = used;
        last = now;
    }

    synchronized Map<String,Object> take() {
        var previous = rows;
        rows = new ArrayList<>();
        return Map.of("windows", previous, "frames", frames.sumThenReset(),
                "queueNs", queue.getThenReset(), "writeNs", write.getThenReset());
    }

    static Recording start() {
        var recording = new Recording();
        recording.enable("jdk.ExecutionSample").withPeriod(Duration.ofMillis(10)).withStackTrace();
        recording.start();
        return recording;
    }

    // Aggregate only application frame names, never publish the recording.
    static Map<String,Integer> samples(Recording recording,Instant begin) throws Exception {
        var file = Path.of("private.jfr");
        recording.stop();
        recording.dump(file);
        var counts = new TreeMap<String,Integer>();
        try (var reader = new RecordingFile(file)) {
            while (reader.hasMoreEvents()) {
                var event = reader.readEvent();
                if (event.getStartTime().isBefore(begin) || !event.getEventType().getName().equals("jdk.ExecutionSample")
                        || event.getStackTrace()==null) continue;
                String role = switch (event.getThread("sampledThread").getJavaName()) {
                    case "world-owner" -> "owner";
                    case "ciphertext relay" -> "relay";
                    case "voxel-network-reader","voxel-network-writer" -> "client";
                    case "main" -> "generator";
                    default -> "other";
                };
                String site = "runtime";
                for (var frame:event.getStackTrace().getFrames()) {
                    var method = frame.getMethod();
                    if (method==null || !method.getType().getName().startsWith("dev.jayms.")) continue;
                    String type = method.getType().getName().split("/")[0];
                    site = type.substring(type.lastIndexOf('.')+1)+"."+method.getName();
                    if (role.equals("other") && type.contains("MultiplayerServer")) role="serverIO";
                    break;
                }
                counts.merge(role+"."+site,1,Integer::sum);
            }
        }
        return counts;
    }
}
