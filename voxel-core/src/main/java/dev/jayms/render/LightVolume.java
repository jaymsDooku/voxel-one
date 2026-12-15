package dev.jayms.render;

import dev.jayms.net.*;
import dev.jayms.net.model.SparseVoxelOctree;

import java.util.*;

/** Bounded irradiance with adaptive transport through the world's actual voxel leaves. */
public final class LightVolume {
    @FunctionalInterface
    public interface Sampler {
        int value(int x, int y, int z);

        /** Visibility entering the top boundary; roofs above a bounded GI grid still occlude it. */
        default float skyVisibility(float x,float y,float z){return 1;}

        /** Required when value is mixed (-1). Values are encoded world materials, not model RGB. */
        default SparseVoxelOctree detail(int x, int y, int z) {
            return null;
        }
    }

    private static final int UNIT = 32, FULL = 15 * UNIT;
    private static final int LEAF_ID_MASK = 0x00ffffff;
    private static final int FIELD_BITS = 6;
    private static final int OFFSET_MASK = (1 << FIELD_BITS) - 1;
    private static final int Y_SHIFT = FIELD_BITS, Z_SHIFT = 2 * FIELD_BITS, SIDE_SHIFT = 3 * FIELD_BITS;

    public final int x, y, z, width, height, length;
    public final byte[] rgba;

    /** 0 for uniform cells; otherwise a root in the packed, sparse fine-light octree. */
    public final int[] roots;

    public int[] fine;
    public TransportField transport;
    private boolean separateSky;
    private final Map<Integer, Detail> details = new HashMap<>();
    private Detail[] coarseDetails;

    /** No refined cells: every root is zero, so no root table needs transfer or lookup. */
    private boolean uniformRoots;
    public boolean uniformRoots(){return uniformRoots;}

    private record Detail(int resolution, SparseVoxelOctree nodes) {}

    private int[] material, cell, geometry, queue;
    private short[] sky, red, green, blue;
    private boolean[] queued;
    private int count, head, tail, size;

    private LightVolume(int x, int y, int z, int w, int h, int l) {
        this.x = x;
        this.y = y;
        this.z = z;
        width = w;
        height = h;
        length = l;
        int n = Math.multiplyExact(Math.multiplyExact(w, h), l);
        if (n > 3_000_000) throw new IllegalArgumentException("Lighting volume too large");
        rgba = new byte[n * 4];
        roots = new int[n];
        count = n;
        material = new int[n];
        cell = new int[n];
        geometry = new int[n];
    }

    public static LightVolume bake(int x, int y, int z, int w, int h, int l, Sampler source) {
        return bake(x, y, z, w, h, l, 1, source);
    }

    public static LightVolume bake(
            int x, int y, int z, int w, int h, int l, float ambient, Sampler source) {
        return bake(x,y,z,w,h,l,ambient,source,false);
    }

    /** Separate outdoor visibility from local RGB for profile-dependent sky shading. */
    public static LightVolume bake(
            int x,
            int y,
            int z,
            int w,
            int h,
            int l,
            float ambient,
            Sampler source,
            boolean separateSky) {
        var volume = new LightVolume(x, y, z, w, h, l);
        volume.separateSky = separateSky;
        int[] skyStep = volume.sampleMaterials(source);
        volume.allocateChannels();
        volume.seedSky(source, skyStep);
        volume.propagate(true);
        volume.seedLocalLight(ambient);
        volume.propagate(false);
        volume.packLighting(ambient);
        volume.transport = new TransportField(w, h, l, volume.material, volume.rgba, separateSky);
        volume.releaseBakeStorage();
        return volume;
    }

    private int[] sampleMaterials(Sampler source) {
        int[] skyStep = new int[width * length];
        Arrays.fill(skyStep, UNIT);
        for (int index = 0; index < roots.length; index++) {
            if ((index & 8191) == 0 && Thread.currentThread().isInterrupted())
                throw new java.util.concurrent.CancellationException();

            int dx = index % width, dy = index / width % height, dz = index / (width * height);
            int value = source.value(x + dx, y + dy, z + dz);
            cell[index] = index;
            geometry[index] = packGeometry(0, 0, 0, UNIT);
            material[index] = value;
            if (value != -1) continue;

            int column = dx + width * dz;
            int step = sampleMixedCell(index, source.detail(x + dx, y + dy, z + dz));
            skyStep[column] = Math.min(skyStep[column], step);
        }
        return skyStep;
    }

