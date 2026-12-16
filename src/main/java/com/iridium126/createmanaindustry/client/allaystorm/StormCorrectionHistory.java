package com.iridium126.createmanaindustry.client.allaystorm;

import com.iridium126.createmanaindustry.client.particles.engine.ParticleSpace;

import java.util.LinkedHashMap;
import net.minecraft.world.phys.Vec3;

/** Sparse playback state. Only brackets crossing the local clock need per-tick work. */
final class StormCorrectionHistory {
    static final int LIMIT = 4096;
    record Sample(long tick, Vec3 position, Vec3 velocity) {}
    private record Bracket(Sample from, Sample to, float trust) {}
    private final LinkedHashMap<Integer, Sample> latest = new LinkedHashMap<>();
    private final LinkedHashMap<Integer, Bracket> pending = new LinkedHashMap<>();
    private long lastPlayback = Long.MIN_VALUE;

    void clear() {
        latest.clear();
        pending.clear();
        lastPlayback = Long.MIN_VALUE;
    }

    void invalidate(int member) {
        latest.remove(member);
        pending.remove(member);
    }

    void accept(int member, Sample next, long now, boolean handoff, StormFeedbackPort out) {
        if (next.tick < now - 16 || next.tick > now + 5) return;
        Sample prior = latest.get(member);
        if (prior != null && prior.tick >= next.tick) return;
        invalidate(member);
        if (latest.size() == LIMIT) invalidate(latest.firstEntry().getKey());
        latest.put(member, next);
        float trust = handoff ? .65f : 1f;
        if (prior != null && next.tick - prior.tick <= 12) {
            double span = (next.tick - prior.tick) * .05;
            double miss = prior.position.add(prior.velocity.scale(span)).distanceTo(next.position);
            boolean turn = prior.velocity.dot(next.velocity) < 0 || miss > 1;
            if (turn) trust = Math.min(trust, .7f);
            if (!turn && prior.tick <= now && now < next.tick) {
                pending.put(member, new Bracket(prior, next, trust));
                emit(member, interpolate(prior, next, now), trust, out);
                return;
            }
        }
        emit(member, next, trust, out);
    }

    void advance(long now, StormFeedbackPort out) {
        if (pending.isEmpty() || now <= lastPlayback) return;
        lastPlayback = now;
        var it = pending.entrySet().iterator();
        while (it.hasNext()) {
            var entry = it.next();
            Bracket b = entry.getValue();
            boolean done = now >= b.to.tick;
            if (now <= b.to.tick + 16)
                emit(entry.getKey(), done ? b.to : interpolate(b.from, b.to, now), b.trust, out);
            if (done) it.remove();
        }
    }

    static Sample interpolate(Sample a, Sample b, long tick) {
        double span = (b.tick - a.tick) * .05;
        double u = (double)(tick - a.tick) / (b.tick - a.tick);
        Vec3 line = a.position.lerp(b.position, u);
        Vec3 curve = a.position.lerp(b.position, u*u*(3-2*u))
                .add(a.velocity.scale(span*u*(1-u)*(1-u))).subtract(b.velocity.scale(span*u*u*(1-u)));
        // Limit overshoot near abrupt turns and avoid injecting a derivative spike.
        Vec3 bend = curve.subtract(line);
        if (bend.lengthSqr() > .0625) curve = line.add(bend.normalize().scale(.25));
        return new Sample(tick, curve, a.velocity.lerp(b.velocity, u));
    }

    private static void emit(int member, Sample sample, float trust, StormFeedbackPort out) {
        Vec3 p = sample.position, v = sample.velocity;
        out.correction(member, ParticleSpace.storm().localX(p.x), ParticleSpace.storm().localY(p.y), ParticleSpace.storm().localZ(p.z), (sample.tick & 0x1fffffL)*.05f,
                (float)v.x, (float)v.y, (float)v.z, trust);
    }
}
