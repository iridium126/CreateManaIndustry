package com.iridium126.createmanaindustry.client.render.geodeimpact;

import com.iridium126.createmanaindustry.infrastructure.config.GeodeImpactQuality;
import com.iridium126.createmanaindustry.client.allaystorm.StormGeodeVoxels;
import com.iridium126.createmanaindustry.client.allaystorm.StormFormationClient.FlightPose;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.*;
import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Font;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

import static com.iridium126.createmanaindustry.client.render.geodeimpact.GeodeLaunchGpuValidation.*;

/** Synthetic flat floor and depth, real solver and draw calls, no Minecraft world or shader pack. */
final class GeodeImpactGpuValidation {
    private static final int W = 504, H = 360;
    private static final float FIELD = 45;
    private static final Vec3 POINT = new Vec3(2, -14, -75);
    private static final int[] SHOTS = {0, 12, 42, 84, 150, 216, 318, 480, 660};

    static void verify(GeodeImpactGpu gpu) throws IOException {
        int depth = GL45.glCreateTextures(GL11.GL_TEXTURE_2D);
        GL45.glTextureStorage2D(depth, 1, GL30.GL_DEPTH_COMPONENT32F, W, H);
        var projection = new Matrix4f().perspective(2f*(float)Math.atan(FIELD/150), (float)W/H, .05f, 400);
        var floor = BufferUtils.createFloatBuffer(W*H);
        for (int y=0; y<H; y++) {
            float dy = ((y+.5f)/H-.5f)*FIELD/75;
            float z = -14f/Math.min(-1.e-5f,dy);
            for (int x=0; x<W; x++) floor.put(Math.min(1,.5f+.5f*(projection.m32()/z-projection.m22())));
        }
        try {
            GL45.glTextureSubImage2D(depth,0,0,0,W,H,GL11.GL_DEPTH_COMPONENT,GL11.GL_FLOAT,floor.flip());
            fracture(gpu);
            realTrails(gpu);
            strike(gpu, depth, projection);
            steam(gpu, depth, new Matrix4f(projection).invert());
            check(GL11.glGetError()==0,"IMPACT OpenGL error");
        } finally {
            GL11.glDeleteTextures(depth);
        }
    }

    private static void floor(GeodeImpactSim sim) {
        int n = sim.preset.velocity();
        var mask = BufferUtils.createByteBuffer(n*n*n);
        for (int z=0; z<n; z++) for (int y=0; y<n; y++) for (int x=0; x<n; x++)
            mask.put((byte)(y+.5<(sim.blastY-sim.originY)*n/sim.bounds.getYsize() ? 255 : 0));
        GL45.glTextureSubImage3D(sim.mask,0,0,0,0,n,n,n,GL30.GL_RED_INTEGER,GL11.GL_UNSIGNED_BYTE,mask.flip());
    }

    private static double smoke(GeodeImpactSim sim) {
        int n = sim.preset.gas();
        var gas = read(sim.gasA, n*n*n);
        double mass=0;
        for (int i=3; i<gas.capacity(); i+=4) mass+=gas.get(i);
        return mass/(n*n*n);
    }

    private static void fragments(GeodeImpactState state) {
        GL42.glMemoryBarrier(GL42.GL_BUFFER_UPDATE_BARRIER_BIT);
        float[] shards = new float[16*GeodeImpactLook.MAX_FRAGMENTS];
        GL45.glGetNamedBufferSubData(state.sim.fragments, 0, shards);
        int n=state.sim.preset.gas();
        var gas = read(state.sim.gasA,n*n*n);
        int flying=0, trails=0;
        for (int i=0; i<shards.length; i+=16) {
            if (shards[i+3]<=0 || shards[i+7]<0) continue;
            flying++;
            check(shards[i+11]==3, "preview shard lost mineral");
            float x=shards[i], y=shards[i+1], z=shards[i+2];
            if (x*x+y*y+z*z<25) continue;
            int ix=(int)((x+12)*n/24), iy=(int)((y+state.look.belowGround()/state.look.scale())*n/24), iz=(int)((z+12)*n/24);
            int at=((iz*n+iy)*n+ix)*4;
            if (gas.get(at)>.3f && gas.get(at+2)>.02f && gas.get(at+3)>.0001f) trails++;
        }
        System.out.printf("Hot moving fragments %d, separate mineral + smoke trails %d%n",flying,trails);
        check(flying>=4 && flying<=state.look.fragments() && trails>0,"missing ejecta or hot trails");
    }

