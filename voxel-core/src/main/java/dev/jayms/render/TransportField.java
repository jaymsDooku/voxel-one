package dev.jayms.render;

import dev.jayms.net.Blocks;
import dev.jayms.net.WorldVoxels;
import java.util.Arrays;

/** Bounded voxel radiance, signed distance and three nested angular-radiance probe intervals. */
public final class TransportField {
    public final int width, height, length;
    public final float[] radiance, distance;
    /** Worker-built linear mip pyramid; the owner only transfers bounded rows. */
    public final float[][] radianceMips;
    /** Worker converts once to the exact GPU store format, avoiding owner-thread float conversion. */
    final short[][] halfRadianceMips, halfProbes = new short[3][];
    final short[] halfDistance;
    public final float[][] probes = new float[3][];
    public final int[][] probeSize = new int[3][3];
    private static final int[][] FACE_OFFSETS = {
        {1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}
    };

    public TransportField(int width, int height, int length, int[] material, byte[] light) {
        this(width, height, length, material, light, false);
    }

    public TransportField(
            int width, int height, int length, int[] material, byte[] light, boolean separateSky) {
        this.width = width;
        this.height = height;
        this.length = length;

        int cells = width * height * length;
        radiance = new float[cells * 4];
        boolean[] solid = buildRadiance(material, light, separateSky, cells);
        distance = signedDistances(solid);
        for (int cascade = probes.length - 1; cascade >= 0; cascade--) bakeProbes(cascade, solid);
        radianceMips = mipmaps(width, height, length, radiance);

        halfRadianceMips = new short[radianceMips.length][];
        for (int i = 0; i < radianceMips.length; i++) halfRadianceMips[i] = half(radianceMips[i]);
        halfDistance = half(distance);
        for (int i = 0; i < probes.length; i++) halfProbes[i] = half(probes[i]);
    }

    private boolean[] buildRadiance(int[] material, byte[] light, boolean separateSky, int cells) {
        boolean[] solid = new boolean[cells];
        for (int i = 0; i < cells; i++) {
            if ((i & 8191) == 0 && Thread.currentThread().isInterrupted())
                throw new java.util.concurrent.CancellationException();

            int type = WorldVoxels.decode(material[i]);
            if (type == Blocks.AIR || type == Blocks.GLASS || type == Blocks.WATER) continue;
            solid[i] = true;

            int color = material[i] == -1 ? 0xff888888 : WorldVoxels.surfaceColor(material[i]);
            float emission = surfaceEmission(type, separateSky);
            int offset = i * 4;
            for (int channel = 0; channel < 3; channel++) {
                int shift = 16 - channel * 8;
                float surface = ((color >> shift) & 255) / 255f;
                float local = (light[offset + channel] & 255) / 127f;
                radiance[offset + channel] = surface * emission + local * .15f;
            }
            radiance[offset + 3] = 1;
        }
        return solid;
    }

    private static float surfaceEmission(int type, boolean separateSky) {
        if (type == Blocks.LED) return 4;
        return separateSky ? 0 : .18f;
    }

    private float[] signedDistances(boolean[] solid) {
        float[] outside = distances(solid, true);
        float[] inside = distances(solid, false);
        float[] signed = new float[solid.length];
        for (int i = 0; i < signed.length; i++)
            signed[i] = solid[i] ? -(inside[i] - .5f) : outside[i] - .5f;
        return signed;
    }

    /** Convert binary32 to binary16, rounding to nearest with ties to even. */
    static short half(float value) {
        int bits = Float.floatToRawIntBits(value);
        int sign = (bits >>> 16) & 0x8000;
        int exponent = ((bits >>> 23) & 0xff) - 127;
        int fraction = bits & 0x7fffff;

        // Preserve the sign of infinities, canonical quiet NaNs and underflowed zeros.
        if (exponent == 128 && fraction != 0) return (short) (sign | 0x7e00);
        if (exponent > 15) return (short) (sign | 0x7c00);
        if (exponent < -25) return (short) sign;

        if (exponent < -14) {
            // Half subnormals store the leading one explicitly in the fraction.
            int significand = fraction | 0x800000;
            int shift = -exponent - 1;
            return (short) (sign | roundedShift(significand, shift));
        }

        int biasedExponent = (exponent + 15) << 10;
        // Addition lets a rounded fraction of 1024 carry into the exponent.
        return (short) (sign | (biasedExponent + roundedShift(fraction, 13)));
    }