    /** Return the finest step needed to sample incoming sky for this cell's column. */
    private int sampleMixedCell(int index, SparseVoxelOctree tree) {
        Objects.requireNonNull(tree, "Mixed lighting cell needs voxel geometry");
        int resolution = tree.size();
        if (resolution != 8 && resolution != 16 && resolution != 32)
            throw new IllegalArgumentException("Lighting detail resolution");

        // Even a collapsed cell needs fine sky sampling for roofs above this column.
        int step = UNIT / 2;
        if (separateSky && opaqueStack(tree, 0, 0, 0, resolution)) {
            material[index] = tree.get(0, resolution - 1, 0);
            return step;
        }

        var detail = new Detail(resolution, new SparseVoxelOctree(resolution));
        details.put(index, detail);
        if (coarseDetails == null) coarseDetails = new Detail[roots.length];
        coarseDetails[index] = detail;

        int firstLeaf = count;
        expandLeaves(tree, detail, index, 0, 0, 0, resolution);
        for (int leaf = firstLeaf; leaf < count; leaf++) step = Math.min(step, side(leaf));
        return step;
    }

    private void allocateChannels() {
        sky = new short[count];
        red = new short[count];
        green = new short[count];
        blue = new short[count];
        queue = new int[count];
        queued = new boolean[count];
    }

    private void seedSky(Sampler source, int[] skyStep) {
        // Only columns containing detail need sub-voxel sky rays; ordinary terrain stays coarse.
        for (int dz = 0; dz < length; dz++)
            for (int dx = 0; dx < width; dx++) {
                if (Thread.currentThread().isInterrupted())
                    throw new java.util.concurrent.CancellationException();
                seedSkyColumn(source, dx, dz, skyStep[dx + width * dz]);
            }
    }

    private void seedSkyColumn(Sampler source, int dx, int dz, int step) {
        // Every ray in a footprint crosses the same leaves, so only its brightest
        // incoming sample needs to travel through the column.
        for (int az = 0; az < UNIT; az += step) {
            for (int ax = 0; ax < UNIT; ax += step) {
                int light = incomingSky(source, x + dx, z + dz, ax, az, step);
                traceSkyRay(dx * UNIT + ax, dz * UNIT + az, light);
            }
        }
    }

    private int incomingSky(
            Sampler source, int worldX, int worldZ, int startX, int startZ, int step) {
        int top = y + height;
        if (step == UNIT) {
            float visibility = source.skyVisibility(worldX + .5f, top, worldZ + .5f);
            return Math.round(FULL * Math.max(0, Math.min(1, visibility)));
        }

        // A roof above the volume may have openings finer than this footprint.
        float brightest = 0;
        for (int u = startX; u < startX + step; u++) {
            float sampleX = worldX + (u + .5f) / UNIT;
            for (int v = startZ; v < startZ + step; v++) {
                float sampleZ = worldZ + (v + .5f) / UNIT;
                brightest = Math.max(brightest, source.skyVisibility(sampleX, top, sampleZ));
                if (brightest >= 1) return FULL;
            }
        }
        return Math.round(FULL * brightest);
    }

    private void traceSkyRay(int microX, int microZ, int light) {
        for (int microY = height * UNIT - 1; microY >= 0 && light > 0; ) {
            int leaf = at(microX, microY, microZ);
            int opacity = opacity(material[leaf]);
            if (opacity == 255) return;

            int size = side(leaf);
            if (opacity != 0) light = Math.max(0, light - 2 * size);
            if (light > sky[leaf]) {
                sky[leaf] = (short) light;
                offer(leaf);
            }
            microY -= size;
        }
    }

    private void seedLocalLight(float ambient) {
        for (int i = 0; i < count; i++) {
            if ((i & 8191) == 0 && Thread.currentThread().isInterrupted())
                throw new java.util.concurrent.CancellationException();
            if (material[i] == -1) continue;
            if (WorldVoxels.decode(material[i]) == Blocks.LED) {
                int color = WorldVoxels.lightColor(material[i]);
                red[i] = (short) ((color >> 16 & 255) * FULL / 255);
                green[i] = (short) ((color >> 8 & 255) * FULL / 255);
                blue[i] = (short) ((color & 255) * FULL / 255);
                offer(i);
            } else if (!separateSky && opacity(material[i]) == 0 && sky[i] >= 8 * UNIT) {
                seedBounce(i, ambient);
            }
        }
    }

