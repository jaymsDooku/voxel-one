package dev.jayms.physics;

import dev.jayms.physics.WaterCoupler.Origin;
import java.io.*;
import java.security.*;
import java.util.Arrays;
import java.util.HexFormat;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** SHA-256 over every tick in order, recorded before optimization at 24513e6. */
class WaterReplayTest {
    private final MessageDigest hash;
    private final DataOutputStream out;

    WaterReplayTest() throws Exception {
        hash = MessageDigest.getInstance("SHA-256");
        out = new DataOutputStream(new DigestOutputStream(OutputStream.nullOutputStream(), hash));
    }

    private void record(FluidGrid grid, ShallowWater channel, WaterCoupler flow, RigidBody hull) throws IOException {
        for (var field : new float[][]{grid.water, grid.heat, grid.fuel, grid.smoke, grid.pressure,
                channel.depth, channel.momentumX, channel.momentumZ, channel.bed}) {
            for (float f : field) out.writeInt(Float.floatToRawIntBits(f));
        }
        for (int i=0; i<grid.water.length; i++) out.writeFloat(flow.capacity(i));
        var totals = flow.totals();
        out.writeDouble(totals.basin());
        out.writeDouble(totals.channel());
        out.writeDouble(totals.retained());
        out.writeDouble(flow.error());
        assertTrue(Math.abs(flow.error()) <= flow.tolerance());
        out.writeInt(flow.ledger().size());
        for (var t : flow.ledger()) {
            out.writeInt(t.basinCell());
            out.writeInt(t.channelCell());
            out.writeDouble(t.toBasin());
            out.writeDouble(t.toChannel());
        }
        if (hull != null) {
            for (var v : new Vector3f[]{hull.force, hull.torque}) {
                out.writeFloat(v.x);
                out.writeFloat(v.y);
                out.writeFloat(v.z);
            }
        }
    }

    @Test void sustainedWindow() throws IOException {
        var grid = new FluidGrid(8,2,8);
        var channel = new ShallowWater(8,8);
        Arrays.fill(channel.depth,.8f);
        var flow = new WaterCoupler(grid,new Origin(8,0,0),channel,new Origin(16,0,0),p->true);
        flow.outlet(0,3);
        flow.open = true;
        for (int i=0; i<240; i++) {
            flow.step(PhysicsFixtures.DT,null,1000,24);
            record(grid,channel,flow,null);
        }
        assertEquals("8747076312dd65ffd90f741f8e77f212805d119ef011f38e91f28d1bfafbddbe", HexFormat.of().formatHex(hash.digest()));
    }

    @Test void movingHullAndThermalTransitions() throws IOException {
        var grid = new FluidGrid(5,3,4);
        grid.water[0] = 1;
        grid.solid[1] = grid.solid[5] = grid.solid[20] = true;
        grid.pressure[2] = 9;
        var channel = new ShallowWater(3,4);
        channel.solid[7] = true;
        channel.depth[0] = 1.3f;
        channel.bed[1] = .2f;
        var flow = new WaterCoupler(grid,new Origin(0,0,0),channel,new Origin(5,0,0),p->true);
        flow.outlet(0,0);
        flow.outlet(0,3);
        flow.open = true;
        var hull = new RigidBody(new Vector3f(.5f),new Vector3f(.5f),100);
        var gate = new ShallowWater.Gate() {
            public float open(int a,float depth) { return a%3 * .5f; }
            public void transferred(int a,float volume) {
                try {
                    out.writeInt(a);
                    out.writeFloat(volume);
                } catch (IOException ex) { throw new UncheckedIOException(ex); }
            }
        };
        for (int t=0; t<32; t++) {
            if (t==2) grid.smoke[6] = -0.0f;
            if (t==4) {
                grid.heat[7] = 3;
                grid.fuel[7] = .8f;
                grid.smoke[8] = .4f;
            }
            if (t==20) {
                Arrays.fill(grid.heat,0);
                Arrays.fill(grid.smoke,0);
            }
            grid.solid[4] = t>=12 && t<16;
            hull.position.x = .5f + .25f*t;
            hull.force.zero();
            hull.torque.zero();
            channel.step(.14f,gate);
            flow.step(.09f,t<17 ? hull : null,1000,24);
            if (t==0) assertEquals(1,flow.totals().retained());
            if (t==17) assertEquals(0,flow.totals().retained());
            record(grid,channel,flow,hull);
        }
        assertEquals("77acd60e9c20bcd2bb055b1f062f1a910f6c2ea363311266de477c2924760edc", HexFormat.of().formatHex(hash.digest()));
    }
}
