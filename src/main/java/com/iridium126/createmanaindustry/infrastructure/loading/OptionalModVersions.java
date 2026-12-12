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
 * <p>The early mixin gate, the mod constructor and datapack conditions read these
 * requirements, so a version bump is a one-line change here. The metadata
 * intentionally keeps these dependencies optional without a {@code versionRange}:
 * NeoForge refuses to start when an optional dependency is installed but outside
 * its range, while CMI wants to fall back to vanilla behaviour for unsupported
 * builds.
 */
public final class OptionalModVersions {
    private static final Map<String, Requirement> BY_MOD_ID;

    /** Create-Biotech adapters target the API introduced in 2.0.1. */
    public static final Requirement CREATE_BIOTECH = new Requirement("create_biotech", "2.0.1", Comparison.AT_LEAST);
    /** Sable adapters track the API from this build onwards. */
    public static final Requirement SABLE = new Requirement("sable", "2.0.6", Comparison.AT_LEAST);
    /** The Sodium bridge is pinned to the API of 0.8.13; older builds stay on the vanilla path. */
    public static final Requirement SODIUM = new Requirement("sodium", "0.8.13", Comparison.AT_LEAST);
    /** Trickster spell/construct adapters target this build onwards. */
    public static final Requirement TRICKSTER = new Requirement("trickster", "2.0.0-beta.56", Comparison.AT_LEAST);
    /** Bits 'n' Bobs kinetics integration tracks the API from this build onwards. */
    public static final Requirement BITS_AND_BOBS = new Requirement("bits_n_bobs", "2.1.9-beta", Comparison.AT_LEAST);
    /** Hexcasting adapters and the Allay biome target this build onwards. */
    public static final Requirement HEXCASTING = new Requirement("hexcasting", "0.12.0-devel-pre-64", Comparison.AT_LEAST);
    /** Hexal tick JIT verification is pinned to this prepared build. */
    public static final Requirement HEXAL = new Requirement("hexal", "0.3.1-NEOFORGE-DEVEL-pre-15", Comparison.AT_LEAST);
    /** HexParse adapters target this build onwards. */
    public static final Requirement HEXPARSE = new Requirement("hexparse", "1.21.1-1.11.2.pre53", Comparison.AT_LEAST);
    /** Ars Nouveau Source integration targets this build onwards. */
    public static final Requirement ARS_NOUVEAU = new Requirement("ars_nouveau", "5.13.0", Comparison.AT_LEAST);
    /** Iris integration targets the pinned client build and its program pipeline. */
    public static final Requirement IRIS = new Requirement("iris", "1.8.14-beta.1", Comparison.AT_LEAST);
    /** JEI category adapters target this build onwards. */
    public static final Requirement JEI = new Requirement("jei", "19.39.0.368", Comparison.AT_LEAST);
    /** Voxy LOD ingest is pinned to the verified 0.2.15 build. */
    public static final Requirement VOXY = new Requirement("voxy", "0.2.15-beta", Comparison.AT_LEAST);

    static {
        BY_MOD_ID = Map.ofEntries(
                Map.entry(CREATE_BIOTECH.modId(), CREATE_BIOTECH),
                Map.entry(SABLE.modId(), SABLE),
                Map.entry(SODIUM.modId(), SODIUM),
                Map.entry(TRICKSTER.modId(), TRICKSTER),
                Map.entry(BITS_AND_BOBS.modId(), BITS_AND_BOBS),
                Map.entry(HEXCASTING.modId(), HEXCASTING),
                Map.entry(HEXAL.modId(), HEXAL),
                Map.entry(HEXPARSE.modId(), HEXPARSE),
                Map.entry(ARS_NOUVEAU.modId(), ARS_NOUVEAU),
                Map.entry(IRIS.modId(), IRIS),
                Map.entry(JEI.modId(), JEI),
                Map.entry(VOXY.modId(), VOXY));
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
