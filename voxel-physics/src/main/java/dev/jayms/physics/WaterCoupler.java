package dev.jayms.physics;

import dev.jayms.ChunkPos;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.List;
import java.util.function.Predicate;
import org.joml.Vector3f;

/** One-metre cells. A volumetric basin's east wall meets a shallow channel's west bank. */
public final class WaterCoupler {
    public record Origin(int x,int y,int z) {}
    public record Transfer(int basinCell, int channelCell, double toBasin, double toChannel) {}
    public record Totals(double basin, double channel, double retained) {
        public double volume() { return basin+channel+retained; }
    }
    public record Immersion(double volume, Vector3f centroid) {
        public void apply(RigidBody hull, float density, float gravity) {
            var force = new Vector3f(0,(float)(density*gravity*volume),0);
            hull.force.add(force);
            hull.torque.add(new Vector3f(centroid).sub(hull.position).cross(force));
        }
    }

    private final FluidGrid grid;
    private final ShallowWater channel;
    public final Origin basinOrigin, channelOrigin;
    private final BitSet outlets = new BitSet();
    private final List<Transfer> ledger = new ArrayList<>();
    private final float[] area, bottom, top, capacity;
    // Store shared faces on the cell on their negative side, regardless of flow direction.
    private static final int X=1, Y=2, Z=4, OUTLET_WIDTH=8;
    private final byte[] covered;
    private final double[] retained;
    private final int[] queue;
    private final BitSet visited = new BitSet();
    private final double initial;
    private double inflow;
    private final Predicate<ChunkPos> loaded;
    public boolean open;

    public WaterCoupler(FluidGrid grid, Origin origin, ShallowWater channel, Origin bank,
                        Predicate<ChunkPos> loaded) {
        if (channel.cellSize!=1 || origin.x+grid.nx!=bank.x)
            throw new IllegalArgumentException("Expected adjoining metre grids");
        this.grid = grid;
        this.channel = channel;
        this.loaded = loaded;
        basinOrigin = origin;
        channelOrigin = bank;
        int n = grid.water.length;
        area = new float[n];
        bottom = new float[n];
        top = new float[n];
        capacity = new float[n];
        covered = new byte[n];
        Arrays.fill(capacity,1);
        retained = new double[n];
        queue = new int[n];
        initial = totals().volume();
    }

    /** Register an outlet by world coordinates. Duplicate faces are idempotent. */
    public void outlet(int worldY, int worldZ) {
        int z = worldZ-channelOrigin.z;
        if (z<0 || z>=channel.height) throw new IllegalArgumentException("Outside channel");
        outlets.set(grid.index(grid.nx-1,worldY-basinOrigin.y,worldZ-basinOrigin.z));
    }

    public List<Transfer> ledger() { return List.copyOf(ledger); }
    public double toBasin() {
        double sum = 0;
        for (var transfer : ledger) sum += transfer.toBasin;
        return sum;
    }

    public Totals totals() {
        double local = 0, river = 0, trapped = 0;
        for (float water : grid.water) local += water;
        for (float depth : channel.depth) river += depth;
        for (double excess : retained) trapped += excess;
        return new Totals(local,river,trapped);
    }

    /** External water at rest. Return only representable volume, leaving any remainder upstream. */
    public double supply(int cell, double volume) {
        if (!(volume>=0 && volume<=Float.MAX_VALUE) || channel.cellSize!=1)
            throw new IllegalArgumentException("Invalid channel inflow");
        if (channel.solid[cell]) return 0;
        double before=channel.depth[cell];
        float after=(float)(before+volume);
        if (after-before>volume) after=Math.nextDown(after);
        channel.depth[cell]=after;
        inflow+=after-before;
        return after-before;
    }

    /** External outflow with the donor's velocity. Report the actual representable volume. */
    double discharge(int cell, float volume) {
        if (!(volume>=0 && Float.isFinite(volume)) || channel.cellSize!=1)
            throw new IllegalArgumentException("Invalid channel outflow");
        float before = channel.depth[cell];
        if (channel.solid[cell] || before<=0) return 0;
        float after = Math.max(0,before-volume);
        channel.depth[cell] = after;
        channel.momentumX[cell] *= after/before;
        channel.momentumZ[cell] *= after/before;
        double removed = (double)before-after;
        inflow -= removed;
        return removed;
    }

    public double error() { return totals().volume()-initial-inflow; }
    public double tolerance() { return Math.max(1e-6,1e-5*(initial+inflow)); }
    public float capacity(int i) { return capacity[i]; }

