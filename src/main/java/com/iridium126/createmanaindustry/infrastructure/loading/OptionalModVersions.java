package com.iridium126.createmanaindustry.infrastructure.loading;

import java.util.Map;
import net.neoforged.fml.ModList;
import net.neoforged.neoforgespi.language.IModFileInfo;
import org.apache.maven.artifact.versioning.ArtifactVersion;
import org.apache.maven.artifact.versioning.DefaultArtifactVersion;

/**
 * Single source of truth for optional integrations whose version decides whether
 * their adapters run.
 *
 * <p>Both the early mixin gate and the mod constructor read these requirements, so
 * a version bump is a one-line change here. The metadata intentionally keeps these
 * dependencies optional without a {@code versionRange}: NeoForge refuses to start
 * when an optional dependency is installed but outside its range, while CMI wants
 * to fall back to vanilla behaviour for unsupported builds.
 */
public final class OptionalModVersions {
    private static final Map<String, Requirement> BY_MOD_ID;

    /** Create-Biotech adapters target the API introduced in 2.0.1. */
    public static final Requirement CREATE_BIOTECH = new Requirement("create_biotech", "2.0.1", Comparison.AT_LEAST);
    /** Sable adapters track the API from this build onwards. */
    public static final Requirement SABLE = new Requirement("sable", "2.0.6", Comparison.AT_LEAST);

    static {
        BY_MOD_ID = Map.of(CREATE_BIOTECH.modId(), CREATE_BIOTECH, SABLE.modId(), SABLE);
    }

    private OptionalModVersions() {}

    public static Requirement forModId(String modId) {
        return BY_MOD_ID.get(modId);
    }

    /** Mirrors {@link #active(Requirement)} for the mod-file view used while mixins are selected. */
    public static boolean supports(Requirement requirement, IModFileInfo file) {
        return file.getMods().stream().anyMatch(info ->
                info.getModId().equals(requirement.modId()) && requirement.supports(info.getVersion()));
    }

    public static boolean active(Requirement requirement) {
        return ModList.get().getModContainerById(requirement.modId())
                .map(mod -> requirement.supports(mod.getModInfo().getVersion()))
                .orElse(false);
    }

    public enum Comparison {
        /** Only the declared build is accepted. */
        EXACT,
        /** The declared build and every later build are accepted. */
        AT_LEAST
    }

    public record Requirement(String modId, ArtifactVersion version, Comparison comparison) {
        public Requirement(String modId, String version, Comparison comparison) {
            this(modId, new DefaultArtifactVersion(version), comparison);
        }

        public boolean supports(ArtifactVersion candidate) {
            int compared = candidate.compareTo(version);
            return comparison == Comparison.EXACT ? compared == 0 : compared >= 0;
        }
    }
}
