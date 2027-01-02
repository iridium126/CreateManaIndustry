package com.iridium126.createmanaindustry.client.render.geodeimpact;

import com.iridium126.createmanaindustry.client.gpu.shader.GpuShaderSources;
import com.iridium126.createmanaindustry.client.allaystorm.StormFormationClient.FlightPose;
import com.iridium126.createmanaindustry.client.allaystorm.StormGeodeVoxels;
import com.iridium126.createmanaindustry.client.gpu.state.GpuComputeState;
import com.iridium126.createmanaindustry.infrastructure.config.GeodeImpactQuality;
import com.mojang.blaze3d.systems.RenderSystem;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.FloatBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import javax.imageio.ImageIO;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.lwjgl.BufferUtils;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.opengl.*;

/** Runs the actual solver, volume integrator and history buffers on a real driver. */
public final class GeodeLaunchGpuValidation {
    private static String shader(String root, String name) {
        return GpuShaderSources.load(root + name, root, path -> {
            try (var stream = GeodeLaunchGpuValidation.class.getResourceAsStream("/assets/createmanaindustry/" + path)) {
                if (stream == null) throw new IllegalStateException(path);
                return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        });
    }

    static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    static FloatBuffer read(int tex, int count) {
        GL42.glMemoryBarrier(GL42.GL_TEXTURE_UPDATE_BARRIER_BIT);
        var data = BufferUtils.createFloatBuffer(count * 4);
        GL45.glGetTextureImage(tex, 0, GL11.GL_RGBA, GL11.GL_FLOAT, data);
        for (int i = 0; i < data.capacity(); i++) check(Float.isFinite(data.get(i)), "non-finite field");
        return data;
    }

    private static double gas(GeodeLaunch launch, boolean hot) {
        var sim = launch.sim;
        int nx = sim.preset.gas(), n = nx / 2;
        var data = read(sim.gasA, nx * n * n);
        var q = new Vector3f();
        double bow = 0, wake = 0, vapor = 0, dust = 0, inside = 0;
        for (int z = 0; z < n; z++) for (int y = 0; y < n; y++) for (int x = 0; x < nx; x++) {
            double dx = (x + .5) * 24 / nx - 4, dy = (y + .5) * 12 / n - 6, dz = (z + .5) * 12 / n - 6;
            int i = 4 * ((z * n + y) * nx + x);
            float ion = data.get(i + 1);
            if (dx < -2) bow += ion;
            if (dx > 8) wake += ion;
            if (Math.max(Math.abs(dx), Math.max(Math.abs(dy), Math.abs(dz))) < 3) {
                launch.plotRotation.transform(q.set(dx, dy, dz));
                int px = (int)Math.floor(q.x / launch.pitch.x + launch.pivot.x);
                int py = (int)Math.floor(q.y / launch.pitch.y + launch.pivot.y);
                int pz = (int)Math.floor(q.z / launch.pitch.z + launch.pivot.z);
                if (launch.voxels.solid(px, py, pz))
                    inside += data.get(i) + ion + data.get(i + 2) + data.get(i + 3);
            }
            vapor += data.get(i + 2);
            dust += data.get(i + 3);
        }
        System.out.printf("Grid %dx%dx%d  bow %.2f  wake %.2f  vapor %.2f  condensate %.2f  inside %.2f%n",
                nx, n, n, bow, wake, vapor, dust, inside);
        check(inside == 0, "gas inside obstacle");
        if (hot) check(bow > 1 && wake > 1 && vapor > 1 && dust > 1, "missing gas constituent or wake");
        return bow;
    }

    static int display(float x) {
        return Math.min(255, Math.round(255 * (float)Math.pow(Math.max(0, x), 1 / 2.2)));
    }

    // Non-cubic storage, an off-centre pivot, a protrusion and a one-block shell.
    private static StormGeodeVoxels shell(boolean open) {
        int sx = 20_000_013, sy = -28, sz = -20_000_002;
        var grid = new StormGeodeVoxels(sx, sy, sz, 11, 8, 7, 4);
        for (int z = 0; z < 7; z++) for (int y = 0; y < 7; y++) for (int x = 1; x <= 9; x++) {
            if (open && y >= 2 && y <= 4 && z >= 2 && z <= 4) continue;
            if (x == 1 || x == 9 || y == 0 || y == 6 || z == 0 || z == 6) grid.occupy(sx+x, sy+y, sz+z);
        }
        for (int x = 0; x < 4; x++) {
            grid.occupy(sx+x, sy+6, sz+3);
            grid.occupy(sx+x, sy+7, sz+3);
        }
        grid.occupy(sx+10, sy+1, sz+3);
        return grid;
    }

    private static void pressureMask(GeodeLaunch flight, FlightPose pose) {
        int n = flight.sim.preset.velocity(), side = n / 2;
        var prs = read(flight.sim.prsA, n*side*side);
        var vel = read(flight.sim.velA, n*side*side);
        int count = 0, thinWalls = 0;
        int[] strides = {4, 4*n, 4*n*side};
        var relative = new Vector3f();
        // Wind axes are +X,+Y,+Z here. Invert the input pose independently of the uniform matrix.
        for (int z=0; z<side; z++) for (int y=0; y<side; y++) for (int x=0; x<n; x++) {
            int i = ((z*side+y)*n+x)*4;
            relative.set((x+.5)*24/n-4, (y+.5)*24/n-6, (z+.5)*24/n-6).mul(flight.scale);
            pose.rotation().transformInverse(relative);
            int px = (int)Math.floor(relative.x / pose.scale().x + pose.pivot().x);
            int py = (int)Math.floor(relative.y / pose.scale().y + pose.pivot().y);
            int pz = (int)Math.floor(relative.z / pose.scale().z + pose.pivot().z);
            boolean solid = pose.voxels().solid(px, py, pz);
            check(prs.get(i+2) == (solid ? 1 : 0), "plot/pressure mask mismatch");
            if (solid) {
                count++;
                check(vel.get(i) == 0 && vel.get(i+1) == 0 && vel.get(i+2) == 0, "velocity inside a block");
            } else {
                int faces = (int)prs.get(i+3);
                for (int axis=0; axis<3; axis++) {
                    if (axis==0 ? x==n-1 : axis==1 ? y==side-1 : z==side-1) continue;
                    int neighbor = i+strides[axis];
                    boolean closed = (faces & (2 << (axis*2))) != 0;
                    boolean opposite = ((int)prs.get(neighbor+3) & (1 << (axis*2))) != 0;
                    check(closed == opposite, "one-way pressure boundary");
                    if (closed && prs.get(neighbor+2)==0) thinWalls++;
                }
            }
        }
        check(count > 40, "missing solid cells");
        if (pose.angularVelocity().lengthSqr()>0) check(thinWalls>0, "missed sub-cell walls");
        System.out.println("Verified " + count + " occupied pressure cells and " + thinWalls + " sub-cell walls");
    }

    private static void slice(GeodeLaunch flight, boolean open, BufferedImage image) {
        int n = flight.sim.preset.gas(), side = n / 2;
        var gas = read(flight.sim.gasA, n*side*side);
        double inside = 0;
        for (int z=0; z<side; z++) for (int y=0; y<side; y++) for (int x=0; x<n; x++) {
            int i = ((z*side+y)*n+x)*4;
            int px = (int)Math.floor(((x+.5)*24/n-4) / flight.pitch.x + flight.pivot.x);
            int py = (int)Math.floor(((y+.5)*24/n-6) / flight.pitch.y + flight.pivot.y);
            int pz = (int)Math.floor(((z+.5)*24/n-6) / flight.pitch.z + flight.pivot.z);
            float heat = gas.get(i), ion = gas.get(i+1), vapour = gas.get(i+2);
            boolean solid = flight.voxels.solid(px, py, pz);
            if (solid) check(heat+ion+vapour+gas.get(i+3) == 0, "gas in shell");
            if (px>=2 && px<=8 && py>=1 && py<=5 && pz>=1 && pz<=5) inside += ion + vapour;
            if (z != side/2 || x >= 80 || y<side/4 || y>=3*side/4) continue;
            int rgb = solid ? 0xb098db : display(.004f+vapour+.06f*heat*heat)<<16
                    | display(.009f+.42f*ion+.05f*heat)<<8 | display(.025f+ion+.21f*heat);
            int row = (open ? side/2+1 : 0) + 3*side/4-1-y;
            for (int v=0; v<8; v++) for (int u=0; u<8; u++) image.setRGB(8*x+u,8*row+v,rgb);
        }
        System.out.printf("Interior ions and vapour, open=%s: %.6f%n", open, inside);
        check(open ? inside>1 : inside==0, "incorrect transport across the shell");
    }

    private static void verifyVoxels(GeodeImpactGpu gpu) throws IOException {
        var flight = GeodeLaunch.tracking(UUID.randomUUID(), Vec3.ZERO, 9, 16);
        var velocity = new Vec3(-56, 0, 0);
        var scale = new Vec3(1, 1, 1);
        try (var sim = new GeodeImpactSim(GeodeImpactPreset.of(GeodeImpactQuality.LOW))) {
            flight.sim = sim;
            var image = new BufferedImage(640, (sim.preset.gas()/2+1)*8, BufferedImage.TYPE_INT_RGB);
            for (boolean open : new boolean[]{false,true}) {
                var grid = shell(open);
                var pivot = grid.pivot(20_000_018.25, -24.4, -19_999_998.65);
                var pose = new FlightPose(Vec3.ZERO, velocity, grid, pivot, new Quaternionf(), scale, Vec3.ZERO);
                for (int step=0; step<48; step++) {
                    flight.advance(GeodeImpactClock.STEP, pose);
                    flight.simTime += GeodeImpactClock.STEP;
                    gpu.step(flight);
                }
                pressureMask(flight, pose);
                slice(flight, open, image);
            }
            ImageIO.write(image, "png", Path.of(System.getProperty("cmi.benchmark.output"), "geode-launch-voxels.png").toFile());
            int mask = sim.mask, distance = sim.surfaceDistance;
            var rotated = new FlightPose(Vec3.ZERO, velocity, flight.voxels, flight.pivot,
                    new Quaternionf().rotationXYZ(.21f,.67f,.12f), scale, new Vec3(.4,1,.2));
            flight.advance(GeodeImpactClock.STEP, rotated);
            flight.simTime += GeodeImpactClock.STEP;
            gpu.step(flight);
            check(mask == sim.mask && distance == sim.surfaceDistance, "rigid motion reallocated the plot");
            pressureMask(flight, rotated);
            gas(flight, false);
        }
        check(GL11.glGetError() == 0, "voxel GL error");
    }

    private static void verifySpinningCavity(GeodeImpactGpu gpu) {
        var flight = GeodeLaunch.tracking(UUID.randomUUID(), Vec3.ZERO, 9, 29);
        var grid = shell(false);
        var pivot = grid.pivot(20_000_018.25, -24.4, -19_999_998.65);
        try (var sim = new GeodeImpactSim(GeodeImpactPreset.of(GeodeImpactQuality.LOW))) {
            flight.sim = sim;
            for (int i = 0; i < 60; i++) {
                var pose = new FlightPose(Vec3.ZERO, new Vec3(-54,0,0), grid, pivot,
                        new Quaternionf().rotateZ(.03f*i), new Vec3(1,1,1), new Vec3(0,0,1.8));
                flight.advance(GeodeImpactClock.STEP, pose);
                flight.simTime += GeodeImpactClock.STEP;
                gpu.step(flight);
            }
            int n = sim.preset.gas(), side = n / 2;
            var gas = read(sim.gasA, n*side*side);
            double enclosed = 0;
            var q = new Vector3f();
            for (int z=0; z<side; z++) for (int y=0; y<side; y++) for (int x=0; x<n; x++) {
                flight.plotRotation.transform(q.set((x+.5)*24/n-4, (y+.5)*24/n-6, (z+.5)*24/n-6));
                int px = (int)Math.floor(q.x / flight.pitch.x + pivot.x);
                int py = (int)Math.floor(q.y / flight.pitch.y + pivot.y);
                int pz = (int)Math.floor(q.z / flight.pitch.z + pivot.z);
                if (px<2 || px>8 || py<1 || py>5 || pz<1 || pz>5) continue;
                int i = ((z*side+y)*n+x)*4;
                enclosed += gas.get(i)+gas.get(i+1)+gas.get(i+2)+gas.get(i+3);
            }
            System.out.printf("Gas in rotating sealed cavity: %.6f%n", enclosed);
            check(enclosed == 0, "spinning body dragged gas through a sealed wall");
        }
    }

    private static void image(GeodeImpactGpu gpu, GeodeLaunch launch, Matrix4f inverse, int depth,
                              String name, boolean occluded) throws IOException {
        var sim = launch.sim;
        int w = sim.marchW, h = sim.marchH;
        int layer = GeodeImpactGpu.texture2D(w, h, true);
        gpu.combine(new GeodeVolume[]{launch}, 1, layer, w, h);
        gpu.beginSparkLayer(layer);
        GL11.glViewport(0, 0, w, h);
        GL11.glEnable(GL11.GL_BLEND);
        GL11.glBlendFunc(GL11.GL_ONE, GL11.GL_ONE);
        gpu.sparksDraw(launch, new Matrix4f(inverse).invert(), w, h, 0, 0, 0, depth, 1, 1, 0, 0);
        gpu.endSparkLayer();
        GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, 0);
        var pixels = read(layer, w * h);
        GL11.glDeleteTextures(layer);
        var volume = read(sim.out, w * h);
        var result = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        int visible = 0, sparks = 0;
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
            float before = volume.get(pixels.position());
            float r = pixels.get(), g = pixels.get(), b = pixels.get(), t = pixels.get();
            if (r > before + .04f) sparks++;
            check(t >= 0 && t <= 1 && Math.min(r, Math.min(g, b)) >= 0, "invalid radiance or transmittance");
            if (r + g + b > .01 || t < .99) visible++;
            result.setRGB(x, h - 1 - y, display(r + .009f*t) << 16 | display(g + .016f*t) << 8 | display(b + .036f*t));
        }
        check(occluded ? visible == 0 : visible > 150, "unexpected visible pixels " + visible);
        check(occluded ? sparks == 0 : sparks > 5, "unexpected hot fragments " + sparks);
        System.out.printf("Visible pixels %d, incandescent fragment pixels %d%n", visible, sparks);
        if (!occluded) ImageIO.write(result, "png", Path.of(System.getProperty("cmi.benchmark.output"), name + ".png").toFile());
    }

    private static void verify(GeodeImpactGpu gpu, int depth) throws IOException {
        var launch = GeodeLaunch.preview(Vec3.ZERO, new Vec3(0,0,-1), new Vec3(1,0,0), 4.5f, 1);
        var preset = GeodeImpactPreset.of(GeodeImpactQuality.MED);
        try (var sim = new GeodeImpactSim(preset)) {
            launch.sim = sim;
            sim.resize(1920, 1080);
            var inverse = new Matrix4f().perspective((float)Math.toRadians(55), 16f / 9, .05f, 400).invert();
            GL44.glClearTexImage(depth, 0, GL11.GL_DEPTH_COMPONENT, GL11.GL_FLOAT, new float[]{1});
            int timer = GL15.glGenQueries();
            for (int i = 1; i <= 138; i++) {
                launch.advance(GeodeImpactClock.STEP, null);
                launch.simTime += GeodeImpactClock.STEP;
                if (i == 81) GL15.glBeginQuery(GL33.GL_TIME_ELAPSED, timer);
                gpu.step(launch);
                gpu.sparksUpdate(launch);
                gpu.lights(launch);
                if (i == 120) GL15.glEndQuery(GL33.GL_TIME_ELAPSED);
                if (i >= 130) {
                    gpu.march(launch, inverse, 0, 0, 0, i, depth, 1, 1, 0, 0);
                    gpu.temporal(sim, false);
                }
            }
            double hot = gas(launch, true);
            long elapsed = GL33.glGetQueryObjectui64(timer, GL15.GL_QUERY_RESULT);
            GL15.glDeleteQueries(timer);
            System.out.printf("MED solver, ejecta and lights, 40-step mean %.3f ms (excludes rendering)%n", elapsed / 40e6);
            int v = preset.velocity();
            var pressure = read(sim.prsA, v * v * v / 4);
            float peak = 0;
            for (int i = 0; i < pressure.capacity(); i += 4) peak = Math.max(peak, Math.abs(pressure.get(i)));
            check(peak > 1e-4, "empty pressure solve");
            System.out.println("Peak pressure " + peak);
            image(gpu, launch, inverse, depth, "geode-launch", false);
            GL44.glClearTexImage(depth, 0, GL11.GL_DEPTH_COMPONENT, GL11.GL_FLOAT, new float[]{.1f});
            gpu.march(launch, inverse, 0, 0, 0, 139, depth, .75f, .75f, .001f, -.001f);
            gpu.temporal(sim, false);
            image(gpu, launch, inverse, depth, "blocked", true);
            launch.stop();
            for (int i = 0; i < 35; i++) {
                launch.advance(GeodeImpactClock.STEP, null);
                launch.simTime += GeodeImpactClock.STEP;
                gpu.step(launch);
                gpu.sparksUpdate(launch);
            }
            check(gas(launch, false) < hot * .1, "hot bow remained after impact");
            check(GL11.glGetError() == 0, "unexpected OpenGL error");
        }
    }

    private static void verifyHandoff(GeodeImpactGpu gpu, int depth) throws IOException {
        var preset = GeodeImpactPreset.of(GeodeImpactQuality.LOW);
        var start = new Vec3(-57, 18, -38);
        var velocity = new Vec3(70, -16, 0);
        var flight = GeodeLaunch.tracking(UUID.randomUUID(), start, 4.5f, 47);
        var cells = StormGeodeVoxels.preview();
        var inverse = new Matrix4f().perspective((float)Math.toRadians(55), 16f / 9, .05f, 400).invert();
        GL44.glClearTexImage(depth, 0, GL11.GL_DEPTH_COMPONENT, GL11.GL_FLOAT, new float[]{1});
        int w = 960, h = 544;
        try (var sim = new GeodeImpactSim(preset)) {
            flight.sim = sim;
            sim.resize(w * 2, h * 2);
            for (int i = 0; i < 60; i++) {
                flight.simTime += GeodeImpactClock.STEP;
                flight.advance(GeodeImpactClock.STEP, new FlightPose(start.add(velocity.scale(flight.simTime)), velocity,
                        cells, cells.pivot(.5, .5, .5), new Quaternionf().rotateZ((float)flight.simTime),
                        new Vec3(1, 1, 1), new Vec3(0, 0, 1)));
                gpu.step(flight);
                gpu.sparksUpdate(flight);
            }
            gpu.lights(flight);
            gpu.march(flight, inverse, 0, 0, 0, 60, depth, 1, 1, 0, 0);
            gpu.temporal(sim, true);
            gas(flight, true);
            image(gpu, flight, inverse, depth, "geode-launch-fast", false);
            flight.stop();
            // Switch the same programs back to cubic fields, then check maximum layer count.
            var point = flight.center().add(0,-4.5,0);
            var body = GeodeImpactBody.capture(flight, point, 4.5f);
            var look = GeodeImpactLook.of(16, body.radius(), GeodeImpactMode.LAND);
            try (var blast = new GeodeImpactSim(preset, point, GeodeImpactMode.LAND, look)) {
                var land = new GeodeImpactState(1, point, body, look, 47, GeodeImpactMode.LAND, blast, List.of());
                gpu.transfer(flight, land);
                var initial = read(blast.gasA,preset.gas()*preset.gas()*preset.gas());
                var velocityGrid = read(blast.velA,initial.capacity()/32);
                double ions=0, vapor=0, motion=0;
                for(int i=0;i<initial.capacity();i+=4){
                    ions+=initial.get(i+1);
                    vapor+=initial.get(i+2);
                }
                for(int i=0;i<velocityGrid.capacity();i++)motion+=Math.abs(velocityGrid.get(i));
                check(ions>1 && vapor>1 && motion>1,"empty LAUNCH transfer");
                System.out.printf("IMPACT inherited ions %.2f vapor %.2f motion %.2f%n",ions,vapor,motion);
                blast.resize(w * 2, h * 2);
                land.simTime = .1;
                gpu.step(land);
                gpu.sparksUpdate(land);
                gpu.lights(land);
                gpu.march(land, inverse, 0, 0, 0, 61, depth, 1, 1, 0, 0);
                gpu.temporal(blast, true);
                int target = GeodeImpactGpu.texture2D(w,h,true);
                gpu.combine(new GeodeVolume[]{flight, land, flight, land, flight}, 5, target, w, h);
                var a = read(sim.out, w*h);
                var b = read(blast.out, w*h);
                var combined = read(target, w*h);
                GL11.glDeleteTextures(target);
                int lit = 0;
                for (int i = 0; i < a.capacity(); i += 4) {
                    float t = a.get(i+3) * b.get(i+3);
                    check(Math.abs(combined.get(i+3) - t*t*a.get(i+3)) < .003, "combined transmittance");
                    float red = (a.get(i) + a.get(i+3)*b.get(i))*(1+t)+t*t*a.get(i);
                    check(Math.abs(combined.get(i)-red) < .01, "combined radiance");
                    if (b.get(i) > .1f) lit++;
                }
                check(lit > 0, "missing impact after flight");
            }
        }
        check(GL11.glGetError() == 0, "handoff GL error");
    }

    public static void main(String[] args) throws IOException {
        check(GLFW.glfwInit(), "GLFW");
        GLFW.glfwWindowHint(GLFW.GLFW_VISIBLE, GLFW.GLFW_FALSE);
        GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MAJOR, 4);
        GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MINOR, 5);
        long window = GLFW.glfwCreateWindow(64, 64, "Geode volume validation", 0, 0);
        check(window != 0, "OpenGL 4.5 window");
        GLFW.glfwMakeContextCurrent(window);
        GL.createCapabilities();
        RenderSystem.initRenderThread();
        System.out.println(GL11.glGetString(GL11.GL_RENDERER));
        int depth = GL45.glCreateTextures(GL11.GL_TEXTURE_2D);
        GL45.glTextureStorage2D(depth, 1, GL30.GL_DEPTH_COMPONENT32F, 160, 90);
        var state = new GpuComputeState(false, true);
        state.capture();
        try (var gpu = new GeodeImpactGpu(n -> shader("shaders/geodeimpact/", n), n -> shader("shaders/particles/", n))) {
            if (args.length > 0 && "--impact".equals(args[0])) {
                GeodeImpactGpuValidation.verify(gpu);
            } else {
                verify(gpu, depth);
                verifyVoxels(gpu);
                verifySpinningCavity(gpu);
                verifyHandoff(gpu, depth);
            }
        } finally {
            state.restore();
            GL11.glDeleteTextures(depth);
            GLFW.glfwDestroyWindow(window);
            GLFW.glfwTerminate();
        }
        System.out.println(args.length == 0 ? "PASS geode launch GPU" : "PASS geode impact GPU");
    }
}
