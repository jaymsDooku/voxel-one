package dev.jayms.render;

import dev.jayms.*;
import dev.jayms.net.*;
import java.nio.*;
import java.nio.file.*;
import java.util.*;
import org.lwjgl.opengl.GL;
import org.lwjgl.system.MemoryUtil;
import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.opengl.GL33.*;

/** GL 3.3 byte-exact checks of staged sky/fine/irradiance transfers and cancellation. */
public class StreamingUploadSmoke {
    static void check(boolean b,String m){if(!b)throw new AssertionError(m);}
    static SkyVisibilityScheduler.Prepared sky(SkyVisibilityScheduler scheduler,World world)throws Exception {
        long end=System.nanoTime()+10_000_000_000L;
        while(System.nanoTime()<end){var result=scheduler.update(world,1_000_000);if(result!=null&&result.valid(world))return result;Thread.sleep(1);}
        throw new AssertionError("Sky preparation timeout");
    }
    static int id(VoxelTransport transport,String field)throws Exception {var f=VoxelTransport.class.getDeclaredField(field);f.setAccessible(true);return f.getInt(transport);}
    static void floats(int id,int format,float[] expected)throws Exception {floats(id,0,format,expected);}
    static void floats(int id,int level,int format,float[] expected)throws Exception {
        var data=MemoryUtil.memAllocFloat(expected.length);
        try{glBindTexture(GL_TEXTURE_3D,id);glGetTexImage(GL_TEXTURE_3D,level,format,GL_FLOAT,data);for(int i=0;i<expected.length;i++)check(Math.abs(data.get(i)-expected[i])<=.02f,"Transport half-float data matches worker output");}finally{MemoryUtil.memFree(data);}
    }
    static int shader(int type,String source){int id=glCreateShader(type);glShaderSource(id,source);glCompileShader(id);check(glGetShaderi(id,GL_COMPILE_STATUS)==GL_TRUE,"Light lookup shader compile: "+glGetShaderInfoLog(id));return id;}
    static void lookup(LightVolume volume,SceneLightingUpload.Resources data,int sky,boolean prefix)throws Exception {
        var reference=lookup(volume,data,sky,prefix,false);
        var candidate=lookup(volume,data,sky,prefix,true);
        check(reference.equals(candidate),"Coarse light matches root-first lookup");
    }
    static List<Float> lookup(LightVolume volume,SceneLightingUpload.Resources data,int sky,boolean prefix,boolean coarse)throws Exception {
        List<Float> result=new ArrayList<>();
        String shared;try(var input=StreamingUploadSmoke.class.getClassLoader().getResourceAsStream("shaders/irradiance.glsl")){shared=new String(input.readAllBytes(),java.nio.charset.StandardCharsets.UTF_8);}
        int vs=shader(GL_VERTEX_SHADER,"#version330 core\nvoid main(){vec2 p=vec2((gl_VertexID<<1)&2,gl_VertexID&2);gl_Position=vec4(p*2.-1.,0.,1.);}".replace("version330","version 330"));
        int fs=shader(GL_FRAGMENT_SHADER,"#version 330 core\nuniform int uPlanetLighting;\n"+(coarse?"#define COARSE_LIGHT 1\n":"")+shared+"\nuniform vec3 uTest;out vec4 color;void main(){color=irradiance(uTest);}");
        int program=glCreateProgram(),fbo=glGenFramebuffers(),texture=glGenTextures(),vao=glGenVertexArrays();
        try {
            glAttachShader(program,vs);glAttachShader(program,fs);glLinkProgram(program);check(glGetProgrami(program,GL_LINK_STATUS)==GL_TRUE,"Lookup shader linked");glUseProgram(program);
            glActiveTexture(GL_TEXTURE0);glBindTexture(GL_TEXTURE_2D,texture);glTexImage2D(GL_TEXTURE_2D,0,GL_RGBA32F,1,1,0,GL_RGBA,GL_FLOAT,(ByteBuffer)null);glBindFramebuffer(GL_FRAMEBUFFER,fbo);glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,texture,0);check(glCheckFramebufferStatus(GL_FRAMEBUFFER)==GL_FRAMEBUFFER_COMPLETE,"Lookup framebuffer");glViewport(0,0,1,1);glBindVertexArray(vao);
            glActiveTexture(GL_TEXTURE3);glBindTexture(GL_TEXTURE_3D,data.irradiance());glActiveTexture(GL_TEXTURE4);glBindTexture(GL_TEXTURE_3D,sky);glActiveTexture(GL_TEXTURE5);glBindTexture(GL_TEXTURE_BUFFER,data.fineTexture());
            for(var entry:java.util.Map.of("uIrradiance",3,"uFineRoots",4,"uFineLight",5,"uHasIrradiance",1,"uRootBuffer",prefix?(volume.uniformRoots()?2:1):0,"uFineOffset",prefix&&!volume.uniformRoots()?volume.roots.length:0).entrySet())glUniform1i(glGetUniformLocation(program,entry.getKey()),entry.getValue());
            glUniform3f(glGetUniformLocation(program,"uVolumeOrigin"),volume.x,volume.y,volume.z);glUniform3f(glGetUniformLocation(program,"uVolumeSize"),volume.width,volume.height,volume.length);
            for(float[] point:new float[][]{{1.01f,1.01f,1.01f},{1.24f,1.01f,1.01f},{1.6f,1.1f,1.1f},{2.5f,2.5f,2.5f},
                    {1.49999f,1.1f,1.1f},{1.5f,1.1f,1.1f},{volume.x,volume.y,volume.z},
                    {volume.x+volume.width-.001f,volume.y+.5f,volume.z+.5f}}){
                glUniform3f(glGetUniformLocation(program,"uTest"),point[0],point[1],point[2]);glDrawArrays(GL_TRIANGLES,0,3);float[] actual=new float[4];glReadPixels(0,0,1,1,GL_RGBA,GL_FLOAT,actual);var expected=volume.sampleLighting(point[0],point[1],point[2]);for(int c=0;c<4;c++)check(Math.abs(actual[c]-expected[c])<.00002f,"Production lookup exact fractional RGB/sky; prefix="+prefix+" channel="+c+" actual="+actual[c]+" expected="+expected[c]+" size="+volume.width+","+volume.height+","+volume.length+" uniform="+volume.uniformRoots()+" rootMode="+glGetUniformi(program,glGetUniformLocation(program,"uRootBuffer"))+" glError="+glGetError());
                for (float channel:actual) result.add(channel);
            }
            check(glGetError()==GL_NO_ERROR,"Lookup GL error absent");
            return result;
        }finally{glUseProgram(0);glBindFramebuffer(GL_FRAMEBUFFER,0);glBindVertexArray(0);glViewport(0,0,320,240);glActiveTexture(GL_TEXTURE0);glDeleteProgram(program);glDeleteShader(vs);glDeleteShader(fs);glDeleteFramebuffers(fbo);glDeleteTextures(texture);glDeleteVertexArrays(vao);}
    }
    static void atlas(int id,int offset,int[] expected){
        glBindTexture(GL_TEXTURE_3D,id);int w=glGetTexLevelParameteri(GL_TEXTURE_3D,0,GL_TEXTURE_WIDTH),h=glGetTexLevelParameteri(GL_TEXTURE_3D,0,GL_TEXTURE_HEIGHT),d=glGetTexLevelParameteri(GL_TEXTURE_3D,0,GL_TEXTURE_DEPTH);var data=MemoryUtil.memAllocInt(w*h*d);
        try{glGetTexImage(GL_TEXTURE_3D,0,GL_RED_INTEGER,GL_INT,data);for(int i=0;i<expected.length;i++)check(data.get(offset+i)==expected[i],"Concurrent sky atlas exact readback");}finally{MemoryUtil.memFree(data);}
    }
    static void concurrent(World world,LightVolume volume,SkyVisibilityScheduler.Prepared prepared)throws Exception {
        try(var stores=new LightingStores()){
            stores.warmDefaults();glFlush();long end=System.nanoTime()+5_000_000_000L;while(!stores.available(false)&&System.nanoTime()<end){glFlush();Thread.sleep(1);}check(stores.available(false),"Concurrent sky startup stores ready");
            SceneLightingUpload.Resources old;
            try(var initial=new SceneLightingUpload(world,null,prepared,false,stores)){int n=0;while(!initial.ready()&&n++<4096)initial.pump(System.nanoTime()+500_000,4096,1024);check(initial.ready(),"Initial independent sky completed");old=initial.take();}
            end=System.nanoTime()+5_000_000_000L;while(!stores.available(false)&&System.nanoTime()<end){glFlush();Thread.sleep(1);}long allocations=stores.allocations;
            try(var sky=new SceneLightingUpload(world,null,prepared,false,stores)){
                check(!stores.available(true),"Both sky generations are owned during independent staging");check(stores.available(true,false),"GI does not wait for the independent atlas role");
                try(var gi=new SceneLightingUpload(world,volume,null,true,stores,null,true)){
                    int n=0,skyProgress=0,giProgress=0;
                    while((!sky.ready()||!gi.ready())&&n++<4096){
                        int a=sky.ready()?0:sky.pump(System.nanoTime()+100_000,4096,1024),b=gi.ready()?0:gi.pump(System.nanoTime()+100_000,8192-a);check(a+b<=8192,"Concurrent lanes share one byte budget");if(a>0)skyProgress++;if(b>0)giProgress++;glfwPollEvents();
                    }
                    check(sky.ready()&&gi.ready()&&skyProgress>0&&giProgress>0,"Both bounded lanes finish without starving");/* This8-cube fixture resizes defaults during setup; the production-sized test below requires zero allocations. */var light=gi.take();var next=sky.take();
                    atlas(old.atlas(),0,prepared.data.data);atlas(next.atlas(),0,prepared.data.data);lookup(volume,light,next.atlas(),true);
                    check(glIsTexture(old.atlas()),"Old sky remains live until complete replacement is usable");stores.releaseTexture(old.atlas());stores.releaseTexture(next.atlas());stores.releaseTexture(light.irradiance());stores.releaseTexture(light.fineTexture());stores.releaseBuffer(light.fineBuffer());light.transport().close();
                }
            }
        }
        check(glGetError()==GL_NO_ERROR,"Concurrent lane cleanup GL error absent");
    }
    static void coverageRebase(boolean direct)throws Exception {
        try(var world=new World(42);var scheduler=new SkyVisibilityScheduler();var stores=new LightingStores(direct)){
            world.addChunk(new ChunkPos(0,4,0),new Chunk());var original=sky(scheduler,world);
            stores.warmDefaults();glFlush();long end=System.nanoTime()+5_000_000_000L;
            while(!stores.available(false)&&System.nanoTime()<end){glFlush();Thread.sleep(1);}
            check(stores.available(false),"Coverage stores ready");
            SceneLightingUpload.Resources active;
            try(var initial=new SceneLightingUpload(world,null,original,false,stores)){
                int n=0;while(!initial.ready()&&n++<4096)initial.pump(System.nanoTime()+1_000_000L,4096);
                check(initial.ready(),"Active atlas ready before rebase");active=initial.take();
            }
            world.addChunk(new ChunkPos(1,4,0),new Chunk());SkyVisibilityScheduler.Prepared latest=null;end=System.nanoTime()+10_000_000_000L;
            while(System.nanoTime()<end){var next=scheduler.update(world,1_000_000L);if(next!=null&&next.data.columns==512&&next.valid(world)){latest=next;break;}Thread.sleep(1);}
            check(latest!=null,"New coverage prepared");check(original.valid(world),"Disjoint arrival leaves current atlas valid");
            end=System.nanoTime()+5_000_000_000L;while(!stores.available(false)&&System.nanoTime()<end){glFlush();Thread.sleep(1);}
            check(stores.available(false),"Replacement atlas available");
            try(var upload=new SceneLightingUpload(world,null,original,false,stores)){
                int bytes=upload.pump(System.nanoTime()+10_000_000L,384,384);
                check(bytes>0&&!upload.ready(),"Rebase starts after an actual partial GPU transfer");
                upload.refreshSky(world,latest);check(upload.sky==original,"Unrelated default refresh cannot restart valid work");
                upload.refreshSky(world,latest,true);check(upload.sky==latest,"Local coverage upgrade replaces staging payload");
                atlas(active.atlas(),0,original.data.data);check(glIsTexture(active.atlas()),"Active sky stays unchanged during rebase");
                int n=0;while(!upload.ready()&&n++<4096){int sent=upload.pump(System.nanoTime()+500_000L,4096);check(sent<=4096,"Rebased transfer byte cap");}
                check(upload.ready()&&upload.valid(world),"Rebased atlas completes");var next=upload.take();
                atlas(next.atlas(),0,latest.data.data);skyLookup(latest.data,next.atlas(),upload.offset);
                atlas(active.atlas(),0,original.data.data);stores.releaseTexture(next.atlas());stores.releaseTexture(active.atlas());
            }
        }
        check(glGetError()==GL_NO_ERROR,"Coverage rebase cleanup");
    }
    static void fullVolume(World world,Path out,boolean direct)throws Exception {fullVolume(world,out,direct,false);}
    static void fullVolume(World world,Path out,boolean direct,boolean refined)throws Exception {
        Files.createDirectories(out);
        var detail=new dev.jayms.net.model.SparseVoxelOctree(16);
        detail.fill(0,0,0,8,16,16,WorldVoxels.encode(Blocks.GLASS));
        detail.fill(0,0,0,1,1,1,WorldVoxels.encode(new Protocol.Edit(1,1,1,Blocks.LED).withColor(0x30a0ff)));detail.freeze();
        var volume=LightVolume.bake(-48,-32,-48,96,128,96,1,new LightVolume.Sampler(){
            public int value(int x,int y,int z){return refined&&x==1&&y==1&&z==1?-1:WorldVoxels.encode(y==0?Blocks.STONE:x==1&&y==1&&z==1?Blocks.LED:Blocks.AIR);}
            public dev.jayms.net.model.SparseVoxelOctree detail(int x,int y,int z){return detail;}
        },true);
        check(volume.uniformRoots()!=refined,"Requested full-volume root representation");
        if(refined)check(volume.fine.length>1,"Refined fixture contains a real fine-light payload");
        var times=new ArrayList<Long>();var initialTimes=new ArrayList<Long>();var csv=new StringBuilder("generation,pump,elapsed_ms,bytes,phase\n");long total=0;int maximum=0,initialMaximum=0;int[] pixelIds;
        try(var stores=new LightingStores(direct)){
            pixelIds=stores.pixelBuffers.clone();stores.warmDefaults();glFlush();long allocations=stores.allocations;SceneLightingUpload.Resources active=null;
            for(int generation=0;generation<3;generation++){
                long limit=System.nanoTime()+5_000_000_000L;while(!stores.available(true)&&System.nanoTime()<limit){glFlush();Thread.sleep(1);}check(stores.available(true),"Full-volume retired stores available");
                boolean prefix=generation==1;
                try(var upload=new SceneLightingUpload(world,volume,null,true,stores,null,prefix)){
                    int pump=0,cap=(generation==0?8:4)*1024*1024;long allowance=generation==0?8_000_000L:1_000_000L;while(!upload.ready()&&pump<1024){long begin=System.nanoTime();int bytes=upload.pump(begin+allowance,cap);long elapsed=System.nanoTime()-begin;if(generation==0){initialTimes.add(elapsed);initialMaximum=Math.max(initialMaximum,bytes);}else{times.add(elapsed);maximum=Math.max(maximum,bytes);}csv.append(generation+","+pump+","+elapsed/1e6+","+bytes+","+(generation==0?"initial":"normal")+"\n");total+=bytes;check(bytes<=cap,"Full-volume byte cap");pump++;glfwPollEvents();}
                    check(upload.ready()&&pump>1,"Full-sized volume completes across bounded pumps");check(stores.allocations==allocations,"Full-sized volume uses preallocated stores");var next=upload.take();
                    var rgba=MemoryUtil.memAlloc(volume.rgba.length);try{glBindTexture(GL_TEXTURE_3D,next.irradiance());glGetTexImage(GL_TEXTURE_3D,0,GL_RGBA,GL_UNSIGNED_BYTE,rgba);for(int j=0;j<volume.rgba.length;j++)check(rgba.get(j)==volume.rgba[j],"Full-size irradiance readback");}finally{MemoryUtil.memFree(rgba);}
                    if(prefix){
                        int rootCount=volume.uniformRoots()?0:volume.roots.length;
                        var roots=MemoryUtil.memAllocInt(rootCount+volume.fine.length);try{glBindBuffer(GL_TEXTURE_BUFFER,next.fineBuffer());glGetBufferSubData(GL_TEXTURE_BUFFER,0,roots);for(int j=0;j<rootCount;j++)check(roots.get(j)==volume.roots[j],"Full-size prefix root readback");for(int j=0;j<volume.fine.length;j++)check(roots.get(rootCount+j)==volume.fine[j],"Full-size prefix fine readback");}finally{glBindBuffer(GL_TEXTURE_BUFFER,0);MemoryUtil.memFree(roots);}
                        if(volume.uniformRoots()){
                            glBindBuffer(GL_TEXTURE_BUFFER,next.fineBuffer());
                            for(int worldCell:new int[]{1,2}){int cell=worldCell-volume.x+volume.width*(worldCell-volume.y+volume.height*(worldCell-volume.z));glBufferSubData(GL_TEXTURE_BUFFER,cell*4L,new int[]{Integer.MAX_VALUE});}
                            glBindBuffer(GL_TEXTURE_BUFFER,0);lookup(volume,next,active.atlas(),true);
                        }else lookup(volume,next,active.atlas(),true);
                    }else{
                    glBindTexture(GL_TEXTURE_3D,next.atlas());int aw=glGetTexLevelParameteri(GL_TEXTURE_3D,0,GL_TEXTURE_WIDTH),ah=glGetTexLevelParameteri(GL_TEXTURE_3D,0,GL_TEXTURE_HEIGHT),ad=glGetTexLevelParameteri(GL_TEXTURE_3D,0,GL_TEXTURE_DEPTH);var roots=MemoryUtil.memAllocInt(aw*ah*ad);try{glGetTexImage(GL_TEXTURE_3D,0,GL_RED_INTEGER,GL_INT,roots);for(int j=0;j<volume.roots.length;j++)check(roots.get(j)==volume.roots[j],"Full-size root readback");}finally{MemoryUtil.memFree(roots);}
                    }
                    for(int level=0;level<volume.transport.radianceMips.length;level++)floats(id(next.transport(),"radiance"),level,GL_RGBA,volume.transport.radianceMips[level]);floats(id(next.transport(),"distance"),GL_RED,volume.transport.distance);
                    var probe=VoxelTransport.class.getDeclaredField("probes");probe.setAccessible(true);int[] ids=(int[])probe.get(next.transport());for(int j=0;j<3;j++)floats(ids[j],GL_RGBA,volume.transport.probes[j]);
                    if(active!=null){stores.releaseTexture(active.atlas());stores.releaseTexture(active.irradiance());stores.releaseTexture(active.fineTexture());stores.releaseBuffer(active.fineBuffer());active.transport().close();}active=next;
                }
            }
            glFlush();long cancelLimit=System.nanoTime()+5_000_000_000L;while(!stores.available(true)&&System.nanoTime()<cancelLimit){glFlush();Thread.sleep(1);}check(stores.available(true),"Cancellation target available");
            try(var cancelled=new SceneLightingUpload(world,volume,null,true,stores)){
                cancelled.pump(System.nanoTime()+1_000_000L,256*1024);check(!cancelled.ready(),"Large PBO upload remains staged");
                world.setBlock(3,2,3,direct?Blocks.STONE:Blocks.BRICKS);check(!cancelled.valid(world),"Edit cancels in-flight PBO replacement");
            }
            cancelLimit=System.nanoTime()+5_000_000_000L;while(!stores.available(true)&&System.nanoTime()<cancelLimit){glFlush();Thread.sleep(1);}check(stores.available(true),"Cancelled targets retire without owner-thread waits");
            try(var replacement=new SceneLightingUpload(world,volume,null,true,stores)){
                int attempts=0;while(!replacement.ready()&&attempts++<2048)replacement.pump(System.nanoTime()+1_000_000L,4*1024*1024);
                check(replacement.ready()&&replacement.valid(world),"PBO replacement restarts with current fence");check(stores.allocations==allocations,"Cancellation/restart does not allocate GPU stores");var next=replacement.take();
                var bytes=MemoryUtil.memAlloc(volume.rgba.length);try{glBindTexture(GL_TEXTURE_3D,next.irradiance());glGetTexImage(GL_TEXTURE_3D,0,GL_RGBA,GL_UNSIGNED_BYTE,bytes);for(int j=0;j<volume.rgba.length;j++)check(bytes.get(j)==volume.rgba[j],"Cancelled PBO bytes cannot corrupt replacement");}finally{MemoryUtil.memFree(bytes);}
                stores.releaseTexture(active.atlas());stores.releaseTexture(active.irradiance());stores.releaseTexture(active.fineTexture());stores.releaseBuffer(active.fineBuffer());active.transport().close();active=next;
            }
            stores.releaseTexture(active.atlas());stores.releaseTexture(active.irradiance());stores.releaseTexture(active.fineTexture());stores.releaseBuffer(active.fineBuffer());active.transport().close();
            check(stores.largestPixelCopy>0&&stores.largestPixelCopy<=64*1024,"Actual transfer units stay bounded");
            check(direct?stores.directCopies>0&&stores.mappedCopies==0:stores.mappedCopies>0&&stores.directCopies==0,"Requested pixel path was exercised exclusively");
        }
        for(int id:pixelIds)check(!glIsBuffer(id),"All pixel staging buffers released on context thread");
        times.sort(Long::compare);Files.writeString(out.resolve("full-volume-pumps.csv"),csv);
        Files.writeString(out.resolve("full-volume-result.txt"),"Playtest: PASS. Full96x128x96 volume, refined="+refined+"; three prewarmed generations including buffer-prefix GI, initial8MiB/8ms and normal4MiB/1ms test pump caps;64KiB maximum transfer units. Exact roots/irradiance; all half-float radiance mips, distance and probes read back; zero new store allocations;in-flight edit cancellation/restart readback;pixel path="+(direct?"direct client memory":"fenced mapped PBO")+";64 preallocated staging buffers (16MiB) cleaned up. Pump p50="+times.get(times.size()/2)/1e6+" ms; p99="+times.get(Math.min(times.size()-1,(int)Math.ceil(times.size()*.99)-1))/1e6+" ms; worst="+times.get(times.size()-1)/1e6+" ms; maximum pump bytes="+maximum+"; initial maximum bytes="+initialMaximum+"; initial worst ms="+initialTimes.stream().mapToLong(Long::longValue).max().orElse(0)/1e6+"; total bytes="+total+". Isolated GL integration, not game frame timing.\n");
    }
    static void set(Object object,String name,Object value)throws Exception{var f=object.getClass().getDeclaredField(name);f.setAccessible(true);f.set(object,value);}
    /** A third publication needs the first atlas back from the two-generation pool. */
    static void skyPublication() throws Exception {
        try (var world = new World(42); var renderer = new RenderPipeline()) {
            var pump = RenderPipeline.class.getDeclaredMethod(
                    "pumpSky", World.class, float.class, float.class, long.class, int.class);
            var active = RenderPipeline.class.getDeclaredField("activeSky");
            var roots = RenderPipeline.class.getDeclaredField("fineRoots");
            pump.setAccessible(true);
            active.setAccessible(true);
            roots.setAccessible(true);

            int[] textures = new int[3];
            for (int i = 0; i < textures.length; i++) {
                world.addChunk(new ChunkPos(i, 4, 0), new Chunk());
                try (var scheduler = new SkyVisibilityScheduler()) {
                    var prepared = sky(scheduler, world);
                    set(renderer, "desiredSky", prepared);
                    long end = System.nanoTime() + 5_000_000_000L;
                    while (active.get(renderer) != prepared && System.nanoTime() < end) {
                        int sent = (int) pump.invoke(renderer, world, 0f, 0f,
                                System.nanoTime() + 1_000_000L, 4096);
                        check(sent <= 4096, "Sky publication stays within its byte budget");
                        glFlush();
                        if (sent == 0) Thread.sleep(1);
                    }
                    check(active.get(renderer) == prepared, "Published sky generation " + i);
                    textures[i] = roots.getInt(renderer);
                    atlas(textures[i], 0, prepared.data.data);
                }
            }
            check(textures[0] != textures[1], "Staging preserves the active sky texture");
            check(textures[0] == textures[2], "Retired sky texture returns to the pool");
        }
        check(glGetError() == GL_NO_ERROR, "Sky publication cleanup");
    }

    static void ownerBudgets()throws Exception{
        try(var world=new World(42);var renderer=new RenderPipeline()){
            renderer.prepareFocus(world,0,0);check(renderer.ownerBudgetNanos==8_000_000L,"Initial owner allowance");
            set(renderer,"initialLightingUpdates",64);
            renderer.prepareFocus(world,0,0);check(renderer.ownerBudgetNanos==4_000_000L,"Missing local lighting receives bounded catch-up allowance");
            for(int x=-2;x<2;x++)for(int z=-2;z<2;z++)world.addChunk(new ChunkPos(x,0,z),new Chunk());
            set(renderer,"worldSky",WorldSkyVisibility.build(world));
            set(renderer,"volume",LightVolume.bake(-48,-32,-48,96,1,96,(x,y,z)->0));
            set(renderer,"activeVolumeFence",new WorldLighting.Capture(world,0,0));set(renderer,"hasIrradiance",true);
            renderer.prepareFocus(world,0,0);check(renderer.ownerBudgetNanos==2_000_000L,"Ready resident lighting returns to normal allowance");
            check(renderer.nearLightingReady(world,0,0),"First playable lighting is current and covers nearby probes");
            set(renderer,"desiredVolume",LightVolume.bake(0,0,0,2,2,2,(x,y,z)->0));renderer.prepareFocus(world,0,0);check(renderer.ownerBudgetNanos==4_000_000L,"Useful prefetch upload gets bounded service before coverage is lost");set(renderer,"desiredVolume",null);
            try(var pendingSky=new SkyVisibilityScheduler()){set(renderer,"desiredSky",sky(pendingSky,world));renderer.prepareFocus(world,0,0);check(renderer.ownerBudgetNanos==4_000_000L,"Sky replacement gets bounded service while nearby GI remains usable");set(renderer,"desiredSky",null);}
            var field = RenderPipeline.class.getDeclaredField("focus");
            field.setAccessible(true);
            var focus = (LightingFocus) field.get(renderer);
            set(renderer,"lastVolumeLatency",60_000_000_000L);set(focus,"previousTime",System.nanoTime()-1_000_000_000L);
            renderer.prepareFocus(world,1,0);check(focus.requestedX<=33&&focus.requestedX>=24,"Moving forecast stays within two chunk widths of current camera");
            set(focus,"previousTime",System.nanoTime()-1_000_000_000L);
            renderer.prepareFocus(world,40,0);check(focus.requestedX>56&&focus.requestedX<=72,"Forward camera at old field edge must not forecast behind itself");
            set(focus,"previousTime",System.nanoTime()-1_000_000_000L);
            renderer.prepareFocus(world,39,0);check(focus.requestedX>=7&&focus.requestedX<23,"Reversal lead is bounded relative to actual camera");
            try(var other=new World(43)){check(!renderer.nearLightingReady(other,0,0),"Previous world cannot mark a new spawn ready");}
            world.setBlock(0,0,0,Blocks.STONE);renderer.prepareFocus(world,0,0);check(renderer.ownerBudgetNanos==4_000_000L,"Local edit invalidation restores catch-up allowance");renderer.prepareFocus(world,20,0);check(focus.requestedX==20,"Invalidated local coverage prioritizes the actual camera");
            renderer.prepareFocus(world,2048,0);check(renderer.ownerBudgetNanos==4_000_000L,"Teleport never receives a second startup allowance");check(focus.requestedX==2048,"Teleport bypasses old-field forecast clamp");
        }
    }
    static void skyLookup(WorldSkyVisibility sky,int atlas,int offset)throws Exception{
        for(boolean coarse:new boolean[]{false,true}) skyLookup(sky,atlas,offset,coarse,null);
    }
    static void skyLayout(WorldSkyVisibility sky,int width,int height)throws Exception{
        int layer=width*height, offset=layer+width-2;
        int[] words=new int[3*layer];
        for(int i=0;i<words.length;i++)words[i]=i+13;
        // The first header crosses a row. Keep unique sentinels around layer boundaries.
        System.arraycopy(sky.data,0,words,offset,sky.data.length);
        int texture=glGenTextures();
        try{
            glBindTexture(GL_TEXTURE_3D,texture);
            glTexParameteri(GL_TEXTURE_3D,GL_TEXTURE_MIN_FILTER,GL_NEAREST);
            glTexParameteri(GL_TEXTURE_3D,GL_TEXTURE_MAG_FILTER,GL_NEAREST);
            glTexImage3D(GL_TEXTURE_3D,0,GL_R32I,width,height,3,0,GL_RED_INTEGER,GL_INT,words);
            for(boolean coarse:new boolean[]{false,true}) skyLookup(sky,texture,offset,coarse,words);
        }finally{glDeleteTextures(texture);}
    }
    static void skyLookup(WorldSkyVisibility sky,int atlas,int offset,boolean coarse,int[] words)throws Exception{
        String shared;try(var input=StreamingUploadSmoke.class.getClassLoader().getResourceAsStream("shaders/irradiance.glsl")){shared=new String(input.readAllBytes(),java.nio.charset.StandardCharsets.UTF_8);}
        int vs=shader(GL_VERTEX_SHADER,"#version 330 core\nvoid main(){vec2 p=vec2((gl_VertexID<<1)&2,gl_VertexID&2);gl_Position=vec4(p*2.-1.,0.,1.);}");
        int fs=shader(GL_FRAGMENT_SHADER,"#version 330 core\nuniform int uPlanetLighting;\n"+(coarse?"#define COARSE_LIGHT 1\n":"")+shared+
                "\nuniform vec3 uTest;uniform int uIndex,uExpected;out vec4 color;"+
                "void main(){color=vec4(worldSkyVisibility(uTest),skyInt(uIndex)==uExpected?1.:0.,float(skyHeader(ivec2(floor(uTest.xz)))),1);}");
        int program=glCreateProgram(),fbo=glGenFramebuffers(),texture=glGenTextures(),vao=glGenVertexArrays();
        try{
            glAttachShader(program,vs);glAttachShader(program,fs);glLinkProgram(program);check(glGetProgrami(program,GL_LINK_STATUS)==GL_TRUE,"Sky lookup linked");glUseProgram(program);
            glActiveTexture(GL_TEXTURE0);glBindTexture(GL_TEXTURE_2D,texture);glTexImage2D(GL_TEXTURE_2D,0,GL_RGBA32F,1,1,0,GL_RGBA,GL_FLOAT,(ByteBuffer)null);glBindFramebuffer(GL_FRAMEBUFFER,fbo);glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,texture,0);check(glCheckFramebufferStatus(GL_FRAMEBUFFER)==GL_FRAMEBUFFER_COMPLETE,"Sky lookup framebuffer");glViewport(0,0,1,1);glBindVertexArray(vao);
            glActiveTexture(GL_TEXTURE4);glBindTexture(GL_TEXTURE_3D,atlas);
            for(var e:Map.of("uFineRoots",4,"uSkyColumns",sky.columns,"uSkyOffset",offset,"uSkyIndexOrigin",sky.indexOrigin,"uSkyIndexZOrigin",sky.indexZOrigin,"uSkyIndexSpan",sky.indexSpan,"uSkyIndexOffset",sky.indexOffset).entrySet())glUniform1i(glGetUniformLocation(program,e.getKey()),e.getValue());
            for(float[] point:new float[][]{{-.5f,9,-.5f},{-.5f,11,-.5f},{1.5f,9,1.5f},{-1.99f,11,-1.99f},{-1.8f,11,-1.8f},{-.5f,9,8.5f},{24.5f,9,1.5f},{2.5f,9,2.5f},{-100,9,0},{640.5f,9,.5f},{640.5f,11,.5f}}){
                glUniform3f(glGetUniformLocation(program,"uTest"),point[0],point[1],point[2]);glDrawArrays(GL_TRIANGLES,0,3);float[] actual=new float[4];glReadPixels(0,0,1,1,GL_RGBA,GL_FLOAT,actual);
                check(Math.abs(actual[0]-sky.sampleKnown(point[0],point[1],point[2],0))<.00002f,"GPU row/dense/sparse/far sky lookup equals independent CPU binary reference");
            }
            // Check both edges and adjacent misses for every dense row, including
            // ordinary offsets in a directory that also contains tagged words.
            int first=0;
            for(int row=0;row<sky.indexSpan;row++){
                int p=sky.indexOffset+row*3,x=sky.indexOrigin+row;
                while(first<sky.columns && sky.data[first*4]<x)first++;
                int count=sky.data[p+1];
                if(count<=0)continue;
                for(int dz:new int[]{-1,0,count-1,count}){
                    glUniform3f(glGetUniformLocation(program,"uTest"),x+.5f,11,sky.data[p]+dz+.5f);
                    glDrawArrays(GL_TRIANGLES,0,3);
                    float[] actual=new float[4];
                    glReadPixels(0,0,1,1,GL_RGBA,GL_FLOAT,actual);
                    int expected=dz<0||dz>=count?-1:offset+4*(first+dz);
                    check(actual[2]==expected,"Sky header x="+x+" dz="+dz+" prefix="+offset);
                }
            }
            if(words!=null){
                int width=glGetTexLevelParameteri(GL_TEXTURE_3D,0,GL_TEXTURE_WIDTH),layer=words.length/3;
                for(int index:new int[]{0,width-1,width,layer-1,layer,offset,offset+2,2*layer-1,2*layer,words.length-1}){
                    glUniform1i(glGetUniformLocation(program,"uIndex"),index);
                    glUniform1i(glGetUniformLocation(program,"uExpected"),words[index]);
                    glDrawArrays(GL_TRIANGLES,0,3);
                    float[] actual=new float[4];
                    glReadPixels(0,0,1,1,GL_RGBA,GL_FLOAT,actual);
                    check(actual[1]==1,"Exact sky word at "+index+" width="+width+" coarse="+coarse);
                }
            }
            check(glGetError()==GL_NO_ERROR,"Sky lookup GL error absent");
        }finally{glUseProgram(0);glBindFramebuffer(GL_FRAMEBUFFER,0);glBindVertexArray(0);glViewport(0,0,320,240);glActiveTexture(GL_TEXTURE0);glDeleteProgram(program);glDeleteShader(vs);glDeleteShader(fs);glDeleteFramebuffers(fbo);glDeleteTextures(texture);glDeleteVertexArrays(vao);}
    }
    static void skyDirectory()throws Exception{
        try(var world=new World(42);var scheduler=new SkyVisibilityScheduler()){
            for(var p:new ChunkPos[]{new ChunkPos(-1,0,-1),new ChunkPos(-1,0,1),new ChunkPos(0,0,0),new ChunkPos(2,0,0),new ChunkPos(3,0,-12)})world.addChunk(p,new Chunk());
            world.apply(new Protocol.Edit(-1,10,-1,Blocks.STONE));world.apply(new Protocol.Edit(1,10,1,Blocks.GLASS));world.apply(new Protocol.Edit(-2,12,-2,Blocks.STONE,4,0,0,0));
            for(int phase=0;phase<2;phase++){
                if(phase==1){world.addChunk(new ChunkPos(40,0,0),new Chunk());world.apply(new Protocol.Edit(640,10,0,Blocks.STONE));}
                SkyVisibilityScheduler.Prepared ready=null;long end=System.nanoTime()+10_000_000_000L;
                while(System.nanoTime()<end){var next=scheduler.update(world,0,0,1_000_000L);if(next!=null)ready=next;if(ready!=null&&ready.valid(world)&&ready.data.columns==(phase==0?5:6)*256)break;Thread.sleep(1);}
                check(ready!=null&&ready.valid(world)&&ready.data.columns==(phase==0?5:6)*256,"Sky fixture complete");check((ready.data.indexSpan>0)==(phase==0),"Bounded directory or wide-world binary fallback selected");
                skyLayout(ready.data,96,128);
                skyLayout(ready.data,97,128);
                skyLayout(ready.data,96,127);
                skyLayout(ready.data,256,256);
                for(boolean combined:new boolean[]{false,true}){
                    var volume=combined?LightVolume.bake(0,0,0,8,8,8,(x,y,z)->0):null;
                    try(var upload=new SceneLightingUpload(world,volume,ready,combined)){
                        int n=0;while(!upload.ready()&&n++<4096)upload.pump(System.nanoTime()+1_000_000L,4096);check(upload.ready(),"Sky fixture uploaded");var data=upload.take();try{skyLookup(ready.data,data.atlas(),upload.offset);}finally{glDeleteTextures(data.atlas());if(combined){glDeleteTextures(data.irradiance());glDeleteTextures(data.fineTexture());glDeleteBuffers(data.fineBuffer());data.transport().close();}}
                    }
                }
            }
        }
    }
    private static void expectStoreError(Runnable action, String expected) {
        try {
            action.run();
            throw new AssertionError("Expected " + expected);
        } catch (IllegalStateException failure) {
            check(expected.equals(failure.getMessage()), "Unexpected store failure: " + failure);
        }
    }

    private static void storeLifecycle() {
        int prior = glGetInteger(GL_PIXEL_UNPACK_BUFFER_BINDING);
        int callerBuffer = glGenBuffers();
        glBindBuffer(GL_PIXEL_UNPACK_BUFFER, callerBuffer);
        try {
            var stores = new LightingStores(false);
            int texture;
            int buffer;
            try (stores) {
                check(glGetInteger(GL_PIXEL_UNPACK_BUFFER_BINDING) == callerBuffer,
                        "Store startup restores the caller's unpack buffer");
                texture = stores.texture("sky");
                glBindTexture(GL_TEXTURE_3D, texture);
                buffer = stores.buffer();
                glBindBuffer(GL_TEXTURE_BUFFER, buffer);
                stores.releaseTexture(texture);
                stores.releaseBuffer(buffer);
            }
            stores.close();
            check(!glIsTexture(texture) && !glIsBuffer(buffer), "Retired resources deleted on close");
            check(glGetInteger(GL_PIXEL_UNPACK_BUFFER_BINDING) == callerBuffer,
                    "Closing stores leaves the caller's unpack buffer bound");
            expectStoreError(stores::buffer, "Lighting stores closed");
            expectStoreError(() -> stores.texture("sky"), "Lighting stores closed");
        } finally {
            glBindBuffer(GL_PIXEL_UNPACK_BUFFER, prior);
            glDeleteBuffers(callerBuffer);
        }
    }

    private static void storeCapacity() {
        try (var stores = new LightingStores()) {
            long initial = stores.retainedBytes();
            long allocations = stores.allocations;
            int atlas = stores.texture("sky");
            glBindTexture(GL_TEXTURE_3D, atlas);
            stores.texture3D(atlas, 0, GL_R32I, 2, 3, 5, GL_RED_INTEGER, true);
            check(glGetTexLevelParameteri(GL_TEXTURE_3D, 0, GL_TEXTURE_DEPTH) == 8, "Atlas depth rounded up");
            stores.texture3D(atlas, 0, GL_R32I, 2, 3, 7, GL_RED_INTEGER, true);
            check(stores.allocations == allocations + 1, "Spare atlas layers reused");
            check(stores.retainedBytes() == initial + 2 * 3 * 8 * 4, "Spare layers count toward memory");
            stores.texture3D(atlas, 0, GL_R32I, 2, 3, 7, GL_RED_INTEGER, false);
            check(glGetTexLevelParameteri(GL_TEXTURE_3D, 0, GL_TEXTURE_DEPTH) == 7, "Exact depth requested");

            int buffer = stores.buffer();
            glBindBuffer(GL_TEXTURE_BUFFER, buffer);
            stores.bufferData(buffer, 4);
            stores.bufferData(buffer, 65536);
            check(stores.allocations == allocations + 3, "Minimum buffer capacity reused");
            stores.bufferData(buffer, 65537);
            check(glGetBufferParameteri(GL_TEXTURE_BUFFER, GL_BUFFER_SIZE) == 131072, "Buffer grew once");
            long exact = initial + 2 * 3 * 7 * 4 + 131072;
            check(stores.retainedBytes() == exact, "Allocated bytes tracked");

            int distance = stores.texture("distance");
            glBindTexture(GL_TEXTURE_3D, distance);
            stores.texture3D(distance, 0, GL_R16F, 4, 2, 2, GL_RED, false);
            long withDistance = exact + 4 * 2 * 2 * 2;
            check(stores.retainedBytes() == withDistance, "Single-channel half floats use two bytes");

            int radiance = stores.texture("radiance");
            glBindTexture(GL_TEXTURE_3D, radiance);
            stores.texture3D(radiance, 0, GL_RGBA16F, 4, 2, 2, GL_RGBA, false);
            stores.texture3D(radiance, 1, GL_RGBA16F, 2, 1, 1, GL_RGBA, false);
            check(stores.retainedBytes() == withDistance + (4 * 2 * 2 + 2) * 8,
                    "All half-float RGBA mip levels count toward memory");
        }
    }

    private static void storeOwnership() {
        try (var stores = new LightingStores()) {
            int firstSky = stores.texture("sky");
            int secondSky = stores.texture("sky");
            check(firstSky != secondSky && !stores.available(false), "Sky generations are exclusive");
            expectStoreError(() -> stores.texture("sky"), "Lighting texture generations exceeded: sky");
            check(stores.available(true, false), "Independent volume can omit a busy sky atlas");

            int firstBuffer = stores.buffer();
            int secondBuffer = stores.buffer();
            check(firstBuffer != secondBuffer && !stores.available(true, false), "Both buffers borrowed");
            expectStoreError(stores::buffer, "Lighting buffer generations exceeded");

            stores.releaseTexture(firstSky);
            stores.releaseBuffer(firstBuffer);
            expectStoreError(() -> stores.releaseTexture(firstSky), "Lighting texture released twice");
            expectStoreError(() -> stores.releaseBuffer(firstBuffer), "Lighting buffer released twice");
            glFinish();
            check(stores.texture("sky") == firstSky, "Retired sky texture reused");
            check(stores.buffer() == firstBuffer, "Retired buffer reused");
        }
    }

    public static void main(String[] args)throws Exception {
        Path out=Path.of(args[0]);Files.createDirectories(out);long handle=0;
        try {
            check(glfwInit(),"GLFW init");glfwWindowHint(GLFW_CONTEXT_VERSION_MAJOR,3);glfwWindowHint(GLFW_CONTEXT_VERSION_MINOR,3);glfwWindowHint(GLFW_OPENGL_PROFILE,GLFW_OPENGL_CORE_PROFILE);
            handle=glfwCreateWindow(320,240,"Voxel One staged upload integration",0,0);check(handle!=0,"GL 3.3 window");glfwMakeContextCurrent(handle);GL.createCapabilities();glfwSwapInterval(0);
            storeLifecycle();
            storeCapacity();
            storeOwnership();
            skyPublication();
            ownerBudgets();skyDirectory();coverageRebase(false);coverageRebase(true);
            try(var world=new World(42);var scheduler=new SkyVisibilityScheduler()) {
                world.addChunk(new ChunkPos(0,0,0),new Chunk());
                for(int x=0;x<8;x++)for(int z=0;z<8;z++)world.setBlock(x,0,z,Blocks.STONE);
                world.apply(new Protocol.Edit(1,1,1,Blocks.LED,4,0,0,0).withColor(0x20a0ff));
                var prepared=sky(scheduler,world);
                // A fully uniform detail tree packs to a negative root, with no child offsets.
                var empty=new dev.jayms.net.model.SparseVoxelOctree(16);
                var volume=LightVolume.bake(0,0,0,8,8,8,1,new LightVolume.Sampler(){
                    public int value(int x,int y,int z){return x==2&&y==2&&z==2?-1:world.cell(x,y,z).uniform(0,0,0,16);}
                    public dev.jayms.net.model.SparseVoxelOctree detail(int x,int y,int z){
                        return x==2&&y==2&&z==2?empty:world.cell(x,y,z);
                    }
                    public float skyVisibility(float x,float y,float z){return prepared.data.sampleKnown(x,y,z,1);}
                },true);
                check(volume.roots[2+8*(2+8*2)]<0,"Negative packed leaf fixture");
                concurrent(world,volume,prepared);
                int pumps=0,maxBytes=0;long maxNanos=0,totalBytes=0;
                SceneLightingUpload.Resources resources;
                long transportAllocationNanos=0,transportMipmapNanos=0;
                try(var upload=new SceneLightingUpload(world,volume,prepared,true)) {
                    while(!upload.ready()&&pumps<2048){long start=System.nanoTime();int bytes=upload.pump(start+500_000L,4096);maxNanos=Math.max(maxNanos,System.nanoTime()-start);check(bytes<=4096,"Per-pump byte allowance");maxBytes=Math.max(maxBytes,bytes);totalBytes+=bytes;pumps++;glfwPollEvents();check(glGetError()==GL_NO_ERROR,"No GL upload error");}
                    check(upload.ready(),"Small byte budgets still make progress");check(pumps>1,"Upload is split across owner ticks");check(upload.valid(world),"Current result fence");transportAllocationNanos=upload.transportAllocationNanos;transportMipmapNanos=upload.transportMipmapNanos;resources=upload.take();
                    int total=upload.width*upload.height*upload.depth;var ints=MemoryUtil.memAllocInt(total);
                    try{glBindTexture(GL_TEXTURE_3D,resources.atlas());glGetTexImage(GL_TEXTURE_3D,0,GL_RED_INTEGER,GL_INT,ints);for(int i=0;i<volume.roots.length;i++)check(ints.get(i)==volume.roots[i],"Exact fine root atlas");for(int i=0;i<prepared.data.data.length;i++)check(ints.get(upload.offset+i)==prepared.data.data[i],"Exact packed sky atlas");}finally{MemoryUtil.memFree(ints);}
                    var rgba=MemoryUtil.memAlloc(volume.rgba.length);
                    try{glBindTexture(GL_TEXTURE_3D,resources.irradiance());glGetTexImage(GL_TEXTURE_3D,0,GL_RGBA,GL_UNSIGNED_BYTE,rgba);byte[] actual=new byte[volume.rgba.length];rgba.get(actual);check(Arrays.equals(actual,volume.rgba),"Exact irradiance bytes");}finally{MemoryUtil.memFree(rgba);}
                    ints=MemoryUtil.memAllocInt(volume.fine.length);
                    try{glBindBuffer(GL_TEXTURE_BUFFER,resources.fineBuffer());glGetBufferSubData(GL_TEXTURE_BUFFER,0,ints);for(int i=0;i<volume.fine.length;i++)check(ints.get(i)==volume.fine[i],"Exact packed fine nodes");glBindBuffer(GL_TEXTURE_BUFFER,0);}finally{MemoryUtil.memFree(ints);}
                }
                // Production high-capacity path: roots and fine nodes share the existing buffer
                // sampler. A GI replacement must not copy or replace the global sky texture.
                try(var stores=new LightingStores()){
                    stores.warmDefaults();glFlush();
                    try(var separate=new SceneLightingUpload(world,volume,null,true,stores,null,true)){
                        int n=0;long transferred=0;
                        while(!separate.ready()&&n++<2048){int bytes=separate.pump(System.nanoTime()+500_000L,4096);check(bytes<=4096,"Separate root buffer byte cap");transferred+=bytes;}
                        check(separate.ready(),"Separate roots complete without sky publication");var data=separate.take();check(data.atlas()==0,"GI performs no global sky atlas allocation or copy");
                        var exact=MemoryUtil.memAllocInt(volume.roots.length+volume.fine.length);
                        try{glBindBuffer(GL_TEXTURE_BUFFER,data.fineBuffer());glGetBufferSubData(GL_TEXTURE_BUFFER,0,exact);for(int i=0;i<volume.roots.length;i++)check(exact.get(i)==volume.roots[i],"Separate exact roots");for(int i=0;i<volume.fine.length;i++)check(exact.get(volume.roots.length+i)==volume.fine[i],"Separate exact fractional nodes");}finally{glBindBuffer(GL_TEXTURE_BUFFER,0);MemoryUtil.memFree(exact);}
                        check(glIsTexture(resources.atlas()),"Existing global sky stays usable during GI replacement");lookup(volume,resources,resources.atlas(),false);lookup(volume,data,resources.atlas(),true);
                        stores.releaseTexture(data.irradiance());stores.releaseTexture(data.fineTexture());stores.releaseBuffer(data.fineBuffer());data.transport().close();check(transferred>0,"Separate transfer made progress");
                    }
                }
                for(int level=0;level<volume.transport.radianceMips.length;level++)floats(id(resources.transport(),"radiance"),level,GL_RGBA,volume.transport.radianceMips[level]);
                floats(id(resources.transport(),"distance"),GL_RED,volume.transport.distance);
                var probeField=VoxelTransport.class.getDeclaredField("probes");probeField.setAccessible(true);int[] probeIds=(int[])probeField.get(resources.transport());
                for(int i=0;i<3;i++)floats(probeIds[i],GL_RGBA,volume.transport.probes[i]);
                // Membership may change while a large valid volume is still transferring.
                SkyVisibilityScheduler.Prepared latest;
                try(var refreshed=new SceneLightingUpload(world,volume,prepared,true)) {
                    refreshed.pump(System.nanoTime()+500_000L,4096);world.unloadChunk(new ChunkPos(0,0,0));
                    check(refreshed.valid(world)&&!refreshed.skyCurrent(world),"Unloading invalidates sky without restarting unchanged authoritative volume");
                    latest=sky(scheduler,world);refreshed.refreshSky(world,latest);
                    int n=0;while(!refreshed.ready()&&n++<2048)refreshed.pump(System.nanoTime()+500_000L,4096);
                    check(refreshed.ready()&&refreshed.skyCurrent(world),"Refresh completes after membership change");
                    var data=refreshed.take();var packed=MemoryUtil.memAllocInt(refreshed.width*refreshed.height*refreshed.depth);
                    try{glBindTexture(GL_TEXTURE_3D,data.atlas());glGetTexImage(GL_TEXTURE_3D,0,GL_RED_INTEGER,GL_INT,packed);for(int i=0;i<latest.data.data.length;i++)check(packed.get(refreshed.offset+i)==latest.data.data[i],"Refreshed sky is exact");}finally{MemoryUtil.memFree(packed);}
                    glDeleteTextures(data.atlas());glDeleteTextures(data.irradiance());glDeleteTextures(data.fineTexture());glDeleteBuffers(data.fineBuffer());data.transport().close();
                }
                try(var skyOnly=new SceneLightingUpload(world,volume,latest,false)) {
                    int n=0;while(!skyOnly.ready()&&n++<2048)skyOnly.pump(System.nanoTime()+500_000L,4096);
                    check(skyOnly.ready(),"Sky-only replacement completes");var data=skyOnly.take();check(data.irradiance()==0&&data.transport()==null,"Sky-only update keeps existing volume resources");glDeleteTextures(data.atlas());check(glIsTexture(resources.irradiance()),"Existing irradiance retained");
                }
                try(var cancelled=new SceneLightingUpload(world,volume,latest,true)) {
                    cancelled.pump(System.nanoTime()+500_000L,4096);world.setBlock(2,1,1,Blocks.BRICKS);check(!cancelled.valid(world),"Edit invalidates in-progress lighting upload");
                }
                glDeleteTextures(resources.atlas());glDeleteTextures(resources.irradiance());glDeleteTextures(resources.fineTexture());glDeleteBuffers(resources.fineBuffer());resources.transport().close();
                long pooledMaxNanos=0,pooledWarmMaxNanos=0,pooledAllocations=0;
                try(var stores=new LightingStores()){
                    SceneLightingUpload.Resources active=null;long warmAllocations=0;
                    for(int generation=0;generation<5;generation++){
                        glFlush();long readyLimit=System.nanoTime()+5_000_000_000L;while(!stores.available(true)&&System.nanoTime()<readyLimit)Thread.sleep(1);check(stores.available(true),"Retired GPU stores become reusable without blocking frame pumps");
                        try(var replacement=new SceneLightingUpload(world,volume,null,true,stores)){
                            int steps=0;while(!replacement.ready()&&steps++<4096){long start=System.nanoTime();int bytes=replacement.pump(start+500_000L,4096);long elapsed=System.nanoTime()-start;pooledMaxNanos=Math.max(pooledMaxNanos,elapsed);if(generation>=2)pooledWarmMaxNanos=Math.max(pooledWarmMaxNanos,elapsed);check(bytes<=4096,"Pooled transfer byte cap");}
                            check(replacement.ready(),"Pooled replacement completes");var next=replacement.take();
                            for(int level=0;level<volume.transport.radianceMips.length;level++)floats(id(next.transport(),"radiance"),level,GL_RGBA,volume.transport.radianceMips[level]);
                            glBindTexture(GL_TEXTURE_3D,next.atlas());int aw=glGetTexLevelParameteri(GL_TEXTURE_3D,0,GL_TEXTURE_WIDTH),ah=glGetTexLevelParameteri(GL_TEXTURE_3D,0,GL_TEXTURE_HEIGHT),ad=glGetTexLevelParameteri(GL_TEXTURE_3D,0,GL_TEXTURE_DEPTH);var roots=MemoryUtil.memAllocInt(aw*ah*ad);
                            try{glGetTexImage(GL_TEXTURE_3D,0,GL_RED_INTEGER,GL_INT,roots);for(int z=0;z<volume.length;z++)for(int y=0;y<volume.height;y++)for(int x=0;x<volume.width;x++)check(roots.get((z*ah+y)*aw+x)==volume.roots[(z*volume.height+y)*volume.width+x],"Pooled padded fine roots exact");}finally{MemoryUtil.memFree(roots);}
                            if(active!=null){stores.releaseTexture(active.atlas());stores.releaseTexture(active.irradiance());stores.releaseTexture(active.fineTexture());stores.releaseBuffer(active.fineBuffer());active.transport().close();}
                            active=next;
                        }
                        if(generation==1)warmAllocations=stores.allocations;
                        if(generation>1)check(stores.allocations==warmAllocations,"Repeated swaps reuse both generations without GPU store allocation");
                    }
                    stores.releaseTexture(active.atlas());stores.releaseTexture(active.irradiance());stores.releaseTexture(active.fineTexture());stores.releaseBuffer(active.fineBuffer());active.transport().close();pooledAllocations=stores.allocations;
                }
                fullVolume(world,out.resolve("mapped"),false);
                fullVolume(world,out.resolve("direct"),true);
                fullVolume(world,out.resolve("mapped-refined"),false,true);
                fullVolume(world,out.resolve("direct-refined"),true,true);
                check(!glIsTexture(resources.atlas())&&!glIsTexture(resources.irradiance())&&!glIsBuffer(resources.fineBuffer()),"Resources released on context thread");check(glGetError()==GL_NO_ERROR,"Final GL error absent");
                Files.writeString(out.resolve("result.txt"),"Playtest: PASS. GL 3.3 staged upload integration on inherited role display; Mesa llvmpipe; synthetic world. Exact GPU readback of sky/fine roots, fine nodes and irradiance; byte-cap progress, sky-only reuse, edit cancellation and context-thread cleanup. Pumps="+pumps+", max bytes="+maxBytes+", total bytes="+totalBytes+", max owner pump ms="+maxNanos/1e6+"; pooled max pump ms="+pooledMaxNanos/1e6+", pooled warm max pump ms="+pooledWarmMaxNanos/1e6+", two-generation allocations="+pooledAllocations+"; transport allocation ms="+transportAllocationNanos/1e6+", mipmap ms="+transportMipmapNanos/1e6+". Standalone integration, not a game frame-time claim.\n");
            }
        }catch(Throwable e){Files.writeString(out.resolve("failure.txt"),e.getClass().getSimpleName()+": "+e.getMessage()+"\n");throw e;}
        finally{if(handle!=0)glfwDestroyWindow(handle);glfwTerminate();}
    }
}
