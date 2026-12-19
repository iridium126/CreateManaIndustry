package com.iridium126.createmanaindustry.client.allaystorm;

import com.iridium126.createmanaindustry.CreateManaIndustry;
import com.iridium126.createmanaindustry.content.allaystorm.StormIdentity;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.resources.sounds.AbstractTickableSoundInstance;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.SelectMusicEvent;

/** Client thread only. Attacks excite the same room and sustained harmony. */
@EventBusSubscriber(modid = CreateManaIndustry.MODID, value = Dist.CLIENT)
public final class StormAudio {
    private StormAudio() {}

    enum Cue {
        GLINT("glint", .21f, .35f), BLOOM("bloom", .20f, .65f), TIDE("tide", .32f, 1f);

        final ResourceLocation id;
        final float gain, energy;

        Cue(String name, float gain, float energy) {
            id = location(name);
            this.gain = gain;
            this.energy = energy;
        }
    }

    private static ResourceLocation location(String name) {
        return ResourceLocation.fromNamespaceAndPath(CreateManaIndustry.MODID, "storm." + name);
    }

    private static final StormMix mix = new StormMix();
    private static final SoundInstance[] tails = new SoundInstance[8];
    private static final Layer score = new Layer("orbit", SoundSource.MUSIC);
    private static final Layer halo = new Layer("halo", SoundSource.MUSIC);
    private static final Layer wind = new Layer("wind", SoundSource.AMBIENT);
    private static ClientLevel world;
    private static StormIdentity generation;

    private static void sync(Minecraft mc) {
        var id = AllayStormRuntime.INSTANCE.identity();
        if (world == mc.level && (id == null || id.equals(generation))) return;
        score.close(mc);
        halo.close(mc);
        wind.close(mc);
        for (int i = 0; i < tails.length; i++) {
            if (tails[i] != null) mc.getSoundManager().stop(tails[i]);
            tails[i] = null;
        }
        mix.clear();
        world = mc.level;
        generation = id;
    }

    static void play(Cue cue, double x, double y, double z, float strength) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null) return;
        sync(mc);
        double distance = mc.gameRenderer.getMainCamera().getPosition().distanceToSqr(x, y, z);
        float gain = cue.gain * strength * StormMix.gain(Math.sqrt(distance), 16, 96);
        if (gain < .005f || !mix.admit(world.getGameTime(), cue.energy)) return;
        var manager = mc.getSoundManager();
        int free = -1, count = 0;
        for (int i = 0; i < tails.length; i++) {
            if (tails[i] == null || !manager.isActive(tails[i])) free = i;
            else if (tails[i].getLocation().equals(cue.id)) count++;
        }
        if (free < 0 || count >= 3) return;
        // Custom distance envelope; keep pitch fixed to the score even in a barrage.
        tails[free] = new SimpleSoundInstance(cue.id, SoundSource.HOSTILE, gain / (1 + count),
                1, SoundInstance.createUnseededRandom(), false, 0, SoundInstance.Attenuation.NONE,
                x, y, z, false);
        manager.play(tails[free]);
    }

    @SubscribeEvent
    public static void music(SelectMusicEvent event) {
        if (score.playing() && Minecraft.getInstance().level == world) event.setMusic(null);
    }

    @SubscribeEvent
    public static void tick(ClientTickEvent.Post event) {
        Minecraft mc = Minecraft.getInstance();
        sync(mc);
        if (world == null || mc.isPaused()) return;
        var storm = AllayStormRuntime.INSTANCE;
        boolean live = mc.player != null && storm.active() && storm.identity() != null
                && storm.identity().dimension().equals(world.dimension().location());
        if (!live && !score.playing() && !halo.playing() && !wind.playing()) {
            mix.clear();
            return;
        }
        Vec3 center = storm.center();
        double radius = storm.radius();
        double edge = live ? mc.gameRenderer.getMainCamera().getPosition().distanceTo(center) - radius : 256;
        float near = StormMix.gain(edge, 0, 144);
        float depth = StormMix.gain(edge, 0, 72);
        float size = Math.min(1, storm.generatedMemberCount() / 16384f);
        float energy = mix.advance();
        score.update(mc, near * .68f, 0, 0, 0);
        halo.update(mc, near * (.09f + size * .07f + energy * .32f), 0, 0, 0);
        double angle = storm.rotPhase();
        wind.update(mc, depth * (.09f + size * .055f), center.x + radius * Math.cos(angle),
                center.y, center.z + radius * Math.sin(angle));
    }

    private static final class Layer {
        final SoundEvent event;
        final SoundSource source;
        Voice voice;
        int retry;

        Layer(String name, SoundSource source) {
            event = SoundEvent.createVariableRangeEvent(location(name));
            this.source = source;
        }

        boolean playing() { return voice != null; }

        void update(Minecraft mc, float target, double x, double y, double z) {
            var manager = mc.getSoundManager();
            if (voice != null && !manager.isActive(voice)) {
                voice = null;
                retry = 20;
            }
            if (target < .003f) target = 0;
            if (voice == null) {
                if (target == 0 || retry > 0 && --retry > 0) return;
                if (mc.options.getSoundSourceVolume(source) == 0) return;
                Voice next = new Voice(event, source);
                next.move(target, x, y, z);
                manager.play(next);
                if (manager.isActive(next)) voice = next;
                else retry = 40;
            } else if (!voice.move(target, x, y, z)) close(mc);
        }

        void close(Minecraft mc) {
            if (voice != null) mc.getSoundManager().stop(voice);
            voice = null;
            retry = 0;
        }
    }

    private static final class Voice extends AbstractTickableSoundInstance {
        Voice(SoundEvent event, SoundSource source) {
            super(event, source, SoundInstance.createUnseededRandom());
            looping = true;
            relative = source == SoundSource.MUSIC;
            attenuation = Attenuation.NONE;
            volume = 0;
        }

        boolean move(float target, double x, double y, double z) {
            this.x = x;
            this.y = y;
            this.z = z;
            volume = StormMix.approach(volume, target);
            return volume > 0;
        }

        @Override public void tick() {} // Layer updates the shared mix once per client tick.
    }
}
