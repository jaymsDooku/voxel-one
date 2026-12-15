package dev.jayms.physics;

import dev.jayms.net.Blocks;
import java.io.*;
import java.security.*;
import java.util.*;
import static dev.jayms.physics.CrossingInputs.*;

/** Headless entry point for the exact scene 6 controls and balances, with no GLFW dependency. */
public final class CrossingReplay {
    private CrossingReplay() {}

    private static MessageDigest digest() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }

    /** Fixed chunk iteration order. Verify every retained cell and every transferred child. */
    private static void materials(Crossing c, DataOutputStream out) throws IOException {
        int planks = 0, stone = 0, bricks = 0;
        for (int y=0; y<16; y++) for (int z=0; z<16; z++) for (int x=0; x<16; x++) {
            int material = c.terrain.getBlock(x,y,z);
            out.writeInt(material);
            switch (material) {
                case Blocks.PLANKS -> planks++;
                case Blocks.STONE -> stone++;
                case Blocks.BRICKS -> bricks++;
                case Blocks.AIR -> {}
                default -> throw new IllegalStateException("Unexpected voxel");
            }
        }
        for (var e : c.fixed.entrySet()) {
            var p = e.getKey();
            if (c.terrain.getBlock(p.x(),p.y(),p.z())!=e.getValue())
                throw new IllegalStateException("Abutment or building changed");
        }
        for (var p : c.panel) {
            if (c.terrain.getBlock(p.x(),p.y(),p.z())!=(c.slab==null ? Blocks.PLANKS : Blocks.AIR))
                throw new IllegalStateException("Unexpected deck edit");
        }
        if (c.slab!=null) for (var child : c.slab.children)
            if (child.material()!=Blocks.PLANKS || child.massKg()!=600)
                throw new IllegalStateException("Unexpected debris material");
        if (stone!=18 || bricks!=24 || planks+c.detached()!=18 || c.deck.cells().size()!=planks)
            throw new IllegalStateException("Unbalanced crossing materials");
    }

    static String hash(Crossing c) throws IOException {
        var w = c.water;
        var rain = w.drainage;
        if (!(Math.abs(w.error())<=Math.max(1e-6,1e-5*(w.initial+rain.rain()))
                && Math.abs(w.bank.error())<=w.bank.tolerance()))
            throw new IllegalStateException("Unbalanced water at tick " + c.tick);
        var hash = digest();
        try (var out = new DataOutputStream(new BufferedOutputStream(
                new DigestOutputStream(OutputStream.nullOutputStream(),hash)))) {
            out.writeInt(SEED);
            out.writeInt(c.tick);
            out.writeUTF(c.mode.name());
            out.writeInt(c.failedAt);
            out.writeInt(c.blockedAt);
            out.writeBoolean(c.braking);
            out.writeDouble(c.peakLoad);
            out.writeDouble(c.utilization);
            out.writeDouble(c.peakUtilization);
            if (c.failure!=null) {
                var p = c.failure.cell();
                out.writeInt(p.x());
                out.writeInt(p.y());
                out.writeInt(p.z());
                out.writeUTF(c.failure.mode().name());
                out.writeDouble(c.failure.stressPa());
                out.writeDouble(c.failure.limitPa());
            }
            materials(c,out);
            out.write(WorldState.encode(c.physics,WorldState.ids(c.physics)));
            out.writeFloat(c.truck.steering());
            for (int i=0; i<c.truck.wheels.length; i++) {
                var wheel = c.truck.wheels[i];
                out.writeInt(c.truck.surface[i]);
                for (float v : new float[]{wheel.angularSpeed,wheel.rotation,wheel.compression,wheel.normalForce,
                        wheel.slipSpeed,wheel.sideSpeed,wheel.traction,wheel.lateralForce,wheel.grip}) out.writeFloat(v);
            }
            for (var field : List.of(w.river.depth,w.river.momentumX,w.river.momentumZ,w.river.bed,
                    w.rooms.water,w.rooms.pressure,w.rooms.fuel,w.rooms.smoke,w.rooms.heat))
                for (float value : field) out.writeFloat(value);
            for (double value : new double[]{rain.rain(),rain.infiltration(),rain.pond(),rain.runoff(),
                    rain.groundKg(),rain.suspendedKg(),rain.depositedKg(),w.sedimentKg,w.exported,w.through,
                    w.peak,w.blocked,w.peakBlocked,w.peakError,w.bank.totals().retained()}) out.writeDouble(value);
        }
        return HexFormat.of().formatHex(hash.digest());
    }

    static void report(Crossing c, String hash) {
        var w = c.water;
        System.out.printf(Locale.ROOT,
                "%s tick=%d truckX=%.4f kN=%.4f peakUtil=%.6f failure=%d obstruction=%d detached=%d "
                + "blockedM2=%.4f peakUpM=%.5f finalUpM=%.5f throughM3=%.5f outM3=%.5f lowM3=%.5f highM3=%.5f "
                + "rainM3=%.5f storedM3=%.5f riverM3=%.5f peakErrorM3=%.9g sha256=%s%n",
                c.mode,c.tick,c.truck.body.position.x,c.peakLoad/1000,c.peakUtilization,c.failedAt,c.blockedAt,c.detached(),
                w.peakBlocked,w.peak,c.upstream(),w.through,w.exported,c.flood(),c.highRoom(),w.drainage.rain(),
                w.drainage.stored(),w.bank.totals().channel(),w.peakError,hash);
    }

    public static void main(String[] args) throws Exception {
        if (args.length>1 || (args.length==1 && !args[0].equals("--ticks")))
            throw new IllegalArgumentException("Usage: CrossingReplay [--ticks]");
        for (var mode : Crossing.Mode.values()) try (var c = new Crossing(mode,false,true)) {
            while (!c.done()) {
                c.step(0,0,null);
                var hash = hash(c);
                if (args.length>0 || c.done()) report(c,hash);
            }
        }
    }
}
