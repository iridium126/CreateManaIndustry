package com.iridium126.createmanaindustry.bootstrap;

import cpw.mods.jarhandling.JarContents;
import java.net.URI;
import java.nio.file.FileSystems;
import java.nio.file.Path;
import java.util.Map;
import net.neoforged.neoforgespi.ILaunchContext;
import net.neoforged.neoforgespi.locating.IDiscoveryPipeline;
import net.neoforged.neoforgespi.locating.IModFileCandidateLocator;
import net.neoforged.neoforgespi.locating.IncompatibleFileReporting;
import net.neoforged.neoforgespi.locating.ModFileDiscoveryAttributes;
import net.neoforged.neoforgespi.locating.ModFileLoadingException;

/** Exposes CMI and its optional Braid module from the bootstrap service layer. */
public final class CMIModLocator implements IModFileCandidateLocator {
    @Override
    public void findCandidates(ILaunchContext context, IDiscoveryPipeline pipeline) {
        addEmbedded("/META-INF/jars/createmanaindustry.jar", pipeline, false);
        if (TricksterJarPatchService.needsBraid()) {
            addEmbedded(TricksterJarPatchService.BRAID_RESOURCE, pipeline, true);
        }
    }

    @SuppressWarnings("resource") // FML keeps the nested filesystem open for the mod's lifetime.
    private static void addEmbedded(String name, IDiscoveryPipeline pipeline, boolean required) {
        try {
            var resource = CMIModLocator.class.getResource(name);
            // Development loads CMI from its source set and only embeds Braid.
            if (resource == null && !required) return;
            if (resource == null) throw new IllegalStateException("Missing resource " + name);
            var nestedPath = Path.of(resource.toURI());
            var uri = new URI("jij:" + nestedPath.toAbsolutePath().toUri().getRawSchemeSpecificPart()).normalize();
            var fileSystem = FileSystems.newFileSystem(uri, Map.of("packagePath", nestedPath));
            var loaded = pipeline.addJarContent(JarContents.of(fileSystem.getPath("/")),
                    ModFileDiscoveryAttributes.DEFAULT, IncompatibleFileReporting.ERROR);
            if (loaded.isEmpty()) throw new IllegalStateException("Embedded mod was not discovered");
        } catch (Exception e) {
            var failure = new ModFileLoadingException("Failed to load embedded mod " + name);
            failure.initCause(e);
            throw failure;
        }
    }
}
