package com.iridium126.createmanaindustry.compat.trickster;

import dev.enjarai.trickster.spell.SpellContext;
import net.minecraft.world.entity.Entity;

import java.util.function.Supplier;

public final class StormTricksterQuery {
    private static final ThreadLocal<SpellContext> CONTEXT = new ThreadLocal<>();
    private static final ThreadLocal<Entity> CANDIDATE = new ThreadLocal<>();

    private StormTricksterQuery() {}

    public static SpellContext context() { return CONTEXT.get(); }
    public static Entity candidate() { return CANDIDATE.get(); }

    public static <T> T withContext(SpellContext context, Supplier<T> operation) {
        return scoped(CONTEXT, context, operation);
    }

    public static <T> T withCandidate(Entity candidate, Supplier<T> operation) {
        return scoped(CANDIDATE, candidate, operation);
    }

    private static <T, V> T scoped(ThreadLocal<V> slot, V value, Supplier<T> operation) {
        V previous = slot.get();
        slot.set(value);
        try {
            return operation.get();
        } finally {
            if (previous == null) slot.remove();
            else slot.set(previous);
        }
    }
}
