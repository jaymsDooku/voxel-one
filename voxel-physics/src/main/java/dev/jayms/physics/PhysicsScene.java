package dev.jayms.physics;

import dev.jayms.*;
import dev.jayms.net.Blocks;
import java.util.*;
import org.joml.Vector3f;

/** Resettable isolated playground. No account, network, terrain save or city state is touched. */
public final class PhysicsScene implements AutoCloseable {
    public final World voxels=new World();public final PhysicsWorld physics=new PhysicsWorld();
    public final Destruction destruction=new Destruction(voxels, physics, PhysicalMaterials.DEFAULTS,
            Destruction.Boundaries.ISOLATED, 8192);
    public final FluidGrid fluid=new FluidGrid(12,6,8);public final ShallowWater shallow=new ShallowWater(12,8);
    public final WaterCoupler water;
    public final FloodThermal thermal;
    public boolean highChannel = true;
    public final WindRig windRig=new WindRig();
    public final Deformable cloth=windRig.cloth;
    private final RegionalWeather weather=new RegionalWeather(RegionalWeather.LAB_SEED);
    public RegionalWeather.Frame front;

    /** Scenes 1–3 retain their independent, uniform wind when leaving the weather lab. */
    Vector3f windAt(Vector3f position) {
        if (scene!=4 && scene!=5) return new Vector3f(physics.wind);
        return front==null ? new Vector3f() : front.wind(position);
    }

    public void toggleWeather() {
        front=front==null || front.tick==RegionalWeather.TICKS ? weather.frame(0) : null;
    }
    public final Deformable soft=Deformable.softBody(new Vector3f(8,5,4),1.4f,.0002f);
    public final ParticleFluid particles=new ParticleFluid();
    public final CharacterController character=new CharacterController(new Vector3f(3,1.01f,10));
    public final VehicleForces.Wheel[] wheels={new VehicleForces.Wheel(),new VehicleForces.Wheel(),new VehicleForces.Wheel(),new VehicleForces.Wheel()};
    public final RigidBody vehicle,platform,door,boat;
    public final float[] erosionHeight=new float[96],erosionWater=new float[96],sediment=new float[96];
    public int detached;public float time;public boolean paused;public int scene=1;public boolean xpbd=true;
    private TruckRoute route;
    public StormRun storm;
    private Crossing crossing;

    public Crossing crossing() {
        if (crossing==null) crossing = new Crossing(Crossing.Mode.OVERLOADED,false,true);
        return crossing;
    }

    public void restartCrossing(Crossing.Mode mode, boolean manual) throws Exception {
        if (crossing!=null) crossing.close();
        crossing = new Crossing(mode,manual,true);
    }

    public void restartStorm(boolean assisted) throws Exception {
        if (storm!=null) storm.close();
        storm=new StormRun(assisted);
    }

    public TruckRoute route() {
        if (route == null) route = new TruckRoute(false);
        return route;
    }

    public PhysicsWorld activeWorld() {
        if (scene==3 && storm!=null) return storm.physics;
        if (scene==6) return crossing().physics;
        return scene==5 ? route().physics : physics;
    }

    public void restartTruck(boolean loaded) { restartTruck(loaded,route!=null && route.rig!=null); }

    public void restartTruck(boolean loaded, boolean towing) { route = new TruckRoute(loaded,towing); }