    private static int roundedShift(int value, int shift) {
        int retained = value >>> shift;
        int remainder = value & ((1 << shift) - 1);
        int midpoint = 1 << (shift - 1);
        if (remainder > midpoint || (remainder == midpoint && (retained & 1) != 0)) retained++;
        return retained;
    }

    private static short[] half(float[] values) {
        short[] result = new short[values.length];
        for (int i = 0; i < values.length; i++) {
            if ((i & 8191) == 0 && Thread.currentThread().isInterrupted())
                throw new java.util.concurrent.CancellationException();
            result[i] = half(values[i]);
        }
        return result;
    }

    static float[][] mipmaps(int width, int height, int length, float[] base) {
        var levels = new java.util.ArrayList<float[]>();
        levels.add(base);
        float[] source = base;
        while (width > 1 || height > 1 || length > 1) {
            int nextWidth = Math.max(1, width / 2);
            int nextHeight = Math.max(1, height / 2);
            int nextLength = Math.max(1, length / 2);
            source = downsample(source, width, height, length, nextWidth, nextHeight, nextLength);
            levels.add(source);
            width = nextWidth;
            height = nextHeight;
            length = nextLength;
        }
        return levels.toArray(float[][]::new);
    }

    private static float[] downsample(
            float[] source, int width, int height, int length,
            int nextWidth, int nextHeight, int nextLength) {
        float[] target = new float[nextWidth * nextHeight * nextLength * 4];
        int offset = 0;
        for (int z = 0; z < nextLength; z++) {
            float sourceZ = texelCenter(z, length, nextLength);
            for (int y = 0; y < nextHeight; y++) {
                float sourceY = texelCenter(y, height, nextHeight);
                for (int x = 0; x < nextWidth; x++) {
                    if ((x & 31) == 0 && Thread.currentThread().isInterrupted())
                        throw new java.util.concurrent.CancellationException();
                    float sourceX = texelCenter(x, width, nextWidth);
                    filterTexel(source, width, height, length, sourceX, sourceY, sourceZ, target, offset);
                    offset += 4;
                }
            }
        }
        return target;
    }

    // Map destination centers into source coordinates even when the source size is odd.
    private static float texelCenter(int index, int sourceSize, int targetSize) {
        return (index + .5f) * sourceSize / targetSize - .5f;
    }

    private static void filterTexel(
            float[] source, int width, int height, int length,
            float x, float y, float z, float[] target, int offset) {
        int x0 = (int) Math.floor(x), y0 = (int) Math.floor(y), z0 = (int) Math.floor(z);
        float fx = x - x0, fy = y - y0, fz = z - z0;
        for (int dz = 0; dz < 2; dz++) {
            int slice = Math.min(length - 1, z0 + dz) * height * width;
            float wz = dz == 0 ? 1 - fz : fz;
            for (int dy = 0; dy < 2; dy++) {
                int row = slice + Math.min(height - 1, y0 + dy) * width;
                float wy = dy == 0 ? 1 - fy : fy;
                for (int dx = 0; dx < 2; dx++) {
                    int sample = (row + Math.min(width - 1, x0 + dx)) * 4;
                    float wx = dx == 0 ? 1 - fx : fx;
                    float weight = wx * wy * wz;
                    for (int channel = 0; channel < 4; channel++)
                        target[offset + channel] += source[sample + channel] * weight;
                }
            }
        }
    }

    private int index(int x, int y, int z) {
        return x + width * (y + height * z);
    }

    private boolean inBounds(int x, int y, int z) {
        return x >= 0 && y >= 0 && z >= 0 && x < width && y < height && z < length;
    }

