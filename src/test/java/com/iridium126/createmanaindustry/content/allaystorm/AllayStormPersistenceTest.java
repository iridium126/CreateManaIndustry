package com.iridium126.createmanaindustry.content.allaystorm;

import com.iridium126.createmanaindustry.content.allaystorm.rift.RiftRules;
import com.iridium126.createmanaindustry.content.allaystorm.rift.StormVisualDefinition;
import com.iridium126.createmanaindustry.infrastructure.config.ServerConfig;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class AllayStormPersistenceTest {
    @Test void initialMatureStormIsOpenWithoutReloadAndKeepsItsFirstOpenTime(){
        for(int count:new int[]{16383,16384,20000}){
            var d=AllayStormData.create(BlockPos.ZERO,count,1234,17);
            assertEquals(count>=16384?1234:-1,d.riftOpenedAt);
            var restored=serializer.readAt(serializer.write(d,null),2000);
            assertEquals(d.riftOpenedAt,restored.riftOpenedAt);
        }
    }
    @Test void openingClockIsPreservedOnlyForAValidOpening() {
        var atZero = AllayStormData.create(BlockPos.ZERO, RiftRules.OPEN_COUNT, 0, 42);
        assertEquals(0, serializer.readAt(serializer.write(atZero, null), 100).riftOpenedAt);
        var data = AllayStormData.create(BlockPos.ZERO, RiftRules.OPEN_COUNT, 55, 42);
        var tag = serializer.write(data, null);
        assertEquals(55, serializer.readAt(tag, 100).riftOpenedAt);
        tag.putLong("RiftOpenedAt", 101);
        assertEquals(-1, serializer.readAt(tag, 100).riftOpenedAt);
        tag.remove("RiftOpenedAt");
        assertEquals(-1, serializer.readAt(tag, 100).riftOpenedAt);
        tag.putLong("RiftOpenedAt", 55);
        tag.putInt("Count", RiftRules.OPEN_COUNT - 1);
        assertEquals(-1, serializer.readAt(tag, 100).riftOpenedAt);
    }
    @Test void matureAndNoGrowthPhasesAdvanceInsideEachTick(){
        for(float growth:new float[]{0,20}){
            var a=AllayStormPhases.evaluate(16,16,growth,100,200,.1f,16384,18);
            var b=AllayStormPhases.evaluate(16,16,growth,100,200,.9f,16384,18);
            assertTrue(b.rotation()>a.rotation());assertTrue(b.conveyor()>a.conveyor());
            assertEquals(AllayStormPhases.evaluate(16,16,growth,100,200,16384,18),
                    AllayStormPhases.evaluate(16,16,growth,100,200,0,16384,18));
        }
    }
    private final AllayStormData.Serializer serializer = new AllayStormData.Serializer();
    private AllayStormData storm(int count, double rate) {
        var d = new AllayStormData();
        d.active = true; d.anchor = new BlockPos(4,128,-8); d.count = count; d.stormSeed = 123;
        d.creationRadius = AllayStormData.vortexRadius(count); d.finalCount = 65536; d.growthPerSecond = rate;
        d.finalRadius = rate > 0 ? AllayStormData.vortexRadius(d.finalCount) : d.creationRadius;
        d.createdAtGameTime = 100;
        d.dead.set(2); d.hp.put(3, 7.5f);
        return d;
    }
    private AllayStormPhases phase(AllayStormData d, long now) {
        return AllayStormPhases.evaluate(d.creationRadius, d.finalRadius, (float)d.growthPerSecond,
                d.phaseStartGameTime(), now, d.count, d.stormSeed);
    }
    @Test void growingStormRoundTripsFrozenLawAndLives() {
        var d = storm(16384,20); var restored = serializer.readAt(serializer.write(d,null), 20000);
        assertEquals(AllayStormData.vortexRadius(16384), restored.creationRadius, 1e-6f);
        assertEquals(AllayStormData.vortexRadius(65536), restored.finalRadius, 1e-6f);
        assertEquals(d.anchor, restored.anchor); assertEquals(d.dead, restored.dead); assertEquals(d.hp, restored.hp);
        assertEquals(phase(d,20000),phase(restored,20000));
    }
    @Test void fullyGrownStormKeepsOriginalGrowthWindow() {
        var d = storm(65536,20); var restored = serializer.readAt(serializer.write(d,null), 100000);
        assertEquals(20,restored.growthPerSecond);
        assertEquals(AllayStormData.vortexRadius(65536),restored.creationRadius,1e-6f);
        assertEquals(100,restored.createdAtGameTime); assertEquals(phase(d,100000),phase(restored,100000));
    }
    @Test void zeroGrowthKeepsFrozenCeilingAndAge() {
        var d = storm(4096,0); var restored = serializer.readAt(serializer.write(d,null), 20000);
        assertEquals(d.finalCount, restored.finalCount);
        assertEquals(AllayStormData.vortexRadius(4096),restored.finalRadius,1e-6f);
        assertEquals(phase(d,20000),phase(restored,20000));
    }
    @Test void radiusPinsTheAnchorAndFullPopulation() {
        assertEquals(4f, AllayStormData.vortexRadius(1024), 1e-6f);
        assertEquals(48f, AllayStormData.vortexRadius(65536), 1e-6f);
        assertTrue(AllayStormData.vortexRadius(131072) > 48f);
        for (double generated : new double[]{1024, 4096, 16384, 65536}) {
            double radius = AllayStormData.vortexRadius(generated);
            assertEquals(AllayStormData.RADIUS_COUNT_PER_BLOCK
                    + AllayStormData.RADIUS_DENSITY_SLOPE * radius, generated / radius, 1e-4);
        }
    }
    @Test void invalidPhaseKeepsGrowthAndOriginalMemberIdentityAcrossSaves() throws IOException {
        var d = storm(512, 20);
        d.dead.set(4);
        d.paused.set(4);
        var original = UUID.randomUUID();
        d.originalAllays.put(4, original);
        var spell = new CompoundTag();
        spell.putString("Test", "retained");
        d.spellState.put(3, spell);

        var tag = serializer.write(d, null);
        tag.putFloat("CreationRadius", 3.0f); // exceeds the current radius
        var recovered = serializer.readAt(tag, 20000);
        assertEquals(d.createdAtGameTime, recovered.createdAtGameTime);
        assertEquals(20000, recovered.phaseStartGameTime());
        assertEquals(20, recovered.growthPerSecond);
        assertEquals(d.finalCount, recovered.finalCount);
        assertEquals(AllayStormData.vortexRadius(d.count), recovered.creationRadius);
        assertEquals(d.dead, recovered.dead);
        assertEquals(d.paused, recovered.paused);
        assertEquals(d.hp, recovered.hp);
        assertEquals(original, recovered.originalAllays.get(4));
        assertEquals(spell, recovered.spellState.get(3));
        assertEquals(0, phase(recovered, 20000).rotation());

        var bytes = new ByteArrayOutputStream();
        NbtIo.writeCompressed(serializer.write(recovered, null), bytes);
        var diskTag = NbtIo.readCompressed(new ByteArrayInputStream(bytes.toByteArray()), NbtAccounter.unlimitedHeap());
        var reloaded = serializer.readAt(diskTag, 22000);
        var dimension = ResourceLocation.withDefaultNamespace("overworld");
        var id = new StormIdentity(dimension, StormAttackMembers.epoch(d.createdAtGameTime, d.stormSeed));
        var restoredId = new StormIdentity(dimension,
                StormAttackMembers.epoch(reloaded.createdAtGameTime, reloaded.stormSeed));
        var member = new StormInteractionSamples.Member(id, 4);
        assertEquals(member, StormInteractionSamples.Member.decode(restoredId, member.uuid()));
        assertEquals(recovered.phaseStartGameTime(), reloaded.phaseStartGameTime());
        assertEquals(reloaded.phaseStartGameTime(), StormVisualDefinition.of(reloaded).phaseStartedAt());
        assertEquals(phase(recovered, 22000), phase(reloaded, 22000));
    }

    @Test void excessiveFiniteRateIsCappedWithoutChangingTheCeiling() {
        var d = storm(8192, 20);
        var tag = serializer.write(d, null);
        tag.putDouble("GrowthRate", ServerConfig.MAX_STORM_GROWTH_PER_SECOND + 48);
        var recovered = serializer.readAt(tag, 20000);
        assertEquals(ServerConfig.MAX_STORM_GROWTH_PER_SECOND, recovered.growthPerSecond);
        assertEquals(d.finalCount, recovered.finalCount);
        assertEquals(d.createdAtGameTime, recovered.createdAtGameTime);
        assertEquals(20000, recovered.phaseStartGameTime());
        assertEquals(d.count, recovered.count);
    }

    @Test void invalidGrowthFreezesWithoutChangingIdentityOrLives() {
        for (int mode = 0; mode < 4; mode++) {
            CompoundTag tag = serializer.write(storm(16384, 20), null);
            switch (mode) {
                case 0 -> tag.putDouble("GrowthRate", Double.POSITIVE_INFINITY);
                case 1 -> tag.putDouble("GrowthRate", 1e300);
                case 2 -> tag.putString("GrowthRate", "20");
                case 3 -> tag.putString("FinalCount", "65536");
            }
            var recovered = serializer.readAt(tag, 20000);
            assertEquals(0, recovered.growthPerSecond);
            assertEquals(16384, recovered.finalCount);
            assertEquals(100, recovered.createdAtGameTime);
            assertEquals(20000, recovered.phaseStartGameTime());
            assertTrue(recovered.dead.get(2));
            assertEquals(7.5f, recovered.hpOf(3));
            assertEquals(0, phase(recovered, 20000).rotation());
            assertTrue(Float.isFinite(phase(recovered, 21000).rotation()));
        }
    }

    @Test void rollingBackTheClockRebasesPhaseButDoesNotReplaceTheStorm() {
        var d = storm(16384, 20);
        var recovered = serializer.readAt(serializer.write(d, null), 50);
        assertEquals(100, recovered.createdAtGameTime);
        assertEquals(50, recovered.phaseStartGameTime());
        assertEquals(20, recovered.growthPerSecond);
        assertEquals(d.finalCount, recovered.finalCount);
        var reloaded = serializer.readAt(serializer.write(recovered, null), 60);
        assertEquals(50, reloaded.phaseStartGameTime());
    }

    @Test void malformedDefinitionDoesNotInventAnActiveStorm() {
        var tag = serializer.write(storm(4096, 20), null);
        tag.putString("CreatedAt", "100");
        var recovered = serializer.readAt(tag, 20000);
        assertFalse(recovered.active);
        assertNull(serializer.write(recovered, null));
    }

    @Test void malformedMemberRecordsCannotChangeMemberZeroOrPoisonHealth() {
        var tag = serializer.write(storm(4096, 20), null);
        tag.putIntArray("HpIdx", new int[]{2, 3, 4, 5, 6, 7, 4096});
        tag.putIntArray("HpBits", new int[]{Float.floatToIntBits(10), Float.floatToIntBits(7.5f),
                Float.floatToIntBits(Float.NaN), Float.floatToIntBits(Float.POSITIVE_INFINITY),
                Float.floatToIntBits(-1), Float.floatToIntBits(25), Float.floatToIntBits(10)});
        var spell = new CompoundTag();
        spell.put("Entity", new CompoundTag());
        var invalidEntity = new CompoundTag();
        invalidEntity.putInt("Member", 1);
        invalidEntity.putString("Entity", "not a compound");
        var spells = new ListTag();
        spells.add(spell);
        spells.add(invalidEntity);
        tag.put("SpellState", spells);
        var original = new CompoundTag();
        original.putUUID("UUID", UUID.randomUUID()); // Member is absent, not member 0
        var originals = new ListTag();
        originals.add(original);
        tag.put("OriginalAllays", originals);

        var recovered = serializer.readAt(tag, 20000);
        assertTrue(recovered.spellState.isEmpty());
        assertTrue(recovered.originalAllays.isEmpty());
        assertEquals(2, recovered.hp.size());
        assertEquals(7.5f, recovered.hpOf(3));
        assertEquals(25f, recovered.hpOf(7));
    }
}
