package dev.jayms.net;

import dev.jayms.net.Protocol.Pose;
import dev.jayms.net.MovementWire.*;
import java.util.LinkedHashMap;
import static dev.jayms.net.MovementWire.Reason.*;

/** One life, touched only by WorldOwner. Times are monotonic server nanoseconds. */
final class MovementAuthority {
    interface Solid {
        boolean intersects(float x, float y, float z, float x1, float y1, float z1);
    }
    private record Sample(Pose pose, long at, int mount) {}
    private final LinkedHashMap<Long,Sample> history = new LinkedHashMap<>();
    private final Solid solid;
    final long generation;
    private long high, last, airborne, descentAt;
    private double travel = .15, vertical = .15;
    private float launch, peak, descentFrom;
    private boolean descending, jumped, inAir, corrected;
    private double firstInterval;

    MovementAuthority(long generation, long now, Solid solid) {
        this.generation = generation;
        this.solid = solid;
        last = now;
    }

    Reason validate(Header h, Pose from, Pose target, boolean move, int mount, long now) {
        return validate(h,from,target,move,mount,now,true);
    }

    Reason validate(Header h, Pose from, Pose target, boolean move, int mount, long now, boolean valid) {
        var result = check(h,from,target,move,mount,now,valid);
        if (result != ACCEPT && inAir) corrected = true;
        return result;
    }

    private Reason check(Header h, Pose from, Pose target, boolean move, int mount, long now, boolean valid) {
        if (generation != h.generation() || h.command() <= high) return STALE;
        high = h.command();
        if (!valid) return INVALID;
        if (h.mount() != mount) return MOUNT;
        if (target == null) return h.sample() == 0 ? ACCEPT : SAMPLE;
        if (h.sample() != high) {
            Sample prior = history.get(h.sample());
            return !move && prior != null && prior.mount == mount && prior.pose.equals(target)
                    && now - prior.at <= 2_000_000_000L ? ACCEPT : SAMPLE;
        }
        if (mount != 0 && target.flying()) return MOUNT;
        Reason result = motion(from, target, mount != 0, now);
        if (result == ACCEPT) {
            history.put(high, new Sample(target, now, mount));
            if (history.size() > 64) history.remove(history.keySet().iterator().next());
        }
        return result;
    }

    void changeSeat(boolean mounted) {
        history.clear();
        if (mounted) {
            inAir = corrected = false; // Mounting requires a supported horse.
        } else if (inAir) {
            launch -= .75f;
            descentFrom -= .75f;
            peak -= .75f;
            corrected = true; // Dismount resets predicted velocity, but not the fall.
        }
    }

    private Reason motion(Pose a, Pose b, boolean riding, long now) {
        // Charge time, not metres. Changing mode cannot refill either token bucket.
        double elapsed = Math.max(0, (now - last) * 1e-9);
        double available = Math.min(.5, travel + elapsed);
        double lift = Math.min(.5, vertical + elapsed);
        double horizontal = Math.hypot(b.x()-a.x(), b.z()-a.z());
        float dy = b.y()-a.y();
        double cost = b.flying() ? Math.hypot(horizontal,dy)/14 : horizontal/(riding ? 12 : 8);
        if (cost > available || dy < -30*lift) return SPEED;

        float seat = riding ? .75f : 0, rise = riding ? 1.001f : .601f;
        boolean ground = supported(a, seat), landed = supported(b, seat);
        boolean step = !b.flying() && ground && landed && dy > 0 && dy <= rise;
        double verticalCost = b.flying() ? cost : step ? 0 : Math.max(dy/8d, -dy/30d);
        if (verticalCost > lift) return SPEED;
        if (!clear(a, b, seat, rise, step, ground && !b.flying() && dy < 0)) return BLOCKED;
        if (!b.flying() && !step && !arc(a,b,ground,landed,now)) return AIR;
        if (landed || b.flying()) inAir = false;
        if (!inAir) corrected = false;
        last = now;
        travel = available - cost;
        vertical = lift - verticalCost;
        return ACCEPT;
    }

    // Maximum height after the apex. The takeoff instant can fall between samples.
    private static double ceiling(double age, double impulse, double gravity, double terminal) {
        double t = Math.max(impulse/gravity,age);
        double accelerating = Math.min(t,(impulse+terminal)/gravity);
        return impulse*accelerating - .5*gravity*accelerating*accelerating - terminal*(t-accelerating);
    }

