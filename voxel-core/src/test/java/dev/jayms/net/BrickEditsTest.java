package dev.jayms.net;

import static org.junit.jupiter.api.Assertions.*;
import dev.jayms.net.BrickEdits.Frame;
import dev.jayms.net.Protocol.Edit;
import dev.jayms.net.model.ModelLibrary;
import java.io.*;
import java.nio.ByteBuffer;
import java.util.*;
import org.junit.jupiter.api.Test;

class BrickEditsTest {
    final ModelLibrary models = new ModelLibrary();
    final Edit air = BrickEdits.fine(-1, -17, -16, 0, 0);
    final Edit stone = new Edit(-1,-2,-1,Blocks.STONE);

    byte[] encode(Frame f) throws IOException {
        var bytes = new ByteArrayOutputStream();
        BrickEdits.write(new DataOutputStream(bytes), f, models);
        return bytes.toByteArray();
    }

    Frame read(byte[] bytes, boolean snapshot) throws IOException {
        var in = new DataInputStream(new ByteArrayInputStream(bytes));
        Frame f = BrickEdits.read(in, 6, models, snapshot);
        assertEquals(-1, in.read());
        return f;
    }

    @Test void denseReplayPreservesEveryCellAndSavesBytesIncludingFraming() throws Exception {
        assertEquals(new Edit(-1,-2,-1,0,4,15,15,0), air);
        var history = new WorldVoxels.History();
        var plain = new ByteArrayOutputStream();
        var out = new DataOutputStream(plain);
        out.writeInt(4096);
        for (int i = 0; i < 4096; i++) {
            var e = BrickEdits.fine(-16+(i&15), -32+(i>>4&15), -16+(i>>8),
                    i%3 == 0 ? 0 : Blocks.piece(Blocks.LED,4), i%3 == 0 ? 0 : (i%31)*411);
            WorldVoxels.remember(history,e);
            e.write(out);
        }
        var baseline = Frame.snapshot(6, history);
        byte[] bytes = encode(baseline);
        var decoded = read(bytes,true);
        assertEquals(baseline,decoded);
        assertTrue(bytes.length * 6 < plain.size());
        System.out.println("4096 overrides: legacy bytes=" + plain.size() + " framed bytes=" + bytes.length);
        var a = new WorldVoxels(new Terrain(42,6));
        var b = new WorldVoxels(new Terrain(42,6));
        var in = new DataInputStream(new ByteArrayInputStream(plain.toByteArray()));
        for (int n = in.readInt(); n > 0; n--) a.apply(Edit.read(in));
        decoded.edits().forEach(b::apply);
        var first = a.cell(-1,-2,-1);
        var second = b.cell(-1,-2,-1);
        for (int i=0;i<4096;i++) assertEquals(first.get(i&15,i>>4&15,i>>8),second.get(i&15,i>>4&15,i>>8));
    }

    @Test void highEntropyAndMultiplePages() throws Exception {
        List<Edit> edits = new ArrayList<>();
        for (int i=0;i<BrickEdits.BATCH+1;i++)
            edits.add(BrickEdits.fine(i,0,0,Blocks.piece(Blocks.LED,4),i));
        var frame = new Frame(6,-1,edits.size(),edits);
        assertEquals(frame,read(encode(frame),true));
        assertThrows(IOException.class, () -> encode(Frame.delta(6,0,edits)));
    }

