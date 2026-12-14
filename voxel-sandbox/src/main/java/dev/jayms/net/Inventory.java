package dev.jayms.net;

import java.io.*;
import java.util.Map;

/** Exactly 36 slots: slots 0..8 are the hotbar. No client supplies item counts. */
public final class Inventory {
    public static final int SIZE = 36, HOTBAR = 9, STACK = 64;
    private final int[] types = new int[SIZE], counts = new int[SIZE];

    public int type(int slot) {
        return types[slot];
    }

    public int count(int slot) {
        return counts[slot];
    }

    /** Fill matching stacks before empty slots, returning any amount that did not fit. */
    public int add(int type, int amount) {
        if (!Items.valid(type) || type == Blocks.AIR || amount < 0)
            throw new IllegalArgumentException();
        int limit = Items.stackLimit(type);
        for (int slot = 0; slot < SIZE && amount > 0; slot++) {
            if (types[slot] != type) continue;
            int added = Math.min(limit - counts[slot], amount);
            counts[slot] += added;
            amount -= added;
        }
        for (int slot = 0; slot < SIZE && amount > 0; slot++) {
            if (counts[slot] != 0) continue;
            types[slot] = type;
            counts[slot] = Math.min(limit, amount);
            amount -= counts[slot];
        }
        return amount;
    }

    public boolean hasSpace(int type) {
        if (type == 0 || !Items.valid(type)) return false;
        for (int i = 0; i < SIZE; i++)
            if (counts[i] == 0 || types[i] == type && counts[i] < Items.stackLimit(type))
                return true;
        return false;
    }

    public boolean take(int slot, int type) {
        if (slot < 0 || slot >= HOTBAR || types[slot] != type || counts[slot] == 0) return false;
        removeFromSlot(slot, 1);
        return true;
    }

    private void removeFromSlot(int slot, int amount) {
        counts[slot] -= amount;
        if (counts[slot] == 0) types[slot] = Blocks.AIR;
    }

    /** Merge equal stacks into the destination. Otherwise exchange the two slots. */
    public void swap(int source, int destination) {
        if (source < 0
                || destination < 0
                || source >= SIZE
                || destination >= SIZE
                || source == destination) return;
        int type = types[source];
        int count = counts[source];
        if (type != Blocks.AIR && type == types[destination]) {
            int moved = Math.min(Items.stackLimit(type) - counts[destination], count);
            counts[destination] += moved;
            removeFromSlot(source, moved);
            return;
        }
        types[source] = types[destination];
        counts[source] = counts[destination];
        types[destination] = type;
        counts[destination] = count;
    }

    public void write(DataOutputStream out) throws IOException {
        for (int i = 0; i < SIZE; i++) {
            out.writeByte(types[i]);
            out.writeByte(counts[i]);
        }
    }

    public static Inventory read(DataInputStream in) throws IOException {
        return read(in, true);
    }

    public static Inventory read(DataInputStream in, boolean itemFormat) throws IOException {
        Inventory inventory = new Inventory();
        for (int i = 0; i < SIZE; i++) {
            int t = in.readUnsignedByte(), n = in.readUnsignedByte();
            if ((!itemFormat && t >= Items.STICKS)
                    || !Items.valid(t)
                    || n > Items.stackLimit(t)
                    || (t == 0) != (n == 0)) throw new IOException("Invalid inventory");
            inventory.types[i] = t;
            inventory.counts[i] = n;
        }
        return inventory;
    }

    public int countType(int type) {
        int count = 0;
        for (int i = 0; i < SIZE; i++) if (types[i] == type) count += counts[i];
        return count;
    }

    /** Check every ingredient before removing any items. */
    public boolean consume(Map<Integer, Integer> required) {
        for (var ingredient : required.entrySet()) {
            int type = ingredient.getKey();
            int amount = ingredient.getValue();
            if (type == Blocks.AIR
                    || !Items.valid(type)
                    || amount <= 0
                    || countType(type) < amount) {
                return false;
            }
        }
        for (var ingredient : required.entrySet()) {
            int type = ingredient.getKey();
            int remaining = ingredient.getValue();
            for (int slot = 0; slot < SIZE && remaining > 0; slot++) {
                if (types[slot] != type) continue;
                int used = Math.min(remaining, counts[slot]);
                removeFromSlot(slot, used);
                remaining -= used;
            }
        }
        return true;
    }

    public Inventory copy() {
        Inventory copy = new Inventory();
        System.arraycopy(types, 0, copy.types, 0, SIZE);
        System.arraycopy(counts, 0, copy.counts, 0, SIZE);
        return copy;
    }
}
