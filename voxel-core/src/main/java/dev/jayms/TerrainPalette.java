package dev.jayms;

import dev.jayms.net.Blocks;
import dev.jayms.net.Terrain;

/** Surface colours only. Underlying materials, drops and collisions remain discrete. */
final class TerrainPalette {
    private static final float[][] COLORS = new float[Blocks.PARTIAL][];
    static {
        for (int id = 0; id < COLORS.length; id++)
            if (Blocks.valid(id)) COLORS[id] = Blocks.color(id);
    }

    static boolean ground(int type) {
        return type >= Blocks.GRASS && type <= Blocks.SNOW
                || type == Blocks.FIRN || type == Blocks.ICE || geology(type);
    }

    static boolean geology(int type) {
        return type >= Blocks.GRANITE && type <= Blocks.GRAVEL;
    }

    /** Keep the central material dominant and feather each corner toward its two neighbours. */
    static void blend(float[] vertices, int offset, int type, int a, int b) {
        if (!ground(type)) return;
        var own = COLORS[type];
        var first = ground(a) ? COLORS[a] : own;
        var second = ground(b) ? COLORS[b] : own;
        for (int j = 0; j < 3; j++)
            vertices[offset+j] = .6f * own[j] + .2f * (first[j] + second[j]);
    }

    /** Four quadrants plus the centre. At step two the four samples exhaust the footprint. */
    static int[] samples(Terrain terrain, int x, int z, int step) {
        int[] result = new int[step == 2 ? 4 : 5];
        for (int i = 0; i < result.length; i++) {
            float[] corners = Face.TOP.vertices();
            int a = x + (i == 4 ? step / 2 : step / 4 + (int)corners[i*3] * (step / 2));
            int b = z + (i == 4 ? step / 2 : step / 4 + (int)corners[i*3+2] * (step / 2));
            result[i] = terrain.cell(a, terrain.surfaceHeight(a, b), b).topMaterial();
        }
        return result;
    }

    /** Plurality with ties favouring the centre, then a stable corner. */
    static int majority(int[] samples) {
        int best = 0, count = 0;
        for (int i = samples.length-1; i >= 0; i--) {
            int n = 0;
            for (int type : samples) if (type == samples[i]) n++;
            if (n > count) { best = samples[i]; count = n; }
        }
        return best;
    }

    static void accent(float[] vertices, int base, int type, int[] samples) {
        if (!ground(type)) return;
        for (int i = 0; i < samples.length; i++) {
            if (samples[i] == type || !geology(samples[i])) continue;
            // Place the inclusion in its sampled quadrant. Central outcrops use one corner.
            System.arraycopy(COLORS[samples[i]], 0, vertices, base + (i % 4) * 9 + 6, 3);
        }
    }

    /** Coarse coverage uses shared world coordinates, even in the outer tile halo. */
    record Coverage(float top, int material, float r, float g, float b, float error, float[] quadrants,
                    int[] probes) {
        Coverage withGrade(float grade) {
            return new Coverage(grade,material,r,g,b,error,quadrants,probes);
        }

        // Probe order follows Face.TOP. Move boundary vertices just inside
        // their owner so the four corners of a split top use the same probe.
        void tint(float[] vertices,int base,Face face,int step,float mean) {
            float strength=step<=16 ? .65f : .35f;
            for (int j=0;j<4;j++) {
                int k=base+9*j;
                int x=(int)vertices[k]-(face.dx()>0 || face.vertices()[3*j]>0 ? 1 : 0);
                int z=(int)vertices[k+2]-(face.dz()>0 || face.vertices()[3*j+2]>0 ? 1 : 0);
                int u=(x%step)/(step/2), v=(z%step)/(step/2);
                float[] rgb=COLORS[probes[v==0 ? 3-u : u]];
                for (int c=0;c<3;c++) {
                    int offset=k+6+c;
                    vertices[offset]+=strength*(mean*rgb[c]-vertices[offset]);
                }
            }
        }

        boolean mountain() {
            if (probes==null || !ground(material)) return false;
            for (int type:probes)
                if (type==Blocks.SNOW || type==Blocks.FIRN || type==Blocks.ICE
                        || type==Blocks.STONE || geology(type)) return true;
            return false;
        }

        void blend(float[] vertices, int base) {
            for (int j = 0; j < 4; j++) {
                int i = base+j*9+6;
                vertices[i] = .45f*vertices[i] + .55f*r;
                vertices[i+1] = .45f*vertices[i+1] + .55f*g;
                vertices[i+2] = .45f*vertices[i+2] + .55f*b;
            }
        }
    }

    static Coverage coverage(Terrain terrain, int x, int z, int step) {
        int count = step == 1 ? 1 : step == 2 ? 4 : 5;
        int[] materials = new int[count];
        float[] quadrants = step>=2 ? new float[4] : null;
        float r = 0, g = 0, b = 0, total = 0, highest = Terrain.MIN_Y, lowest = Float.POSITIVE_INFINITY;
        boolean wet = false, dry = false, natural = true;
        for (int i = 0; i < count; i++) {
            float[] corners = Face.TOP.vertices();
            int u = x + (i == 4 ? step/2 : step/4 + (int)corners[i*3]*(step/2));
            int v = z + (i == 4 ? step/2 : step/4 + (int)corners[i*3+2]*(step/2));
            int y = terrain.surfaceHeight(u,v);
            var cell = terrain.cell(u,y,v);
            materials[i] = cell.topMaterial();
            natural &= ground(materials[i]);
            if (materials[i] == Blocks.WATER) wet = true;
            else dry = true;
            float sampleTop = Terrain.MIN_Y, sampleTotal = 0;
            int stride = cell.flat() ? 16 : 4;
            float weight = stride*stride/(256f*count);
            for (int a = 0; a < 16; a += stride) for (int d = 0; d < 16; d += stride) {
                int height = cell.height(a,d);
                float top = y+height/16f;
                sampleTop = Math.max(sampleTop,top);
                lowest = Math.min(lowest,top);
                total += weight*top;
                if (step==2) sampleTotal += weight*top*4;
                if (height == 0) continue;
                float[] c = COLORS[cell.material(a,height-1,d)];
                r += weight*c[0];
                g += weight*c[1];
                b += weight*c[2];
            }
            highest = Math.max(highest,sampleTop);
            // X-major half-step grid. A wet probe disqualifies the whole cell.
            if (quadrants!=null && i<4) {
                // At step two each probe owns exactly one block. Match the
                // step-one estimator, including fractional snow coverage.
                float grade = step==2 ? grade(sampleTotal,sampleTop) : sampleTop;
                quadrants[2*(int)corners[i*3]+(int)corners[i*3+2]] = grade;
            }
        }
        // Retain narrow ridgelines without lifting the whole footprint to its highest point.
        float top = grade(total,highest);
        float error = Math.max(top - lowest, highest - top);
        if (wet && dry) error = Math.max(error, step);
        return new Coverage(top,majority(materials),r,g,b,error,natural && !wet ? quadrants : null,wet || step==1 ? null : materials);
    }

    private static float grade(float average,float highest) {
        return Math.round((average*.75f + highest*.25f)*16)/16f;
    }

    private TerrainPalette() {}
}