    // Bound the fastest descent by desktop physics and allow both supported jump arcs.
    private boolean arc(Pose a, Pose b, boolean ground, boolean landed, long now) {
        boolean start = !inAir;
        float base = start ? a.y() : launch;
        boolean jump = start ? ground && !a.flying() : jumped;
        boolean falling = !start && descending;
        float top = start ? a.y() : peak;
        // Even a fall from rest needs time to accelerate. Do not turn saved walking
        // credit into an immediate terminal-speed descent at the edge of a cliff.
        double first = start ? Math.min(.5,(now-last)*1e-9) : firstInterval;
        double fall = first + (start ? 0 : (now-airborne)*1e-9) + .25;
        double accelerating = Math.min(fall,30d/24);
        if (base-b.y() > .06 + 12*accelerating*accelerating + 30*(fall-accelerating)) return false;
        // A correction zeroes predicted velocity. Restart the minimum descent only
        // on actual progress, preserving the original fall distance and speed limit.
        boolean resume = corrected && b.y() < a.y()-.01f;
        boolean reset = start || resume;
        if (resume) {
            jump = false;
            falling = true;
        }
        double t = reset ? 0 : Math.max(0,(now-descentAt)*1e-9 - .32);
        double height = Math.max(ceiling(t,jump ? 8 : 0,24,30),
                ceiling(t,jump ? 7.2 : 0,20,20));
        double upper = (reset ? a.y() : descentFrom) + .06 + height;
        if (b.y() > upper && (!landed || b.y() > a.y())) return false;
        if (falling && b.y() > a.y() && !landed) return false;
        if (!landed) {
            if (start) {
                airborne = now;
                inAir = true;
                firstInterval = first;
            }
            if (reset) {
                descentAt = now;
                descentFrom = a.y();
                corrected = false;
            }
            launch = base;
            jumped = jump;
            peak = Math.max(top,b.y());
            descending = falling || b.y() < peak-.03f;
        }
        return true;
    }

    boolean supported(Pose p, float seat) {
        float y = p.y()-seat;
        return solid.intersects(p.x()-.3f,y-.05f,p.z()-.3f,p.x()+.3f,y,p.z()+.3f);
    }

    boolean clearSeat(Pose p) {
        return !solid.intersects(p.x()-.3f,p.y()-.75f,p.z()-.3f,p.x()+.3f,p.y()+1.8f,p.z()+.3f);
    }

    private boolean clear(Pose a, Pose b, float seat, float rise, boolean step, boolean leavingSupport) {
        float x = a.x(), y = a.y()-seat, z = a.z();
        float end = b.y()-seat;
        if (sweep(x,y,z,b.x(),end,b.z(),seat)) return true;
        // Player and VoxelWorld move horizontally before gravity. A diagonal chord
        // can clip the departure ledge. Sweep both legs including the full body.
        if (leavingSupport) return sweep(x,y,z,b.x(),y,b.z(),seat)
                && sweep(b.x(),y,b.z(),b.x(),end,b.z(),seat);
        return step && sweep(x,y,z,x,y+rise,z,seat)
                && sweep(x,y+rise,z,b.x(),y+rise,b.z(),seat)
                && sweep(b.x(),y+rise,b.z(),b.x(),end,b.z(),seat);
    }

    // Each subsegment's enclosing box covers the entire segment, including thin leaves.
    private boolean sweep(float x,float y,float z,float u,float v,float w,float seat) {
        int count = Math.max(1,(int)Math.ceil(16*Math.max(Math.abs(y-v),
                Math.max(Math.abs(x-u),Math.abs(z-w)))));
        float px=x, py=y, pz=z;
        for (int i=1;i<=count;i++) {
            float t = (float)i/count;
            float nx=x+(u-x)*t, ny=y+(v-y)*t, nz=z+(w-z)*t;
            if (solid.intersects(Math.min(px,nx)-.3f,Math.min(py,ny),Math.min(pz,nz)-.3f,
                    Math.max(px,nx)+.3f,Math.max(py,ny)+1.8f+seat,Math.max(pz,nz)+.3f)) return false;
            px=nx; py=ny; pz=nz;
        }
        return true;
    }
}
