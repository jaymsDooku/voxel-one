package dev.jayms;

import java.util.concurrent.*;

/** Payload reservations for the single terrain worker and its completed results.
 * A cancelled Future can report done while its callable still owns scratch. */
final class TerrainBuildQueue {
    static final long MIB=1L<<20, RESULT=4*MIB;
    // Doubling the mesh arrays (including optional layer bytes) needs <2 results, plus one old array during growth.
    // A partial cell can simultaneously own a 32,768-quad writer and its final copy.
    static final long WORKER=3*RESULT+10*MIB;
    static final long UPLOAD=256*1024, COVER=128*1024;
    static final long LIMIT=DistantTerrainRenderer.MAX_PENDING*RESULT+WORKER+UPLOAD+COVER;

    record Usage(long ready,long reserved,long scratch,long peak,long maxQueueNanos,long maxBuildNanos) {}
    private int slots;
    private long ready,reserved,scratch,peak,maxQueue,maxBuild;

    synchronized Usage usage() { return new Usage(ready,reserved,scratch,peak,maxQueue,maxBuild); }

    private void peak() { peak=Math.max(peak,ready+reserved+scratch); }

    synchronized Job reserve(long stamp,Callable<DistantTerrainMesher.Prepared> build) {
        if (slots>=DistantTerrainRenderer.MAX_PENDING) return null;
        slots++;
        reserved+=RESULT;
        peak();
        return new Job(stamp,build);
    }

    final class Job extends FutureTask<DistantTerrainMesher.Prepared> {
        final long stamp,queued=System.nanoTime();
        volatile long finished;
        private boolean running,released;
        private long bytes;

        Job(long stamp,Callable<DistantTerrainMesher.Prepared> build) {
            super(build);
            this.stamp=stamp;
        }

        @Override public void run() {
            long start=System.nanoTime();
            synchronized (TerrainBuildQueue.this) {
                if (released) return;
                running=true;
                scratch+=WORKER;
                peak();
                maxQueue=Math.max(maxQueue,start-queued);
            }
            try {
                super.run();
            } finally {
                synchronized (TerrainBuildQueue.this) {
                    running=false;
                    scratch-=WORKER;
                    maxBuild=Math.max(maxBuild,System.nanoTime()-start);
                    if (isCancelled()) release();
                }
            }
        }

        @Override protected void set(DistantTerrainMesher.Prepared result) {
            synchronized (TerrainBuildQueue.this) {
                if (isCancelled()) return;
                bytes=DetailedMeshScheduler.bytes(result.data());
                reserved-=bytes;
                ready+=bytes;
                finished=System.nanoTime();
                super.set(result);
            }
        }

        void discard() {
            synchronized (TerrainBuildQueue.this) {
                cancel(true);
                if (!running || !isCancelled()) release();
            }
        }

        private void release() {
            if (released) return;
            released=true;
            slots--;
            ready-=bytes;
            reserved-=RESULT-bytes;
        }
    }
}
