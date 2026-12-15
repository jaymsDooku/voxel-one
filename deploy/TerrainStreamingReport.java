import dev.jayms.*;
import dev.jayms.net.*;
import dev.jayms.net.model.ModelLibrary;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import org.joml.Matrix4f;
import org.lwjgl.opengl.GL;
import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.opengl.GL33.*;

/** Opt-in context-thread replay of distant terrain generation and uploads, without scene draws. */
public class TerrainStreamingReport {
    private static final long SEED=748291;
    private static final int VERSION=Integer.getInteger("generator",3);
    private final World world;
    private final DistantTerrainRenderer renderer;
    private final PrintWriter csv;
    private final long baseline=Mesh.estimatedResidentBytes();
    private final List<Long> updates=new ArrayList<>();
    private long maxAge,maxCover,maxUpload,peakResident,peakReady;
    private int frame;

    private TerrainStreamingReport(World world,DistantTerrainRenderer renderer,PrintWriter csv) {
        this.world=world;
        this.renderer=renderer;
        this.csv=csv;
        csv.println("frame,phase,x,z,update_ns,cover_ns,build_ns,upload_ns,uploaded_bytes,wanted,resident,selected,"
                +"deferred,pending,oldest_job_ns,oldest_admission_frames,camera_step,temp_roots,missing_blocks2,"
                +"gpu_resident,gpu_reserved,gpu_staging,cpu_cache,cpu_ready,cpu_reserved,cpu_scratch,"
                +"evictions,cancellations,failures,duplicate_peak");
    }

    private static void check(boolean pass,String message) {
        if (!pass) throw new AssertionError(message);
    }

    private DistantTerrainRenderer.Stats tick(String phase,int x,int z) throws Exception {
        glfwPollEvents();
        long start=System.nanoTime();
        renderer.update(world,x+.5f,z+.5f);
        long elapsed=System.nanoTime()-start;
        updates.add(elapsed);
        var t=renderer.stats();
        var s=t.streaming();
        maxAge=Math.max(maxAge,s.oldestAdmittedFrames());
        maxCover=Math.max(maxCover,s.coverNanos());
        maxUpload=Math.max(maxUpload,t.uploadNanos());
        peakResident=Math.max(peakResident,t.bytes());
        peakReady=Math.max(peakReady,s.cpuReady());
        frame++;
        csv.println(frame+","+phase+","+x+","+z+","+elapsed+","+s.coverNanos()+","+t.lastBuildNanos()+","
                +t.uploadNanos()+","+t.uploadBytes()+","+t.wanted()+","+t.resident()+","+t.selected()+","
                +t.deferred()+","+t.pending()+","+s.oldestNanos()+","+s.oldestAdmittedFrames()+","+s.cameraStep()+","
                +s.provisional()+","+s.missingArea()+","+t.bytes()+","+s.gpuReserved()+","+s.gpuStage()+","
                +s.cpuCache()+","+s.cpuReady()+","+s.cpuReserved()+","+s.cpuScratch()+","+s.evictions()+","
                +s.cancelled()+","+s.failures()+","+s.duplicatePeak());
        check(s.missingArea()==0 && s.cameraStep()>0,"Missing cut at "+frame);
        check(Mesh.estimatedResidentBytes()-baseline==t.bytes()+s.gpuStage(),"Unaccounted GL storage");
        check(t.bytes()<=s.gpuReserved() && s.gpuReservedPeak()<=t.maxBytes()
                && s.gpuPeak()<=t.maxBytes() && t.bytes()+s.gpuStage()<=t.maxBytes(),"GPU overflow");
        check(s.cpuPeak()<=s.cpuLimit() && s.cpuCache()+s.cpuReady()+s.cpuReserved()+s.cpuScratch()<=s.cpuLimit(),
                "CPU overflow");
        check(t.uploadBytes()<=2L*1024*1024 && s.failures()==0 && glGetError()==GL_NO_ERROR,"Transfer failed");
        return t;
    }