    public PhysicsScene() {
        voxels.addChunk(new ChunkPos(0,0,0),new Chunk());
        for(int x=0;x<16;x++)for(int z=0;z<16;z++)voxels.setBlock(x,0,z,Blocks.STONE);
        // The lab floor is fixed terrain; only buildings belong to the destruction transaction.
        physics.bodies.add(new RigidBody(new Vector3f(8,.5f,8),new Vector3f(8,.5f,8),0));
        for(int y=1;y<=4;y++)destruction.place(new VoxelStructures.Cell(7,y,7),Blocks.PLANKS,y==1);
        for(int x=5;x<=9;x++)for(int z=5;z<=9;z++)destruction.place(new VoxelStructures.Cell(x,5,z),Blocks.BRICKS,false);
        // Independent anchored column is a regression guard for collapse propagation.
        for(int y=1;y<=3;y++)destruction.place(new VoxelStructures.Cell(12,y,12),Blocks.STONE,y==1);
        platform=new RigidBody(new Vector3f(3,1.3f,12),new Vector3f(1.5f,.2f,1.2f),0);platform.kinematic=true;physics.bodies.add(platform);
        RigidBody hingeBase=new RigidBody(new Vector3f(11,3,3),new Vector3f(.1f),0);hingeBase.layer=2;hingeBase.mask=0;physics.bodies.add(hingeBase);
        door=new RigidBody(new Vector3f(12,3,3),new Vector3f(1,1.5f,.15f),5);door.layer=2;door.mask=0;physics.bodies.add(door);
        physics.joints.add(new Constraints.Hinge(hingeBase,door,new Vector3f(),new Vector3f(-1,0,0),new Vector3f(0,1,0)));
        door.angularVelocity.y=.6f;
        RigidBody last=hingeBase;
        for(int i=0;i<5;i++) {RigidBody b=new RigidBody(new Vector3f(10-i,5,3),new Vector3f(.15f),1);b.layer=2;physics.bodies.add(b);physics.joints.add(new Constraints.Distance(last,b,1.2f,.0001f,true));last=b;}
        RigidBody spring=new RigidBody(new Vector3f(11,5,5),new Vector3f(.3f),1);spring.layer=2;physics.bodies.add(spring);physics.joints.add(new Constraints.Spring(hingeBase,spring,2,30,5));
        RigidBody trigger=new RigidBody(new Vector3f(3,2,10),new Vector3f(1,1,1),0);trigger.trigger=true;trigger.layer=4;physics.bodies.add(trigger);
        vehicle=new RigidBody(new Vector3f(7,2.1f,11),new Vector3f(1,.4f,1.8f),1200);vehicle.friction=.8f;vehicle.layer=8;physics.bodies.add(vehicle);
        boat=new RigidBody(new Vector3f(12,3,6),new Vector3f(.8f,.3f,.6f),500);
        boat.layer=16;
        boat.inverseInertia.zero(); // Upright lab float, guided against rotation.
        physics.bodies.add(boat);
        for (int y=0;y<6;y++) for (int z=0;z<8;z++) for (int x=0;x<12;x++) {
            int i=fluid.index(x,y,z);
            fluid.solid[i]=x==3;
            fluid.water[i]=x>3 ? (y==0 ? 1 : y==1 ? .9f : 0) : 0;
        }
        Arrays.fill(shallow.depth,.9f);
        Arrays.fill(shallow.bed,1.6f);
        water = new WaterCoupler(fluid,new WaterCoupler.Origin(4,1,2),
                shallow,new WaterCoupler.Origin(16,1,2),chunk->true);
        for (int y=1;y<=3;y++) for (int z=4;z<8;z++) water.outlet(y,z);
        thermal=new FloodThermal(fluid,water,PhysicalMaterials.DEFAULTS);
        for(int z=0;z<8;z++)for(int x=0;x<12;x++){int i=z*12+x;erosionHeight[i]=x<6?2:0;erosionWater[i]=x<4?.5f:0;}
        for(int x=0;x<4;x++)for(int y=0;y<3;y++)for(int z=0;z<3;z++)particles.add(new Vector3f(9+x*.32f,3+y*.32f,7+z*.32f));
    }
    public void toggleChannel() {
        highChannel = !highChannel;
        Arrays.fill(shallow.bed, highChannel ? 1.6f : -.6f);
    }

