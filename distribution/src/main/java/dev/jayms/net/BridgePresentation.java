package dev.jayms.net;

import dev.jayms.net.BridgeWire.*;
import java.util.HashSet;
import java.util.Set;

/** Game-thread presentation only. No voxel writes and no guesses about whether a load succeeds. */
final class BridgePresentation {
    private static final double HZ=120, HORIZON=.1, MAX_ERROR=.5;
    private Snapshot latest;
    private final Set<Long> pending = new HashSet<>();
    private long localBody, arrived, lastTick=-1;
    private float from;
    private double duration, velocity;

    boolean requested(long sequence) {
        return pending.size() < BridgeJournal.MAX_RECEIPTS && pending.add(sequence);
    }
    Snapshot authoritative() { return latest; }

    void clear() {
        pending.clear();
        clearBody();
    }

    private void clearBody() {
        latest=null;
        localBody=0;
        velocity=duration=0;
    }

    void accept(Message message, long now) {
        if (message instanceof Result receipt) {
            // A refusal releases only its request. Another request may already own the visible deck.
            if (pending.remove(receipt.sequence()) && receipt.accepted()) localBody=receipt.body();
            return;
        }
        if (message.tick()<lastTick) return;
        if (message instanceof Remove removal) {
            if (latest!=null && removal.body()==latest.deck().lastId()) {
                lastTick=removal.tick();
                clearBody();
            }
            return;
        }
        if (message instanceof Snapshot baseline) {
            latest=baseline;
            lastTick=baseline.tick();
            if (localBody!=baseline.deck().lastId()) localBody=0;
            arrived=now;
            from=baseline.displacement();
            duration=velocity=0;
            return;
        }
        if (!(message instanceof Delta delta) || latest==null || delta.body()!=latest.deck().lastId()
                || delta.tick()<=lastTick) return;
        double dt=(delta.tick()-lastTick)/HZ;
        if (delta.body()==localBody) {
            from=display(now).displacement();
            duration=.06;
        } else {
            from=latest.displacement();
            duration=Math.min(HORIZON,dt);
        }
        // Estimate endpoint speed from the average speed and the server's -24 m/s² gravity.
        velocity=(delta.displacement()-latest.displacement())/dt - 12*dt;
        latest=new Snapshot(delta.tick(),latest.deck(),delta.displacement());
        lastTick=delta.tick();
        arrived=now;
    }

    Snapshot display(long now) {
        if (latest==null) return null;
        double elapsed=Math.max(0,now-arrived)*1e-9;
        double exact=latest.displacement();
        double pose=exact;
        if (latest.deck().lastId()==localBody) {
            // Limit both lead and reconciliation. Silence (including a blocked
            // shaft) returns the view to the last confirmed pose within 200 ms.
            double lead=Math.min(HORIZON,elapsed);
            double weight=Math.max(0, Math.min(1,2-elapsed/HORIZON));
            pose+=Math.max(-MAX_ERROR,velocity*lead-12*lead*lead)*weight;
            if (elapsed<duration) pose+=(from-exact)*(1-elapsed/duration);
            pose=Math.max(exact-MAX_ERROR,Math.min(exact+MAX_ERROR,pose));
        } else if (elapsed<duration) {
            pose+=(from-exact)*(1-elapsed/duration);
        }
        float dy=(float)Math.max(-latest.deck().fall(),Math.min(0,pose));
        return new Snapshot(latest.tick(),latest.deck(),dy);
    }
}