    private static int index(Vector3f local, Quaternionf rotation, GeodeImpactState state, int n) {
        var p=rotation.transform(local).add(0,3.6f,0);
        double s=n/state.look.side();
        int x=(int)(n*.5+p.x*s),y=(int)((state.look.belowGround()+p.y)*s),z=(int)(n*.5+p.z*s);
        return ((z*n+y)*n+x)*4;
    }

    /** A non-cubic, off-centre, hollow plot with a basalt and an amethyst half. */
    private static void fracture(GeodeImpactGpu gpu) {
        var grid=new StormGeodeVoxels(20_000_000,-28,60,9,11,7,1);
        for(int z=0;z<7;z++)for(int y=0;y<11;y++)for(int x=0;x<9;x++) {
            if(x==0||x==8||y==0||y==10||z==0||z==6)
                grid.occupy(20_000_000+x,-28+y,60+z,x<4?StormGeodeVoxels.BASALT:StormGeodeVoxels.AMETHYST);
        }
        var point = new Vec3(20_000_000,58,-20_000_000);
        var rotation = new Quaternionf().rotateY(.7f);
        var shot=GeodeLaunch.tracking(java.util.UUID.randomUUID(),point,22,31);
        shot.advance(.05,new FlightPose(point.add(0,3.6,0),new Vec3(8,-25,0),grid,
                new Vec3(4.25,4,3.25),rotation,new Vec3(1,.9,1.2),new Vec3(.6,.1,-.3)));
        shot.stop();
        var body=GeodeImpactBody.capture(shot,point,22);
        check(body.cells()==grid && body.radius()<6,"server guide radius replaced actual plot");
        var preset=GeodeImpactPreset.of(GeodeImpactQuality.LOW);
        var look=GeodeImpactLook.of(15,body.radius(),GeodeImpactMode.LAND);
        var sim=new GeodeImpactSim(preset,point,GeodeImpactMode.LAND,look);
        var land=new GeodeImpactState(3,point,body,look,31,GeodeImpactMode.LAND,sim,List.of());
        int top=index(new Vector3f(1.25f,5.85f,.3f),rotation,land,64);
        int cavity=index(new Vector3f(1.25f,1.35f,.3f),rotation,land,64);
        int bottom=index(new Vector3f(1.25f,-3.15f,.3f),rotation,land,64);
        try {
            for(int i=1;i<=36;i++) {
                land.simTime=i/60.;
                gpu.step(land);
                if(i==1||i==6||i==32) {
                    var pressure=read(sim.prsA,64*64*64);
                    check(pressure.get(cavity+2)==0,"hollow core sealed by proxy sphere");
                    check(pressure.get(top+2)==(i<32?1:0),"upper shell release timing");
                    check(pressure.get(bottom+2)==(i==1?1:0),"contact face release timing");
                }
                if(i==6) {
                    var gas=read(sim.gasA,128*128*128);
                    int basalt=index(new Vector3f(-1.75f,-3.15f,.3f),rotation,land,128);
                    int amethyst=index(new Vector3f(2.25f,-3.15f,.3f),rotation,land,128);
                    System.out.printf("Basalt (T, ions, vapour, dust) %.3f %.3f %.3f %.3f. Amethyst %.3f %.3f %.3f %.3f%n",
                            gas.get(basalt),gas.get(basalt+1),gas.get(basalt+2),gas.get(basalt+3),
                            gas.get(amethyst),gas.get(amethyst+1),gas.get(amethyst+2),gas.get(amethyst+3));
                    check(gas.get(amethyst+1)>gas.get(basalt+1)+.25f,"lost mineral-dependent ionisation");
                    check(gas.get(amethyst+2)>gas.get(basalt+2),"lost incandescent amethyst vapour");
                    check(gas.get(basalt+3)>gas.get(amethyst+3),"lost basalt dust");
                }
            }
            check(sim.rock==0,"completed fracture retained GPU plot");
            try(var other=new GeodeImpactSim(preset,point,GeodeImpactMode.LAND,look)) {
                var repeat=new GeodeImpactState(4,point,body,look,32,GeodeImpactMode.LAND,other,List.of());
                repeat.simTime=.1;
                gpu.step(repeat);
                int scratch=gpu.scratchFor(other);
                check(scratch==gpu.scratchFor(sim),"concurrent grids did not share scratch storage");
                land.dissipate(1.5);
                gpu.coarsen(land,3);
                check(GL11.glIsTexture(scratch) && !GL11.glIsTexture(sim.gasA),"early GPU resource retirement");
                repeat.simTime=.12;
                gpu.step(repeat);
                check(smoke(other)>0,"remaining impact lost gas");
            }
        } finally {
            land.sim.close();
        }
    }