    private void seedBounce(int i, float ambient) {
        int s = side(i);
        int minX = leafX(i), minY = leafY(i), minZ = leafZ(i);
        int midX = minX + s / 2, midY = minY + s / 2, midZ = minZ + s / 2;
        // Only the three sun-facing neighbors contribute to this first bounce.
        bounceFrom(i, at(minX - 1, midY, midZ), .45f, ambient);
        bounceFrom(i, at(midX, minY - 1, midZ), .78f, ambient);
        bounceFrom(i, at(midX, midY, minZ + s), .45f, ambient);
    }

    private void bounceFrom(int i, int neighbor, float cosine, float ambient) {
        if (neighbor < 0 || opacity(material[neighbor]) != 255) return;
        int color = WorldVoxels.surfaceColor(material[neighbor]);
        float strength = 5 * UNIT * cosine * sky[i] / FULL * ambient;
        red[i] = (short) Math.max(red[i], Math.round((color >> 16 & 255) / 255f * strength));
        green[i] = (short) Math.max(green[i], Math.round((color >> 8 & 255) / 255f * strength));
        blue[i] = (short) Math.max(blue[i], Math.round((color & 255) / 255f * strength));
        offer(i);
    }

    private void packLighting(float ambient) {
        int[] colors = new int[count];
        for (int i = 0; i < count; i++) {
            if ((i & 8191) == 0 && Thread.currentThread().isInterrupted())
                throw new java.util.concurrent.CancellationException();
            float visibilityFraction = sky[i] / (float) FULL;
            float skyLight = separateSky ? 0 : visibilityFraction * (visibilityFraction * ambient);
            int r = channel(.015f, .24f, skyLight, red[i]);
            int g = channel(.018f, .32f, skyLight, green[i]);
            int b = channel(.025f, .45f, skyLight, blue[i]);
            int visibility = 128 + Math.round(visibilityFraction * 127);
            colors[i] = visibility << 24 | b << 16 | g << 8 | r;
            if (i < roots.length) {
                rgba[i * 4] = (byte) r;
                rgba[i * 4 + 1] = (byte) g;
                rgba[i * 4 + 2] = (byte) b;
                rgba[i * 4 + 3] = (byte) visibility;
            }
        }
        packFineLighting(colors);
    }

    private void packFineLighting(int[] colors) {
        var packed = new ArrayList<Integer>();
        for (var entry : details.entrySet()) {
            Detail detail = entry.getValue();
            int root = packNode(detail.nodes, colors, packed, 0, 0, 0, detail.resolution);
            // Zero is reserved for coarse cells. Only root offsets are one-based.
            roots[entry.getKey()] = root >= 0 ? root + 1 : root;
            // Coarse visibility occupies 128..255. A zero alpha tags any refined cell,
            // including a negative packed leaf. Its real visibility lives in the tree.
            rgba[entry.getKey() * 4 + 3] = 0;
        }
        // Buffer textures require storage even when there are no refined cells.
        fine =
                packed.isEmpty()
                        ? new int[] {0}
                        : packed.stream().mapToInt(Integer::intValue).toArray();
    }

    private int channel(float base, float skyWeight, float skyLight, short local) {
        float value = (separateSky ? 0 : base) + skyWeight * skyLight + local / (float) FULL * 1.8f;
        return Math.min(255, Math.round(value * 127));
    }

    private void releaseBakeStorage() {
        material = cell = geometry = queue = null;
        sky = red = green = blue = null;
        queued = null;
        uniformRoots = details.isEmpty();
        details.clear();
        coarseDetails = null;
    }

    // Dynamic sky has no color bounce. Only non-emissive opaque stacks can collapse.
    private static boolean opaqueStack(SparseVoxelOctree tree, int x, int y, int z, int size) {
        int value = tree.uniform(x, y, z, size);
        if (value != -1) return opacity(value) == 255 && WorldVoxels.decode(value) != Blocks.LED;

        int half = size / 2;
        for (int octant = 0; octant < 8; octant++) {
            int childX = x + ((octant & 1) != 0 ? half : 0);
            int childY = y + ((octant & 2) != 0 ? half : 0);
            int childZ = z + ((octant & 4) != 0 ? half : 0);
            if (!opaqueStack(tree, childX, childY, childZ, half)) return false;
        }
        return true;
    }

    private static int opacity(int value) {
        int type = WorldVoxels.decode(value);
        // Collision solidity is independent of optical transmission. All other materials are
        // opaque.
        return type == Blocks.AIR ? 0 : type == Blocks.GLASS || type == Blocks.WATER ? 1 : 255;
    }