    public void destroySupport(){detached+=destruction.destroy(new VoxelStructures.Cell(7,1,7));}
    public void explode(){detached+=destruction.explosion(new Vector3f(7,3,7),1.8f,8);}
    public StructuralLoads.Demand lastFailure;

    public void fracture() {
        var top = new VoxelStructures.Cell(7, 4, 7);
        if (!destruction.cells().contains(top)) return;
        var result = destruction.fracture(Map.of(top, new Vector3f(0, -32_000_000, 0)));
        lastFailure = result.report().failure().orElse(null);
        detached += result.detached();
    }
    public void step(float dt,float drive,Vector3f walking,boolean jump) {
        step(dt, drive, walking, jump, null, 0);
    }

    public void step(float dt, float drive, Vector3f walking, boolean jump, PhysicsDiagnostics diagnostics, long tick) {
        step(dt, drive, 0, 0, walking, jump, diagnostics, tick);
    }

    public void step(float dt, float drive, float steer, float brake, Vector3f walking, boolean jump,
                     PhysicsDiagnostics diagnostics, long tick) {
        if(paused)return;dt=Math.min(dt,1f/30);time+=dt;
        if (scene==3 && storm!=null) {
            storm.step(dt,diagnostics,tick);
            return;
        }
        if ((scene==4 || scene==5) && front!=null && front.tick<RegionalWeather.TICKS)
            front=weather.frame(front.tick+1);
        if (scene == 6) {
            crossing().step(drive,brake,diagnostics);
            return;
        }
        if (scene == 5) {
            route().step(dt,drive,steer,brake,diagnostics,tick,front);
            return;
        }
        platform.velocity.set(0,(float)Math.cos(time)*.8f,0);
        vehicle.force.add(VehicleForces.dragLift(vehicle.velocity,windAt(vehicle.position),1.2f,4,.8f,.1f,new Vector3f(0,1,0)));
        for(int i=0;i<4;i++) {
            Vector3f arm=vehicle.rotation.transform(new Vector3f(i%2==0?-.8f:.8f,0,i<2?-1.3f:1.3f));
            Vector3f point=new Vector3f(vehicle.position).add(arm);
            Vector3f forward=vehicle.rotation.transform(new Vector3f(1,0,0));forward.y=0;
            if(forward.lengthSquared()>1e-8f)forward.normalize();else forward.zero();
            Vector3f pointVelocity=new Vector3f(vehicle.angularVelocity).cross(arm).add(vehicle.velocity);
            var hit=physics.raycast(point,new Vector3f(0,-1,0),1.5f,1);
            Vector3f wheelForce=wheels[i].force(hit==null?100:hit.distance(),pointVelocity.y,pointVelocity.dot(forward),drive*1600,drive==0?60:0,.8f,1200*24/4,dt);
            Vector3f force=forward.mul(wheelForce.x).add(0,wheelForce.y,0);
            vehicle.force.add(force);
            if(hit!=null){Vector3f contactArm=new Vector3f(arm).add(0,-hit.distance(),0);vehicle.torque.add(contactArm.cross(force));}
        }
        if (scene==3 && dt>0) {
            water.step(dt,boat,1000,-physics.gravity.y);
            thermal.step(dt);
            boat.force.fma(-2400,boat.velocity);
        }
        physics.step(dt, diagnostics, tick);character.step(physics,dt,walking,jump,scene==4 ? front : null);
        if(scene==3) {FluidGrid.erode(erosionHeight,erosionWater,sediment,12,dt,.6f);}
        if (scene==4) {
            windRig.step(dt,xpbd,front);
            soft.step(dt,new Vector3f(0,-9.81f,0),8,1,xpbd);
            particles.step(dt,new Vector3f(0,-9.81f,0),1);
        }
    }
    @Override public void close() throws Exception {
        try { if (storm!=null) storm.close(); }
        finally {
            try { if (crossing!=null) crossing.close(); }
            finally { voxels.close(); }
        }
    }
}