    boolean sealed(int a, int b) {
        int stride = Math.abs(b-a);
        int axis = stride==1 && grid.nx>1 ? X : stride==grid.nx && grid.nz>1 ? Z : Y;
        return (covered[Math.min(a,b)] & axis)!=0;
    }

    // Invert the free volume below a level, accounting for the hull's horizontal footprint.
    float height(int i, float volume) {
        if (area[i]==0 || volume<=bottom[i]) return volume;
        float above = volume+area[i]*(top[i]-bottom[i]);
        return above>=top[i] || area[i]>=1 ? above : bottom[i]+(volume-bottom[i])/(1-area[i]);
    }

    private float below(int i, float h) {
        return h-area[i]*Math.max(0,Math.min(top[i],h)-bottom[i]);
    }

    // Hydrostatic head above the selected face includes water in the cells over it.
    private float column(int i) {
        int stride = grid.nx*grid.nz;
        float water = 0;
        int end = i;
        while (end<capacity.length && !grid.solid[end] && capacity[end]>0) {
            water += grid.water[end];
            end += stride;
            if ((covered[end-stride] & Y)!=0) break;
        }
        float h = 0;
        for (;i<end;i+=stride) {
            if (water<=capacity[i]) return h+height(i,water);
            water -= capacity[i];
            h++;
        }
        return h;
    }

    public void step(float dt, RigidBody hull, float density, float gravity) {
        if (!(dt>0 && dt<=.25f) || channel.cellSize!=1)
            throw new IllegalArgumentException("Invalid coupled step");
        var submerged = displace(hull);
        if (hull!=null) submerged.apply(hull,density,gravity);
        // displace(null) has reset all faces and recovered retained water.
        grid.step(dt,hull==null ? null : this);
        channel.step(dt);
        exchange(dt);
    }

    /** One ledger line per wet, available face in canonical cell order. Positive into the basin. */
    public void exchange(float dt) {
        if (!(dt>0 && dt<=.25f) || channel.cellSize!=1)
            throw new IllegalArgumentException("Invalid exchange step");
        ledger.clear();
        if (!open) return;
        int x = channelOrigin.x;
        for (int i=outlets.nextSetBit(0);i>=0;i=outlets.nextSetBit(i+1)) {
            int z = basinOrigin.z+(i/grid.nx)%grid.nz;
            int y = basinOrigin.y+i/(grid.nx*grid.nz);
            int j = (z-channelOrigin.z)*channel.width;
            if (grid.solid[i] || capacity[i]==0 || channel.solid[j]
                    || !loaded.test(ChunkPos.fromBlock(x-1,y,z)) || !loaded.test(ChunkPos.fromBlock(x,y,z))) continue;
            float bed = channelOrigin.y+channel.bed[j]-y;
            float sill = Math.max(0,bed);
            // A full-width obstruction resting on the sill raises it, possibly to the lintel.
            if ((covered[i] & OUTLET_WIDTH)!=0 && bottom[i]<=sill) sill=Math.max(sill,top[i]);
            if (sill>=1) continue;
            float depth = channel.depth[j];
            float head = Math.max(0,depth+bed-sill)-Math.max(0,column(i)-sill);
            // Relax the head difference, with both reservoirs updated before the next face.
            float amount = head*Math.min(.5f,dt*2);
            if (amount>0) {
                amount = Math.min(amount,Math.min(depth,Math.min(depth+bed-sill,capacity[i]-grid.water[i])));
                if (!(amount>0)) continue;
                float ratio = (depth-amount)/depth;
                channel.momentumX[j] *= ratio;
                channel.momentumZ[j] *= ratio;
            } else {
                amount = -Math.min(-amount,Math.max(0,grid.water[i]-below(i,sill)));
                if (amount==0) continue;
            }
            grid.water[i] += amount;
            channel.depth[j] -= amount;
            ledger.add(new Transfer(i,j,amount,-amount));
        }
    }

