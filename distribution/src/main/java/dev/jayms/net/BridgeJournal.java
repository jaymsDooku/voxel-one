package dev.jayms.net;

import dev.jayms.net.BridgeWire.*;
import dev.jayms.net.Protocol.Edit;
import java.io.*;
import java.util.*;
import java.util.zip.CRC32;

/** One entry per body, regardless of how many chunks contain it. Chunk indexes are derived on load. */
record BridgeJournal(long revision, long tick, long remainder, long lastBody, List<Body> bodies,
                     Map<String,List<Receipt>> accounts) {
    static final int MAX_BODIES=4096, MAX_ACCOUNTS=4096, MAX_RECEIPTS=32;
    private static final int VERSION=1, MAX_BYTES=32<<20;

    record Receipt(Load request, Result result) {}

    record Body(SpanLedger span, boolean sleeping, float dy, float speed) {
        long id() { return span.lastId(); }
    }

    BridgeJournal {
        bodies = List.copyOf(bodies);
        accounts = Map.copyOf(accounts);
    }

    void write(DataOutputStream out) throws IOException {
        var buffer = new ByteArrayOutputStream();
        var data = new DataOutputStream(buffer);
        data.writeInt(VERSION);
        data.writeLong(revision);
        data.writeLong(tick);
        data.writeLong(remainder);
        data.writeLong(lastBody);
        data.writeInt(bodies.size());
        for (var body : bodies) {
            var span = body.span();
            data.writeLong(body.id());
            data.writeBoolean(body.sleeping());
            data.writeFloat(body.dy());
            data.writeFloat(body.speed());
            data.writeByte(span.ticks());
            data.writeByte(span.fall());
            data.writeByte(span.sources().size());
            for (var e : span.sources()) e.write(data);
        }
        data.writeInt(accounts.size());
        for (var entry : new TreeMap<>(accounts).entrySet()) {
            data.writeUTF(entry.getKey());
            data.writeByte(entry.getValue().size());
            for (var receipt : entry.getValue()) {
                var load = receipt.request();
                var result = receipt.result();
                data.writeLong(load.sequence());
                data.writeInt(load.x());
                data.writeInt(load.y());
                data.writeInt(load.z());
                data.writeLong(result.tick());
                data.writeLong(result.body());
                data.writeUTF(result.message());
            }
        }
        byte[] bytes = buffer.toByteArray();
        require(bytes.length <= MAX_BYTES);
        var crc = new CRC32();
        crc.update(bytes);
        out.writeInt(bytes.length);
        out.write(bytes);
        out.writeInt((int)crc.getValue());
    }

    static BridgeJournal read(DataInputStream in, int generator, long expectedRevision) throws IOException {
        int length = in.readInt();
        require(length >= 44 && length <= MAX_BYTES);
        byte[] bytes = new byte[length];
        in.readFully(bytes);
        var crc = new CRC32();
        crc.update(bytes);
        require(in.readInt() == (int)crc.getValue());
        var data = new DataInputStream(new ByteArrayInputStream(bytes));
        require(data.readInt()==VERSION && data.readLong()==expectedRevision);
        long tick=data.readLong(), remainder=data.readLong(), lastBody=data.readLong();
        require(tick>=0 && tick<Long.MAX_VALUE/2 && remainder>=0 && remainder<1_000_000_000L
                && lastBody>=0 && lastBody<=expectedRevision/3);
        var bodies = new ArrayList<Body>();
        var byId = new HashMap<Long,SpanLedger>();
        int count = data.readInt();
        require(count>=0 && count<=MAX_BODIES);
        long previous = 0;
        for (int i=0; i<count; i++) {
            long id=data.readLong();
            int state=data.readUnsignedByte();
            float dy=data.readFloat(), speed=data.readFloat();
            int ticks=data.readUnsignedByte(), fall=data.readUnsignedByte(), size=data.readUnsignedByte();
            require(id>previous && id<=lastBody && (state==1 || state==0 && id==lastBody)
                    && ticks<=tick && size>=3 && size<=SpanLedger.MAX_LENGTH
                    && Float.isFinite(dy) && Float.isFinite(speed));
            previous=id;
            var cells=new ArrayList<Edit>(size);
            for (int j=0; j<size; j++) {
                var e=Edit.read(data);
                require(e.validFor(generator) && e.color()==0);
                cells.add(e);
            }
            try {
                var span=new SpanLedger(id,cells,fall,ticks);
                if (state==1) require(ticks>0 && dy==-fall && speed==0);
                bodies.add(new Body(span,state==1,dy,speed));
                byId.put(id,span);
            } catch (IllegalArgumentException invalid) {
                throw new IOException("Invalid bridge geometry",invalid);
            }
        }
        int owners=data.readInt();
        require(owners>0 && owners<=MAX_ACCOUNTS);
        var accounts=new HashMap<String,List<Receipt>>();
        var accepted=new HashSet<Long>();
        for (int i=0; i<owners; i++) {
            String name=Protocol.readText(data,16);
            int size=data.readUnsignedByte();
            require(AccountStore.validName(name) && AccountStore.normalize(name).equals(name)
                    && !accounts.containsKey(name) && size>0 && size<=MAX_RECEIPTS);
            var receipts=new ArrayList<Receipt>(size);
            long lastSequence=0, lastTick=0;
            for (int j=0; j<size; j++) {
                var request=Load.read(data);
                long at=data.readLong(), body=data.readLong();
                String message=Protocol.readText(data,128);
                require(request.sequence()>lastSequence && at>=lastTick && at<=tick && !message.isBlank()
                        && body>=0 && body<=lastBody && (body==0 || accepted.add(body)));
                if (body>0) {
                    require(new Edit(request.x(),request.y(),request.z(),Blocks.AIR).validFor(generator));
                    var span=byId.get(body);
                    if (span!=null) require(at+span.ticks()<=tick && span.sources().stream()
                            .anyMatch(e -> e.x()==request.x() && e.y()==request.y() && e.z()==request.z()));
                }
                lastSequence=request.sequence();
                lastTick=at;
                receipts.add(new Receipt(request,new Result(at,lastSequence,body,message)));
            }
            accounts.put(name,List.copyOf(receipts));
        }
        require(data.read()==-1);
        return new BridgeJournal(expectedRevision,tick,remainder,lastBody,bodies,accounts);
    }

    private static void require(boolean valid) throws IOException {
        if (!valid) throw new IOException("Invalid bridge journal");
    }
}