    private void expandLeaves(
            SparseVoxelOctree tree, Detail detail, int cellIndex, int x, int y, int z, int size) {
        int value = tree.uniform(x, y, z, size);
        if (value != -1) {
            addLeaf(detail, cellIndex, value, x, y, z, size);
            return;
        }

        int half = size / 2;
        for (int octant = 0; octant < 8; octant++) {
            int childX = x + ((octant & 1) != 0 ? half : 0);
            int childY = y + ((octant & 2) != 0 ? half : 0);
            int childZ = z + ((octant & 4) != 0 ? half : 0);
            expandLeaves(tree, detail, cellIndex, childX, childY, childZ, half);
        }
    }

    private void addLeaf(
            Detail detail, int cellIndex, int value, int x, int y, int z, int size) {
        if (count == material.length) growLeafStorage();
        int id = count++;
        material[id] = value;
        cell[id] = cellIndex;

        // Geometry uses UNIT per block. The sparse lookup keeps the source tree's resolution.
        int scale = UNIT / detail.resolution;
        geometry[id] = packGeometry(x * scale, y * scale, z * scale, size * scale);
        detail.nodes.fill(x, y, z, x + size, y + size, z + size, 0xff000000 | id);
    }

    private void growLeafStorage() {
        int capacity = Math.max(count + 1, count + count / 4);
        material = Arrays.copyOf(material, capacity);
        cell = Arrays.copyOf(cell, capacity);
        geometry = Arrays.copyOf(geometry, capacity);
    }

    /** Six bits each for the three offsets within the cell and the leaf side length. */
    private static int packGeometry(int x, int y, int z, int side) {
        return x | (y << Y_SHIFT) | (z << Z_SHIFT) | (side << SIDE_SHIFT);
    }

    private int index(int a, int b, int c) {
        return a + width * (b + height * c);
    }

    private int side(int i) {
        return geometry[i] >>> SIDE_SHIFT;
    }

    private int at(int microX, int microY, int microZ) {
        if (microX < 0 || microY < 0 || microZ < 0
                || microX >= width * UNIT || microY >= height * UNIT || microZ >= length * UNIT)
            return -1;

        int cellIndex = index(microX / UNIT, microY / UNIT, microZ / UNIT);
        Detail detail = coarseDetails == null ? null : coarseDetails[cellIndex];
        if (detail == null) return cellIndex;

        int scale = UNIT / detail.resolution;
        int x = (microX % UNIT) / scale;
        int y = (microY % UNIT) / scale;
        int z = (microZ % UNIT) / scale;
        return detail.nodes.get(x, y, z) & LEAF_ID_MASK;
    }

    private void offer(int i) {
        if (queued[i]) return;
        queued[i] = true;
        queue[tail] = i;
        tail = (tail + 1) % queue.length;
        size++;
    }

    private int leafX(int i) {
        return cell[i] % width * UNIT + (geometry[i] & OFFSET_MASK);
    }

    private int leafY(int i) {
        return cell[i] / width % height * UNIT + ((geometry[i] >>> Y_SHIFT) & OFFSET_MASK);
    }

    private int leafZ(int i) {
        return cell[i] / (width * height) * UNIT + ((geometry[i] >>> Z_SHIFT) & OFFSET_MASK);
    }

    private enum Axis {
        X,
        Y,
        Z
    }

    private void propagate(boolean sunlight) {
        while (size > 0) {
            if (Thread.currentThread().isInterrupted())
                throw new java.util.concurrent.CancellationException();
            int source = queue[head];
            head = (head + 1) % queue.length;
            size--;
            queued[source] = false;

            int x = leafX(source), y = leafY(source), z = leafZ(source);
            int extent = side(source);
            visitFace(source, sunlight, Axis.X, x + extent, y, z, extent);
            visitFace(source, sunlight, Axis.X, x - 1, y, z, extent);
            visitFace(source, sunlight, Axis.Y, x, y + extent, z, extent);
            visitFace(source, sunlight, Axis.Y, x, y - 1, z, extent);
            visitFace(source, sunlight, Axis.Z, x, y, z + extent, extent);
            visitFace(source, sunlight, Axis.Z, x, y, z - 1, extent);
        }
    }

