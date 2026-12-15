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

    private static float[][] directions(int count) {
        float[][] directions = new float[count][];
        double goldenAngle = 2.399963229728653;
        for (int i = 0; i < count; i++) {
            double y = 1 - 2 * (i + .5) / count;
            double radius = Math.sqrt(1 - y * y);
            double angle = i * goldenAngle;
            directions[i] = new float[] {
                (float) (Math.cos(angle) * radius), (float) y, (float) (Math.sin(angle) * radius)
            };
        }
        return directions;
    }

    // Each coarser grid doubles probe spacing and samples four times as many directions.
    private static int[] closestParentAngles(float[][] directions) {
        float[][] parents = directions(directions.length * 4);
        int[] matches = new int[directions.length];
        for (int i = 0; i < directions.length; i++) {
            float[] direction = directions[i];
            float best = Float.NEGATIVE_INFINITY;
            for (int j = 0; j < parents.length; j++) {
                float[] parent = parents[j];
                float dot = direction[0] * parent[0]
                        + direction[1] * parent[1]
                        + direction[2] * parent[2];
                if (dot > best) {
                    best = dot;
                    matches[i] = j;
                }
            }
        }
        return matches;
    }

    private void bakeProbes(int cascade, boolean[] solid) {
        int spacing = 8 << cascade;
        int gridWidth = (width + spacing - 1) / spacing;
        int gridHeight = (height + spacing - 1) / spacing;
        int gridLength = (length + spacing - 1) / spacing;
        int angles = angleCount(cascade);
        float[][] rays = directions(angles);
        int[] parentAngles = cascade + 1 < probes.length ? closestParentAngles(rays) : null;
        int start = cascade == 0 ? 1 : spacing / 2;

        // Each angle occupies a complete stack of Z slices in the texture.
        probeSize[cascade] = new int[] {gridWidth, gridHeight, gridLength * angles};
        float[] data = new float[gridWidth * gridHeight * gridLength * angles * 4];
        probes[cascade] = data;
        for (int z = 0; z < gridLength; z++) {
            int originZ = Math.min(length - 1, z * spacing + spacing / 2);
            for (int y = 0; y < gridHeight; y++) {
                int originY = Math.min(height - 1, y * spacing + spacing / 2);
                for (int x = 0; x < gridWidth; x++) {
                    if (Thread.currentThread().isInterrupted())
                        throw new java.util.concurrent.CancellationException();
                    int originX = Math.min(width - 1, x * spacing + spacing / 2);
                    // A probe inside a solid stays invalid with zero RGB and alpha.
                    if (solid[index(originX, originY, originZ)]) continue;

                    for (int angle = 0; angle < angles; angle++) {
                        int offset = probeOffset(probeSize[cascade], gridLength, x, y, z, angle);
                        int hit = firstSolid(solid, originX, originY, originZ, rays[angle], start, spacing);
                        if (hit >= 0) {
                            System.arraycopy(radiance, hit * 4, data, offset, 3);
                        } else if (parentAngles != null) {
                            // Only transparent intervals inherit the next cascade's radiance.
                            int parent = parentOffset(cascade, x, y, z, parentAngles[angle]);
                            System.arraycopy(probes[cascade + 1], parent, data, offset, 3);
                        }
                        data[offset + 3] = 1;
                    }
                }
            }
        }
    }

    private int parentOffset(int cascade, int x, int y, int z, int parentAngle) {
        int[] parentSize = probeSize[cascade + 1];
        int parentLength = parentSize[2] / angleCount(cascade + 1);
        return probeOffset(parentSize, parentLength, x / 2, y / 2, z / 2, parentAngle);
    }

    private static int angleCount(int cascade) {
        return 16 << (2 * cascade);
    }

    private static int probeOffset(int[] size, int gridLength, int x, int y, int z, int angle) {
        int slice = z + angle * gridLength;
        return (x + size[0] * (y + size[1] * slice)) * 4;
    }

    private int firstSolid(
            boolean[] solid, int x, int y, int z, float[] direction, int start, int end) {
        for (int step = start; step <= end; step++) {
            int sampleX = x + Math.round(direction[0] * step);
            int sampleY = y + Math.round(direction[1] * step);
            int sampleZ = z + Math.round(direction[2] * step);
            if (!inBounds(sampleX, sampleY, sampleZ)) break;
            int cell = index(sampleX, sampleY, sampleZ);
            if (solid[cell]) return cell;
        }
        return -1;
    }
}
