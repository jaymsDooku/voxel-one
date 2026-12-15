package dev.jayms.net.mobile;

import dev.jayms.net.*;
import dev.jayms.net.city.*;
import java.util.*;

/** Whole-block mobile view of the same authoritative terrain and edit stream. */
public final class MobileSnapshot {
    private MobileSnapshot() {}
    public static Map<String,Object> capture(WorldVoxels world, Terrain terrain, Protocol.Pose pose,
            Inventory inventory, int health, CityFrame city, String notice, int radius) {
        var bounds=bounds(terrain,pose,radius);
        var result=live(terrain,pose,inventory,health,city,notice,bounds);
        result.put("cells",cells(world,bounds));
        return result;
    }

    record Bounds(int x0,int x1,int y0,int y1,int z0,int z1) {
        boolean contains(int x,int y,int z) {
            return x>=x0 && x<=x1 && y>=y0 && y<=y1 && z>=z0 && z<=z1;
        }
        boolean intersects(dev.jayms.ChunkPos p) {
            return p.chunkX()>=x0>>4 && p.chunkX()<=x1>>4 && p.chunkY()>=y0>>4
                    && p.chunkY()<=y1>>4 && p.chunkZ()>=z0>>4 && p.chunkZ()<=z1>>4;
        }
        int visits(){return (x1-x0+1)*(y1-y0+1)*(z1-z0+1);}
    }

    static Bounds bounds(Terrain terrain,Protocol.Pose pose,int radius) {
        if(radius<8 || radius>24)throw new IllegalArgumentException("Invalid view radius");
        int cx=(int)Math.floor(pose.x()),cz=(int)Math.floor(pose.z());
        int low=Math.max(Terrain.MIN_Y,Math.min(Terrain.LEGACY_MAX_Y-8,(int)Math.floor(pose.y())-8)), high=Math.min(Terrain.LEGACY_MAX_Y,(int)Math.floor(pose.y())+36);
        return new Bounds(cx-radius,cx+radius,low,high,cz-radius,cz+radius);
    }

    static List<List<Integer>> cells(WorldVoxels world,Bounds b) {
        var cells=new ArrayList<List<Integer>>();
        for(int x=b.x0;x<=b.x1;x++)for(int z=b.z0;z<=b.z1;z++)for(int y=b.y0;y<=b.y1;y++){
            int type=world.type(x,y,z);
            // A subdivided cell uses its center material in the initial whole-block touch client.
            if(type==Blocks.PARTIAL)type=WorldVoxels.decode(world.cell(x,y,z).get(8,8,8));
            if(type!=0)cells.add(List.of(x,y,z,type,WorldVoxels.color(type)&0xffffff));
        }
        return cells;
    }

    // CityFrame is immutable. Encode rows as needed, stopping at the UTF-8 budget.
    static <S,T> List<T> rows(List<S> list,java.util.function.Function<S,T> row) {
        return new AbstractList<>() {
            public int size(){return list.size();}
            public T get(int i){return row.apply(list.get(i));}
        };
    }

    static Map<String,Object> live(Terrain terrain, Protocol.Pose pose, Inventory inventory, int health,
                                   CityFrame city, String notice, Bounds b) {
        var slots=new ArrayList<List<Integer>>();
        for(int i=0;i<Inventory.SIZE;i++)slots.add(List.of(inventory.type(i),inventory.count(i)));
        var result=new LinkedHashMap<String,Object>();
        result.put("schema",1);result.put("game",city.config().city()?"city":"sandbox");result.put("seed",Long.toString(terrain.seed));
        result.put("bounds",List.of(b.x0,b.x1,b.y0,b.y1,b.z0,b.z1));
        result.put("pose",List.of(pose.x(),pose.y(),pose.z(),(float)Math.toRadians(pose.yaw()),(float)Math.toRadians(pose.pitch())));
        result.put("inventory",slots);result.put("health",health);result.put("notice",notice);
        var atmosphere=city.config().atmosphere();
        var values=new ArrayList<Double>();
        for(double v:new double[]{atmosphere.radius(),atmosphere.height(),atmosphere.metresPerBlock(),atmosphere.seaLevel()})values.add(v);
        for(var v:List.of(atmosphere.origin(),atmosphere.up(),atmosphere.molecular(),atmosphere.aerosolScattering(),atmosphere.aerosolExtinction(),atmosphere.absorption())){values.add(v.x());values.add(v.y());values.add(v.z());}
        for(double v:new double[]{atmosphere.molecularScale(),atmosphere.aerosolScale(),atmosphere.absorptionCentre(),atmosphere.absorptionWidth(),atmosphere.anisotropy()})values.add(v);
        for(var v:List.of(atmosphere.groundAlbedo(),atmosphere.solarIrradiance())){values.add(v.x());values.add(v.y());values.add(v.z());}values.add(atmosphere.solarRadius());
        result.put("atmosphere",Map.of("version",1,"enabled",atmosphere.enabled(),"values",values));
        double angle=(city.config().hour(city.elapsed())-6)/24*Math.PI*2;
        double sx=Math.cos(angle),sy=Math.sin(angle),sz=-.35;
        double length=Math.sqrt(sx*sx+sy*sy+sz*sz);
        result.put("sun",List.of(sx/length,sy/length,sz/length));
        if(city.config().city()){
            var c=new LinkedHashMap<String,Object>();c.put("time",city.config().time(city.elapsed()).label());
            c.put("treasury",city.economy().budget());
            c.put("roads",rows(city.roads(),r->List.of(r.x(),r.y(),r.z(),r.type())));
            c.put("buildings",rows(city.buildings(),building->Map.of("id",building.id(),"type",building.type(),"x",building.x(),"y",building.y(),"z",building.z(),"stock",building.stock())));
            c.put("citizens",rows(city.visibleCitizens(),n->Map.of("id",n.id(),"name",n.name(),"x",n.x(),"y",n.y(),"z",n.z(),"activity",n.activity(),"money",n.money(),"hunger",n.hunger())));
            c.put("zonePolygons",rows(city.zones(),zone->Map.of("type",zone.type(),"points",zone.polygon().vertices().stream().map(p->List.of(p.x(),p.z())).toList())));
            c.put("zones",city.zones().size());result.put("city",c);
        }
        return result;
    }
    public static void main(String[] args) throws Exception {
        if(args.length!=1)throw new IllegalArgumentException("Usage: OUTPUT_JSON");
        var terrain=new Terrain(Terrain.DEFAULT_SEED);var world=new WorldVoxels(terrain);
        int y=terrain.surfaceHeight(0,0)+1;var inventory=new Inventory();
        inventory.add(Blocks.DIRT,32);inventory.add(Blocks.STONE,32);inventory.add(Blocks.WOOD,32);inventory.add(Blocks.PLANKS,32);inventory.add(Blocks.GLASS,16);
        var pose=new Protocol.Pose(1,.5f,y,.5f,0,0,0,0,false,0,0,false);
        java.nio.file.Files.writeString(java.nio.file.Path.of(args[0]),Json.write(capture(world,terrain,pose,inventory,20,CityFrame.empty(GameConfig.sandbox()),"",24)));
    }
}
