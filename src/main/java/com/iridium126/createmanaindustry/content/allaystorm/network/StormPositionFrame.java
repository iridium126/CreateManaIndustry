package com.iridium126.createmanaindustry.content.allaystorm.network;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.world.phys.Vec3;

/** Exact GPU origin. The sample tick doubles as sequence within an authority generation. */
public record StormPositionFrame(long generation, float x, float y, float z) {
    public StormPositionFrame(long generation, Vec3 center) {
        this(generation, (float) center.x, (float) center.y, (float) center.z);
    }

    /** Pack a committed interaction row into the same layout as a direct GPU snapshot. */
    public boolean append(float[] rows, int offset, StormInteractionPackets.Sample sample) {
        var position = sample.position();
        var velocity = sample.velocity();
        double dx = position.x - x, dy = position.y - y, dz = position.z - z;
        if (!(Math.abs(dx) <= 320 && Math.abs(dy) <= 320 && Math.abs(dz) <= 320
                && Math.abs(velocity.x) <= 32 && Math.abs(velocity.y) <= 32 && Math.abs(velocity.z) <= 32)) return false;
        rows[offset] = sample.member();
        rows[offset + 1] = 0;
        rows[offset + 2] = (float) dx;
        rows[offset + 3] = (float) dy;
        rows[offset + 4] = (float) dz;
        rows[offset + 5] = (float) velocity.x;
        rows[offset + 6] = (float) velocity.y;
        rows[offset + 7] = (float) velocity.z;
        return true;
    }

    void write(RegistryFriendlyByteBuf buffer) {
        buffer.writeVarLong(generation);
        buffer.writeFloat(x).writeFloat(y).writeFloat(z);
    }

    static StormPositionFrame read(RegistryFriendlyByteBuf buffer) {
        return new StormPositionFrame(buffer.readVarLong(), buffer.readFloat(), buffer.readFloat(), buffer.readFloat());
    }

    public boolean valid(long expected, double centerX, double centerY, double centerZ) {
        return generation == expected && Math.abs(x - centerX) <= 320
                && Math.abs(y - centerY) <= 320 && Math.abs(z - centerZ) <= 320;
    }
}