    /** Rebuild the free space for one upright rectangular hull, then recover any trapped water. */
    public Immersion displace(RigidBody hull) {
        Arrays.fill(capacity,1);
        Arrays.fill(area,0);
        Arrays.fill(covered,(byte)0);
        if (hull!=null) {
            var lo = new Vector3f(hull.position).sub(hull.halfSize);
            var hi = new Vector3f(hull.position).add(hull.halfSize);
            for (int i=0;i<capacity.length;i++) {
                if (grid.solid[i]) continue;
                int x = basinOrigin.x+i%grid.nx, y = basinOrigin.y+i/(grid.nx*grid.nz);
                int z = basinOrigin.z+(i/grid.nx)%grid.nz;
                float width = Math.min(hi.x,x+1)-Math.max(lo.x,x);
                float length = Math.min(hi.z,z+1)-Math.max(lo.z,z);
                if (width<=0 || length<=0 || hi.y<=y || lo.y>=y+1) continue;
                area[i] = width*length;
                bottom[i] = Math.max(0,lo.y-y);
                top[i] = Math.min(1,hi.y-y);
                capacity[i] = 1-area[i]*(top[i]-bottom[i]);
                boolean fullHeight = bottom[i]==0 && top[i]==1;
                if (length==1 && hi.x>=x+1) {
                    covered[i] |= OUTLET_WIDTH;
                    if (fullHeight) covered[i] |= X;
                }
                if (length==1 && fullHeight && lo.x<=x && x>basinOrigin.x) covered[i-1] |= X;
                if (width==1 && fullHeight) {
                    if (hi.z>=z+1) covered[i] |= Z;
                    if (lo.z<=z && z>basinOrigin.z) covered[i-grid.nx] |= Z;
                }
                if (area[i]==1) {
                    if (top[i]==1) covered[i] |= Y;
                    if (bottom[i]==0 && y>basinOrigin.y) covered[i-grid.nx*grid.nz] |= Y;
                }
            }
        }
        for (int i=0;i<capacity.length;i++) {
            if (grid.solid[i]) continue;
            if (grid.water[i]>capacity[i]) {
                retained[i] += (double)grid.water[i]-capacity[i];
                grid.water[i] = capacity[i];
            }
            if (retained[i]>0) redistribute(i);
        }
        return immersion(hull);
    }

    private void enqueue(int from,int i) {
        if (!sealed(from,i) && !visited.get(i) && !grid.solid[i] && capacity[i]>0) {
            visited.set(i);
            queue[tail++] = i;
        }
    }

    private int tail;
    private void redistribute(int source) {
        visited.clear();
        visited.set(source);
        queue[0] = source;
        tail = 1;
        int plane = grid.nx*grid.nz;
        for (int k=0;k<tail && retained[source]>0;k++) {
            int i = queue[k];
            double room = (double)capacity[i]-grid.water[i];
            if (room>0) {
                float before = grid.water[i];
                float after = (float)(before+Math.min(room,retained[source]));
                if ((double)after-before>retained[source]) after = Math.nextDown(after);
                grid.water[i] = after;
                retained[source] -= (double)after-before;
                if (retained[source]<1e-10) break;
            }
            int x = i%grid.nx, z = (i/grid.nx)%grid.nz;
            if (i+plane<capacity.length) enqueue(i,i+plane);
            if (i>=plane) enqueue(i,i-plane);
            if (x>0) enqueue(i,i-1);
            if (x+1<grid.nx) enqueue(i,i+1);
            if (z>0) enqueue(i,i-grid.nx);
            if (z+1<grid.nz) enqueue(i,i+grid.nx);
        }
    }

    private Immersion immersion(RigidBody hull) {
        var moment = new Vector3f();
        double volume = 0;
        if (hull==null) return new Immersion(0,moment);
        int plane = grid.nx*grid.nz;
        // Hydrostatic reconstruction for each vertically connected segment.
        for (int i=0;i<plane;i++) {
            int x = basinOrigin.x+i%grid.nx, z = basinOrigin.z+i/grid.nx;
            float cx = (Math.max(x,hull.position.x-hull.halfSize.x)+Math.min(x+1,hull.position.x+hull.halfSize.x))/2;
            float cz = (Math.max(z,hull.position.z-hull.halfSize.z)+Math.min(z+1,hull.position.z+hull.halfSize.z))/2;
            for (int j=i;j<capacity.length;) {
                if (grid.solid[j]) { j+=plane; continue; }
                int end = j;
                double water = 0;
                while (end<capacity.length && !grid.solid[end]) {
                    water += grid.water[end]+retained[end];
                    end+=plane;
                    if ((covered[end-plane] & Y)!=0) break;
                }
                for (;j<end;j+=plane) {
                    if (area[j]>0 && water>0) {
                        // At equality the free surface can just touch a full-width hull.
                        float level = water>capacity[j] ? 1 : height(j,(float)water);
                        float h = Math.max(0,Math.min(top[j],level)-bottom[j]);
                        float displaced = h*area[j];
                        volume += displaced;
                        moment.add(cx*displaced,(basinOrigin.y+j/plane+bottom[j]+h/2)*displaced,cz*displaced);
                    }
                    water -= capacity[j];
                }
            }
        }
        if (volume>0) moment.div((float)volume);
        return new Immersion(volume,moment);
    }
}