    private float[] distances(boolean[] solid, boolean targetSolid) {
        // Cap the search at the longest axis, including when no target cells exist.
        float[] steps = new float[solid.length];
        Arrays.fill(steps, Math.max(width, Math.max(height, length)));
        int[] queue = new int[solid.length];
        int tail = 0;
        for (int cell = 0; cell < solid.length; cell++) {
            if (solid[cell] != targetSolid) continue;
            steps[cell] = 0;
            queue[tail++] = cell;
        }

        // All sources start at zero. Breadth-first traversal enqueues each cell at most once.
        for (int head = 0; head < tail; head++) {
            if ((head & 8191) == 0 && Thread.currentThread().isInterrupted())
                throw new java.util.concurrent.CancellationException();
            int cell = queue[head];
            int x = cell % width, y = cell / width % height, z = cell / (width * height);
            float next = steps[cell] + 1;
            for (int[] offset : FACE_OFFSETS) {
                int nx = x + offset[0], ny = y + offset[1], nz = z + offset[2];
                if (!inBounds(nx, ny, nz)) continue;
                int neighbor = index(nx, ny, nz);
                if (steps[neighbor] <= next) continue;
                steps[neighbor] = next;
                queue[tail++] = neighbor;
            }
        }

        // Manhattan distance divided by sqrt(3) is a conservative Euclidean lower bound.
        for (int i = 0; i < steps.length; i++) steps[i] /= 1.7320508f;
        return steps;
    }

    private static float[][] directions(int count){
        float[][] d=new float[count][3];
        for(int i=0;i<count;i++){
            double y=1-2*(i+.5)/count,r=Math.sqrt(1-y*y),angle=i*2.399963229728653;
            d[i]=new float[]{(float)(Math.cos(angle)*r),(float)y,(float)(Math.sin(angle)*r)};
        }
        return d;
    }
    private void bakeProbes(int cascade,boolean[] solid){
        int spacing=8<<cascade,w=(width+spacing-1)/spacing,h=(height+spacing-1)/spacing,l=(length+spacing-1)/spacing;
        int angles=16<<(2*cascade);float[][] dirs=directions(angles);
        probeSize[cascade]=new int[]{w,h,l*angles};float[] data=new float[w*h*l*angles*4];probes[cascade]=data;
        int start=cascade==0?1:(8<<(cascade-1)),end=8<<cascade;
        int[] parentAngle=new int[angles];
        if(cascade<2){
            float[][] parentDirs=directions(angles*4);
            for(int i=0;i<angles;i++){
                float best=-2;
                for(int j=0;j<parentDirs.length;j++){
                    float dot=dirs[i][0]*parentDirs[j][0]+dirs[i][1]*parentDirs[j][1]+dirs[i][2]*parentDirs[j][2];
                    if(dot>best){best=dot;parentAngle[i]=j;}
                }
            }
        }
        for(int z=0;z<l;z++)for(int y=0;y<h;y++)for(int x=0;x<w;x++){
            if(Thread.currentThread().isInterrupted())throw new java.util.concurrent.CancellationException();
            int ox=Math.min(width-1,x*spacing+spacing/2),oy=Math.min(height-1,y*spacing+spacing/2),oz=Math.min(length-1,z*spacing+spacing/2);
            boolean valid=!solid[index(ox,oy,oz)];
            for(int angle=0;angle<angles;angle++){
                int base=(x+w*(y+h*(z+angle*l)))*4;boolean blocked=false;
                float[] dir=dirs[angle];
                for(int step=start;step<=end;step++){
                    int a=ox+Math.round(dir[0]*step),b=oy+Math.round(dir[1]*step),c=oz+Math.round(dir[2]*step);
                    if(a<0||b<0||c<0||a>=width||b>=height||c>=length)break;
                    int i=index(a,b,c);if(solid[i]){
                        if(valid)for(int channel=0;channel<3;channel++)data[base+channel]=radiance[i*4+channel];blocked=true;break;
                    }
                }
                // Far radiance is merged only when the near interval is transparent. Angular
                // resolution grows fourfold as spatial probe density drops eightfold.
                if(!blocked&&valid&&cascade<2){
                    int[] dims=probeSize[cascade+1];int parentL=dims[2]/(angles*4);
                    int parent=(x/2+dims[0]*(y/2+dims[1]*(z/2+parentAngle[angle]*parentL)))*4;
                    for(int channel=0;channel<3;channel++)data[base+channel]+=probes[cascade+1][parent+channel];
                }
                data[base+3]=valid?1:0;
            }
        }
    }
}
