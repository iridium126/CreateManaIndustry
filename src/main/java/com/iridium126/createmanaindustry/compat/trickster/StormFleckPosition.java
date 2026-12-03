package com.iridium126.createmanaindustry.compat.trickster;

import com.iridium126.createmanaindustry.CreateManaIndustry;
import com.iridium126.createmanaindustry.content.allaystorm.StormMemberProxy;
import dev.enjarai.trickster.EndecTomfoolery;
import dev.enjarai.trickster.fleck.FleckPosition;
import io.wispforest.endec.Endec;
import io.wispforest.endec.StructEndec;
import io.wispforest.endec.impl.StructEndecBuilder;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.Level;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.joml.Vector3fc;

import java.util.UUID;

public record StormFleckPosition(UUID member, Vector3fc offset, boolean head) implements FleckPosition {
    public static final ResourceLocation ID = CreateManaIndustry.modLoc("storm_member");
    public static final StructEndec<StormFleckPosition> ENDEC = StructEndecBuilder.of(
            EndecTomfoolery.UUID.fieldOf("member", StormFleckPosition::member),
            EndecTomfoolery.VECTOR_3F_ENDEC.fieldOf("offset", StormFleckPosition::offset),
            Endec.BOOLEAN.fieldOf("head", StormFleckPosition::head), StormFleckPosition::new);

    public static FleckPosition replace(FleckPosition vanilla, StormMemberProxy member) {
        return switch (vanilla) {
            case dev.enjarai.trickster.fleck.EntityHeadPosition position ->
                    new StormFleckPosition(member.getUUID(), position.position(), true);
            case dev.enjarai.trickster.fleck.EntityPosition position ->
                    new StormFleckPosition(member.getUUID(), position.position(), false);
            default -> vanilla;
        };
    }

    @Override public Vector3f getPos(Level level, float partialTick) {
        return level.isClientSide() ? Client.position(this) : null;
    }

    @Override public Quaternionf transformFacing(Vector3fc facing, Level level, float partialTick) {
        var rotation = FleckPosition.super.transformFacing(facing, level, partialTick);
        return head && level.isClientSide() ? Client.facing(this, rotation) : rotation;
    }

    @Override public ResourceLocation getId() { return ID; }

    private static final class Client {
        static Vector3f position(StormFleckPosition position) {
            var runtime = com.iridium126.createmanaindustry.client.particles.engine.ParticleRuntime.INSTANCE;
            var sample = runtime.stormPose(position.member);
            if (sample == null) return null;
            var offset = new Vector3f(position.offset);
            if (position.head) {
                var motion = sample.velocity();
                offset.rotateX((float) -Math.atan2(motion.y, motion.horizontalDistance()));
                offset.rotateY((float) Math.atan2(motion.x, motion.z));
                offset.y += net.minecraft.world.entity.EntityType.ALLAY.getDimensions().eyeHeight() * runtime.stormScale(sample.member());
            }
            return offset.add(sample.position().toVector3f());
        }

        static Quaternionf facing(StormFleckPosition position, Quaternionf facing) {
            var sample = com.iridium126.createmanaindustry.client.particles.engine.ParticleRuntime.INSTANCE.stormPose(position.member);
            if (sample == null) return facing;
            var motion = sample.velocity();
            return facing.premul(new Quaternionf().rotationYXZ((float) Math.atan2(motion.x, motion.z),
                    (float) -Math.atan2(motion.y, motion.horizontalDistance()), 0));
        }
    }
}