    /** Walk the two axes tangent to a face at the resolution of the adjacent leaves. */
    private void visitFace(
            int source, boolean sunlight, Axis normal, int x, int y, int z, int extent) {
        for (int v = 0; v < extent; ) {
            int rowHeight = extent;
            for (int u = 0; u < extent; ) {
                int neighbor =
                        switch (normal) {
                            case X -> at(x, y + u, z + v);
                            case Y -> at(x + u, y, z + v);
                            case Z -> at(x + u, y + v, z);
                        };
                if (neighbor < 0) return; // The whole face lies outside the volume.
                int neighborSize = side(neighbor);
                // Even an opaque leaf limits the step. A smaller neighbor may be open.
                rowHeight = Math.min(rowHeight, neighborSize);
                u += Math.min(extent, neighborSize);
                int opacity = opacity(material[neighbor]);
                if (opacity == 255) continue;
                int loss = Math.max(1, (extent + neighborSize) / 2) * (opacity == 0 ? 1 : 3);
                if (transferLight(source, neighbor, loss, sunlight)) offer(neighbor);
            }
            v += rowHeight;
        }
    }

    private boolean transferLight(int source, int neighbor, int loss, boolean sunlight) {
        if (sunlight) return spread(sky, source, neighbor, loss);
        // Evaluate all channels even if the first one changes.
        return spread(red, source, neighbor, loss)
                | spread(green, source, neighbor, loss)
                | spread(blue, source, neighbor, loss);
    }

    private boolean spread(short[] channel, int i, int j, int loss) {
        int value = channel[i] - loss;
        if (value <= channel[j]) return false;
        channel[j] = (short) value;
        return true;
    }

    /** Return a negative packed color or a zero-based offset into the child buffer. */
    private static int packNode(
            SparseVoxelOctree nodes, int[] colors, ArrayList<Integer> packed,
            int x, int y, int z, int size) {
        int node = nodes.uniform(x, y, z, size);
        if (node != -1) return colors[node & LEAF_ID_MASK];

        int half = size / 2;
        int[] children = new int[8];
        for (int octant = 0; octant < children.length; octant++) {
            int childX = x + ((octant & 1) != 0 ? half : 0);
            int childY = y + ((octant & 2) != 0 ? half : 0);
            int childZ = z + ((octant & 4) != 0 ? half : 0);
            children[octant] = packNode(nodes, colors, packed, childX, childY, childZ, half);
        }

        if (shareLeafColor(children)) return children[0];
        int offset = packed.size();
        for (int child : children) packed.add(child);
        return offset;
    }

    private static boolean shareLeafColor(int[] children) {
        int first = children[0];
        if (first >= 0) return false;
        for (int i = 1; i < children.length; i++)
            if (children[i] != first) return false;
        return true;
    }

    public float[] sample(int a, int b, int c) {
        return sample(a + .5f, b + .5f, c + .5f);
    }

    /** Exact same nearest-cell / sparse-leaf lookup as the fragment shader. */
    public float[] sample(float x, float y, float z) {
        return Arrays.copyOf(sampleLighting(x, y, z), 3);
    }

    /** RGB local light plus outdoor visibility, including fractional voxel leaves. */
    public float[] sampleLighting(float worldX, float worldY, float worldZ) {
        float localX = worldX - x, localY = worldY - y, localZ = worldZ - z;
        if (localX < 0 || localY < 0 || localZ < 0
                || localX >= width || localY >= height || localZ >= length)
            return separateSky ? new float[4] : new float[] {.24f, .32f, .45f, 1};

        int cellX = (int) localX, cellY = (int) localY, cellZ = (int) localZ;
        int cellIndex = index(cellX, cellY, cellZ);
        int root = roots[cellIndex];
        if (root == 0) return sampleUniformCell(cellIndex);
        return sampleFineCell(root, localX - cellX, localY - cellY, localZ - cellZ);
    }

    private float[] sampleUniformCell(int cellIndex) {
        int offset = cellIndex * 4;
        return new float[] {
            (rgba[offset] & 255) / 127f,
            (rgba[offset + 1] & 255) / 127f,
            (rgba[offset + 2] & 255) / 127f,
            ((rgba[offset + 3] & 255) - 128) / 127f
        };
    }

    private float[] sampleFineCell(int root, float fx, float fy, float fz) {
        // Positive roots use one-based offsets. Negative values already encode a leaf.
        int node = root > 0 ? root - 1 : root;
        for (int depth = 0; node >= 0 && depth < 5; depth++) {
            fx *= 2;
            fy *= 2;
            fz *= 2;
            int child = (fx >= 1 ? 1 : 0) | (fy >= 1 ? 2 : 0) | (fz >= 1 ? 4 : 0);
            fx %= 1;
            fy %= 1;
            fz %= 1;
            node = fine[node + child];
        }
        return new float[] {
            (node & 255) / 127f,
            (node >> 8 & 255) / 127f,
            (node >> 16 & 255) / 127f,
            (node >>> 24 & 127) / 127f
        };
    }
}