    private static void steam(GeodeImpactGpu gpu, int depth, Matrix4f inv) {
        var preset=GeodeImpactPreset.of(GeodeImpactQuality.LOW);
        var look=GeodeImpactLook.of(20,10,GeodeImpactMode.STEAM);
        try(var sim=new GeodeImpactSim(preset,POINT,GeodeImpactMode.STEAM,look)) {
            var wet=new GeodeImpactState(2,POINT,GeodeImpactBody.sphere(10),look,2,GeodeImpactMode.STEAM,sim,List.of());
            for(int i=1;i<=36;i++) {
                wet.simTime=i/60.;
                gpu.step(wet);
            }
            gpu.lights(wet);
            sim.resize(W*2,H*2);
            gpu.march(wet,inv,0,0,0,36,depth,1,1,0,0);
            var gas=read(sim.gasA,128*128*128);
            double steam=0;
            for(int i=0;i<gas.capacity();i+=4) {
                check(gas.get(i+1)==0 && gas.get(i+2)==0, "steam retained burning minerals");
                steam+=gas.get(i+3);
            }
            check(steam>100 && wet.spillGain()==0 && wet.fragmentCount()==0 && wet.sparkCount()==0,"steam quench");
            var pixels=read(sim.raw,W*H);
            int visible=0;
            for(int i=3;i<pixels.capacity();i+=4) if(pixels.get(i)<.95f) visible++;
            check(visible>100,"empty steam volume");
        }
    }

    /** Exercise bit 30 independently of the visual shards and away from the blast sources. */
    private static void realTrails(GeodeImpactGpu gpu) {
        var preset = GeodeImpactPreset.of(GeodeImpactQuality.LOW);
        var look = GeodeImpactLook.of(20, 4.5f, GeodeImpactMode.LAND);
        try (var sim = new GeodeImpactSim(preset, POINT, GeodeImpactMode.LAND, look)) {
            var state = new GeodeImpactState(8, POINT, GeodeImpactBody.sphere(4.5f), look, 8, GeodeImpactMode.LAND, sim, List.of());
            state.bodyId = new java.util.UUID(1, 2);
            state.simTime = 2.1;
            int n=preset.gas();
            for (int i=0;i<12;i++) {
                var end = POINT.add((i-4)*look.scale(), 5*look.scale(), 5*look.scale());
                state.trail(end.add(0,0,-look.scale()), end, .35f, i==11?3:1);
            }
            check(state.fragmentCount()+state.trailCount==31, "bad shard budget");
            gpu.step(state);
            var gas=read(sim.gasA,n*n*n);
            int x=(int)(19*n/24.), y=(int)((5+look.belowGround()/look.scale())*n/24.), z=(int)(16.5*n/24.);
            int at=((z*n+y)*n+x)*4;
            System.out.printf("Server block trail T %.3f, ions %.3f, mineral %.3f, smoke %.4f%n",
                    gas.get(at),gas.get(at+1),gas.get(at+2),gas.get(at+3));
            check(gas.get(at)>.4f && gas.get(at+1)>.05f && gas.get(at+2)>.1f && gas.get(at+3)>0, "last real trail absent");
            float[] raw = new float[16];
            GL42.glMemoryBarrier(GL42.GL_BUFFER_UPDATE_BARRIER_BIT);
            GL45.glGetNamedBufferSubData(sim.fragments, 30*64L, raw);
            check(raw[0]==7 && raw[7]==.35f && raw[11]==3, "GPU integrated the entity a second time");
        }
    }