    private void recover(String phase,int x,int z) throws Exception {
        int first=frame;
        long start=System.nanoTime();
        boolean roots=false,near=false;
        int idle=0;
        while(System.nanoTime()-start<60_000_000_000L) {
            var t=tick(phase,x,z);
            var s=t.streaming();
            if (frame==first+1) mark(phase,"covered",first,start);
            if (!roots && s.provisional()==0) { roots=true;mark(phase,"roots",first,start); }
            if (!near && s.cameraStep()==1) { near=true;mark(phase,"step1",first,start); }
            if (near) check(s.cameraStep()==1,"Camera detail receded");
            idle=t.pending()==0 && s.cpuReserved()==0 && s.cpuScratch()==0 && t.resident()==t.wanted()-t.deferred() ? idle+1 : 0;
            if (idle>=3) {
                check(near && roots && s.oldestAdmittedFrames()==0 && s.cpuReady()==0 && s.gpuStage()==0,
                        "Incomplete or starved admission "+s);
                mark(phase,"admitted",first,start);
                csv.flush();
                return;
            }
            Thread.sleep(2);
        }
        throw new AssertionError("Timed out "+phase+" "+renderer.stats());
    }

    private void mark(String phase,String event,int first,long start) {
        System.out.printf("%s %s frames=%d elapsed_ms=%.2f%n",phase,event,frame-first,(System.nanoTime()-start)/1e6);
    }

    private void run() throws Exception {
        renderer.settings(2048,6,64);
        renderer.screen(new Matrix4f().perspective((float)Math.toRadians(70),16f/9,.05f,8192),1080,false,90);
        recover("cold",0,0);
        for(int i=1;i<=48;i++) { tick("flight",i*16,i*8);Thread.sleep(2); }
        for(int i=47;i>=16;i--) { tick("reverse",i*16,i*8);Thread.sleep(2); }
        recover("turn",256,128);
        long previous=renderer.casterRevision();
        world.setBlock(256,90,128,Blocks.BRICKS);
        var edited=tick("edit",256,128);
        check(renderer.casterRevision()>previous,"No caster invalidation");
        world.setBlock(256,90,128,Blocks.AIR);
        recover("undo",256,128);
        check(renderer.stats().streaming().cancelled()>edited.streaming().cancelled(),
                "Undo did not invalidate pending edit jobs");
        recover("jump",-8192,8192);
        tick("jump-back",0,0);
        recover("jump-again",8192,-8192);
        var t=renderer.stats();
        var s=t.streaming();
        check(t.pressure() && s.evictions()>0 && s.cancelled()>0 && s.duplicatePeak()>0,"Pressure not exercised");
        Collections.sort(updates);
        System.out.printf("frames=%d max_admission_frames=%d max_cover_ms=%.2f max_upload_ms=%.2f "
                +"update_p50_ms=%.2f update_p95_ms=%.2f update_max_ms=%.2f peak_resident=%d peak_ready=%d%n",
                frame,maxAge,maxCover/1e6,maxUpload/1e6,updates.get(frame/2)/1e6,updates.get(frame*95/100)/1e6,
                updates.get(frame-1)/1e6,peakResident,peakReady);
        System.out.println(s);
    }

    public static void main(String[] args) throws Exception {
        Locale.setDefault(Locale.ROOT);
        check(glfwInit(),"GLFW unavailable");
        glfwWindowHint(GLFW_CONTEXT_VERSION_MAJOR,3);
        glfwWindowHint(GLFW_CONTEXT_VERSION_MINOR,3);
        glfwWindowHint(GLFW_OPENGL_PROFILE,GLFW_OPENGL_CORE_PROFILE);
        glfwWindowHint(GLFW_VISIBLE,GLFW_FALSE);
        long window=glfwCreateWindow(320,180,"Streaming",0,0);
        check(window!=0,"GL 3.3 context unavailable");
        glfwMakeContextCurrent(window);
        GL.createCapabilities();
        System.out.println("revision="+System.getProperty("revision","unspecified")+" renderer="+glGetString(GL_RENDERER)
                +" version="+glGetString(GL_VERSION)+" seed="+SEED+" V"+VERSION
                +" projection=1080p70deg y=90 radius=2048 error=6 cache_MiB=64 sleep_ms=2");
        long bytes=Mesh.estimatedResidentBytes();
        try (var world=new World(SEED,new ModelLibrary(),VERSION);
             var renderer=new DistantTerrainRenderer(SEED,VERSION);
             var csv=new PrintWriter(Files.newBufferedWriter(Path.of(args[0])))) {
            new TerrainStreamingReport(world,renderer,csv).run();
            check(!csv.checkError(),"CSV write failed");
        } finally {
            glfwDestroyWindow(window);
            glfwTerminate();
        }
        check(bytes==Mesh.estimatedResidentBytes(),"Mesh leak");
    }
}