    @Test void revisionFenceAndUndoRestoreAbsentAndOverlappingOverrides() throws Exception {
        var history = new WorldVoxels.History();
        WorldVoxels.remember(history,stone);
        WorldVoxels.remember(history,air);
        var initial = Frame.snapshot(6,history);
        var cursor = new BrickEdits.Cursor(initial);
        var next = Frame.delta(6,2,List.of(stone,new Edit(2,0,3,0)));
        assertTrue(cursor.advance(read(encode(next),false)));
        assertFalse(cursor.advance(next));
        assertThrows(IOException.class, () -> cursor.advance(Frame.delta(6,2,List.of(air,stone))));
        assertThrows(IOException.class, () -> cursor.advance(Frame.delta(6,5,List.of(air))));
        assertThrows(IOException.class, () -> cursor.advance(Frame.delta(3,4,List.of(air))));
        var undo = history.applyBatch(next,6,models);
        assertEquals(4,history.revision());
        assertFalse(history.containsKey(air.key()));
        undo.restore();
        assertEquals(initial.edits(),List.copyOf(history.values()));
        assertEquals(5,history.revision());
        assertThrows(IOException.class,undo::restore);
        var stale = history.applyBatch(Frame.delta(6,5,List.of(stone)),6,models);
        WorldVoxels.remember(history,air);
        assertThrows(IOException.class,stale::restore);
        var before = Frame.snapshot(6,history);
        assertThrows(IOException.class, () -> history.applyBatch(
                Frame.delta(6,7,List.of(stone,new Edit(0,0,0,9))),6,models));
        assertEquals(before,Frame.snapshot(6,history));
    }

    @Test void capacityChecksIncludeCompactionAndEveryBatchPrefix() throws Exception {
        var history = new WorldVoxels.History(2);
        var sibling = BrickEdits.fine(-2,-17,-16,0,0);
        var other = new Edit(3,0,0,0);
        WorldVoxels.remember(history,air);
        WorldVoxels.remember(history,sibling);
        var before = Frame.snapshot(6,history);
        assertFalse(history.canRemember(other));
        assertThrows(IllegalStateException.class, () -> WorldVoxels.remember(history,other));
        assertThrows(IllegalStateException.class, () -> history.put(other.key(),other));
        assertThrows(IOException.class, () -> history.applyBatch(Frame.delta(6,2,List.of(other,stone)),6,models));
        assertEquals(before,Frame.snapshot(6,history));
        assertTrue(history.canRemember(air));
        assertTrue(history.canRemember(stone));
        var undo = history.applyBatch(Frame.delta(6,2,List.of(air,stone,other)),6,models);
        assertEquals(List.of(stone,other),List.copyOf(history.values()));
        undo.restore();
        assertEquals(before.edits(),List.copyOf(history.values()));
        assertEquals(6,history.revision());
    }

    @Test void revisionLimitProtectsUndoAndDirectMutations() throws Exception {
        long max = BrickEdits.MAX_REVISION;
        var history = WorldVoxels.History.restore(new Frame(6,-1,max-1,List.of(stone)),6,models);
        assertThrows(IOException.class, () -> history.applyBatch(Frame.delta(6,max-1,List.of(air,stone)),6,models));
        var undo = history.applyBatch(Frame.delta(6,max-1,List.of(air)),6,models);
        var before = Frame.snapshot(6,history);
        assertEquals(max,before.revision());
        assertThrows(IOException.class,undo::restore);
        assertThrows(IllegalStateException.class, () -> WorldVoxels.remember(history,stone));
        assertThrows(IllegalStateException.class, () -> history.remove(stone.key()));
        assertThrows(IllegalStateException.class,history::clear);
        assertEquals(before,read(encode(Frame.snapshot(6,history)),true));
    }

    @Test void malformedFramesFailClosed() throws Exception {
        var bytes = encode(Frame.delta(6,0,List.of(air,stone)));
        for (int i=0;i<bytes.length;i++) {
            var shortFrame = Arrays.copyOf(bytes,i);
            assertThrows(IOException.class, () -> read(shortFrame,false));
            var corrupt = bytes.clone();
            corrupt[i] ^= 1;
            assertThrows(IOException.class, () -> read(corrupt,false));
        }
        for (int at : new int[]{24,28}) {
            var corrupt = bytes.clone();
            ByteBuffer.wrap(corrupt).putInt(at,Integer.MAX_VALUE);
            assertThrows(IOException.class, () -> read(corrupt,false));
        }
        assertThrows(IOException.class, () -> read(bytes,true));
        assertThrows(IOException.class, () -> encode(Frame.delta(6,0,List.of(new Edit(Integer.MIN_VALUE,0,0,0)))));
    }
}