    private static void strike(GeodeImpactGpu gpu, int depth, Matrix4f projection) throws IOException {
        var preset=GeodeImpactPreset.of(GeodeImpactQuality.MED);
        var inverse=new Matrix4f(projection).invert();
        var chart=new BufferedImage(W*3,(H+28)*3,BufferedImage.TYPE_INT_RGB);
        var flight=GeodeLaunch.strike(POINT,new Vec3(1,0,0),4.5f,10+1290f/896,1);
        int layer=GeodeImpactGpu.texture2D(W,H,true);
        int timer=GL15.glGenQueries();
        GeodeImpactState land=null;
        double[][] timings=new double[4][240];
        int[] counts=new int[4];
        try (var wind=new GeodeImpactSim(preset)) {
            flight.sim=wind;
            wind.resize(W*2,H*2);
            int shot=0;
            for (int i=-191;i<=720;i++) {
                boolean tail=i<=39;
                if(i==1) {
                    flight.stop();
                    var body=GeodeImpactBody.capture(flight,POINT,4.5f);
                    check(body.offset().distanceTo(new Vec3(0,4.5,0))<.01,"contact anchor");
                    var look=GeodeImpactLook.of(flight.strikePower,body.radius(),GeodeImpactMode.LAND);
                    var sim=new GeodeImpactSim(preset,POINT,GeodeImpactMode.LAND,look);
                    land=new GeodeImpactState(1,POINT,body,look,1,GeodeImpactMode.LAND,sim,List.of());
                    floor(sim);
                    sim.resize(W*2,H*2);
                    gpu.transfer(flight,land);
                }
                if(tail) {
                    flight.advance(1./60.,null);
                    flight.simTime+=1./60.;
                    gpu.step(flight);
                    gpu.sparksUpdate(flight);
                    if(i>=-7) {
                        gpu.lights(flight);
                        gpu.march(flight,inverse,0,0,0,i+192,depth,1,1,0,0);
                        gpu.temporal(wind,false);
                    }
                }
                if(land!=null) {
                    if(land.desiredStage()!=land.stage) {
                        double before=smoke(land.sim);
                        gpu.coarsen(land,land.desiredStage());
                        double ratio=smoke(land.sim)/before;
                        System.out.printf("Stage %d, %d^3, smoke ratio %.4f%n",land.stage,land.sim.preset.gas(),ratio);
                        check(ratio>.9 && ratio<1.1,"smoke discontinuity on transfer");
                        floor(land.sim);
                        land.sim.resize(W*2,H*2);
                    }
                    if(i%(land.stage+1)!=0) continue;
                    land.simTime=i/60.;
                    GL15.glBeginQuery(GL33.GL_TIME_ELAPSED,timer);
                    gpu.step(land);
                    if(land.sparkCount()>0)gpu.sparksUpdate(land);
                    gpu.lights(land);
                    GL15.glEndQuery(GL33.GL_TIME_ELAPSED);
                    gpu.march(land,inverse,0,0,0,i+192,depth,1,1,0,0);
                    gpu.temporal(land.sim,false);
                    timings[land.stage][counts[land.stage]++]=GL33.glGetQueryObjectui64(timer,GL15.GL_QUERY_RESULT)/1.e6;
                    if(i==42) fragments(land);
                }
                if (shot<SHOTS.length && SHOTS[shot]==i) {
                    GeodeVolume[] layers=land==null ? new GeodeVolume[]{flight}
                            : tail ? new GeodeVolume[]{flight,land} : new GeodeVolume[]{land};
                    gpu.combine(layers,layers.length,layer,W,H);
                    gpu.beginSparkLayer(layer);
                    GL11.glViewport(0,0,W,H);
                    GL11.glEnable(GL11.GL_BLEND);
                    GL11.glBlendFunc(GL11.GL_ONE,GL11.GL_ONE);
                    for(var fg:layers) if(fg.sparkCount()>0)
                        gpu.sparksDraw(fg,projection,W,H,0,0,0,depth,1,1,0,0);
                    gpu.endSparkLayer();
                    GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER,0);
                    capture(chart,shot++,layer,i);
                }
                if (i==42) {
                    int blocker=GL45.glCreateTextures(GL11.GL_TEXTURE_2D);
                    GL45.glTextureStorage2D(blocker,1,GL30.GL_DEPTH_COMPONENT32F,1,1);
                    GL44.glClearTexImage(blocker,0,GL11.GL_DEPTH_COMPONENT,GL11.GL_FLOAT,new float[]{.1f});
                    gpu.march(land,inverse,0,0,0,i,blocker,1,1,0,0);
                    GL11.glDeleteTextures(blocker);
                    var data=read(land.sim.raw,W*H);
                    for(int k=0;k<data.capacity();k+=4)
                        check(data.get(k)+data.get(k+1)+data.get(k+2)==0 && data.get(k+3)==1,"occluded impact leaked");
                }
            }
            check(shot==SHOTS.length && land.stage==3,"incomplete impact timeline");
            for(int i=0;i<4;i++) {
                Arrays.sort(timings[i],0,counts[i]);
                System.out.printf("Stage %d: %d steps at %d Hz, solver + particles + lighting median %.3f ms%n",
                        i,counts[i],60/(i+1),timings[i][counts[i]/2]);
            }
            ImageIO.write(chart,"png",Path.of(System.getProperty("cmi.benchmark.output"),"geode-impact.png").toFile());
        } finally {
            if(land!=null)land.sim.close();
            GL11.glDeleteTextures(layer);
            GL15.glDeleteQueries(timer);
        }
    }

    private static void capture(BufferedImage chart,int shot,int layer,int tick) {
        var data=read(layer,W*H);
        int dx=W*(shot%3),dy=(H+28)*(shot/3);
        var g=chart.createGraphics();
        g.setColor(new Color(0x191e2a));
        g.fillRect(dx,dy,W,28);
        g.setFont(new Font("SansSerif",Font.BOLD,15));
        g.setColor(Color.WHITE);
        g.drawString(tick==0?"LAUNCH":String.format(Locale.ROOT,"IMPACT   /   %.2f s",tick/60.),dx+14,dy+20);
        int visible=0, hot=0;
        for(int y=0;y<H;y++)for(int x=0;x<W;x++){
            float r=data.get(),green=data.get(),b=data.get(),t=data.get();
            check(t>=0 && t<=1 && Math.min(r,Math.min(green,b))>=0,"invalid IMPACT output");
            if(t<.98f)visible++;
            if(r>.5f)hot++;
            boolean ground=y<H*(.5-14/FIELD);
            int rgb=display(r+(ground?.031f:.045f)*t)<<16|display(green+(ground?.032f:.064f)*t)<<8|display(b+(ground?.046f:.10f)*t);
            chart.setRGB(dx+x,dy+28+H-1-y,rgb);
        }
        System.out.printf("Frame %d: visible %d, hot %d%n",tick,visible,hot);
        check(visible>100 && (tick>84||hot>100),"missing envelope or retained smoke");
        if(tick>=318)check(hot==0,"smoke still burning");
        g.setColor(new Color(0xb5c0d0));
        int x1=dx+W/2+Math.round(-2.5f*H/FIELD), x2=dx+W/2+Math.round(6.5f*H/FIELD);
        int y=dy+H+6;
        g.drawLine(x1,y,x2,y);
        g.drawLine(x1,y-4,x1,y+4);
        g.drawLine(x2,y-4,x2,y+4);
        g.setFont(new Font("SansSerif",Font.PLAIN,12));
        g.drawString("9 blocks",x2+9,y+4);
        g.dispose();
    }
}
