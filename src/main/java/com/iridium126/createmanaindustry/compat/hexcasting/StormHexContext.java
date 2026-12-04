package com.iridium126.createmanaindustry.compat.hexcasting;

import at.petrak.hexcasting.api.casting.eval.CastingEnvironment;
import com.iridium126.createmanaindustry.content.allaystorm.StormInteractions;
import com.iridium126.createmanaindustry.content.allaystorm.StormMemberProxy;
import net.minecraft.server.level.ServerLevel;

import java.util.UUID;
import java.util.function.Supplier;

public final class StormHexContext {
    private static final ThreadLocal<CastingEnvironment> ENVIRONMENT = new ThreadLocal<>();

    private StormHexContext() {}

    public static CastingEnvironment environment() { return ENVIRONMENT.get(); }

    public static UUID source(CastingEnvironment env) { return StormInteractions.player(env.getCastingEntity()); }

    public static <T> T with(CastingEnvironment env, Supplier<T> action) {
        var previous = ENVIRONMENT.get();
        ENVIRONMENT.set(env);
        try {
            return action.get();
        } finally {
            if (previous == null) ENVIRONMENT.remove();
            else ENVIRONMENT.set(previous);
        }
    }

    public static StormMemberProxy resolve(ServerLevel level, UUID uuid) {
        var env = environment();
        if (env != null && env.getWorld() != level) return null;
        return StormMemberProxy.resolveSpell(level, env == null ? null : source(env), uuid);
    }

    public static StormMemberProxy inRange(CastingEnvironment env, StormMemberProxy member) {
        var current = StormMemberProxy.resolveSpell(env.getWorld(), source(env), member.getUUID());
        return current != null && env.isEntityInRange(current) ? current : null;
    }
}
