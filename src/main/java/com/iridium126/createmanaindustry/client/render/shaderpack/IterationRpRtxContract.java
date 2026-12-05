package com.iridium126.createmanaindustry.client.render.shaderpack;

import java.util.regex.Pattern;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import net.irisshaders.iris.gl.texture.InternalTextureFormat;
import net.irisshaders.iris.gl.texture.PixelFormat;
import net.irisshaders.iris.gl.texture.PixelType;
import net.irisshaders.iris.gl.texture.TextureType;
import net.irisshaders.iris.shaderpack.ImageInformation;

/** Source checks for the v0.8.31 RTX research and the original empty reflection pass. */
public final class IterationRpRtxContract {
    private static final String COMPOSITE = "Lib/Programs/Composite/";
    private static final Pattern EMPTY_VERTEX = Pattern.compile(
            "voidmain\\(\\)\\{gl_Position=vec4\\(0\\.0,0\\.0,-2\\.0,1\\.0\\);}");
    private static final Pattern EMPTY_FRAGMENT = Pattern.compile("voidmain\\(\\)\\{discard;}");
    private static final Pattern HIGH_TARGET = Pattern.compile("\\b(colortex|colorimg)(1[89]|2[0-2])\\b");
    private static final Pattern DXR_RESERVED = Pattern.compile("(?m)(?:binding\\s*=\\s*|^bufferObject\\.)(?:13|14|15)\\b[^;\\r\\n]*(?:\\bbuffer\\b|=)");
    private static final String RR_BRANCH = "#if SR_ENABLE == 1 && SR_USING_ALGO == SR_ALGO_DLSSRR";
    public static final String CAPTURE = "cmi_RrCapture";
    public static final String NRD_CAPTURE = "cmi_NrdCapture";
    public static final String NRD_OUTPUT = "cmi_NrdOutput";
    public static final String SIGMA_CAPTURE = "cmi_SigmaCapture", SIGMA_OUTPUT = "cmi_SigmaOutput";
    public static final String DXR_MODE = "cmi_DxrMode";
    public static final int DXR_COVERAGE_BINDING = 13, DXR_RAYS_BINDING = 14, DXR_HITS_BINDING = 15;
    private static final String GUIDE_IMAGES = """

            image.cmiRrImage18=cmiRrTex18 RGBA RGBA16F HALF_FLOAT false true 1.0 1.0
            image.cmiRrImage19=cmiRrTex19 RGBA RGBA16F HALF_FLOAT false true 1.0 1.0
            image.cmiRrImage20=cmiRrTex20 RGBA RGBA16F HALF_FLOAT false true 1.0 1.0
            image.cmiRrImage21=cmiRrTex21 RED R32F FLOAT false true 1.0 1.0
            image.cmiRrImage22=cmiRrTex22 RED R16F HALF_FLOAT false true 1.0 1.0
            """;

    private IterationRpRtxContract() {}

    /** A ray may reach DXR only within a section certified against the active voxel image. */
    public static Map<String, String> dxrSources(ShaderPackInventory inventory) {
        if (!matches(inventory) || inventory.sources().values().stream().anyMatch(source ->
                DXR_RESERVED.matcher(ShaderPackInventory.code(source)).find())) return Map.of();
        try {
            String diffuseName = COMPOSITE + "DiffuseTracing_FS.glsl";
            String traceName = "Lib/PathTracing/Tracer/SpecularTracer.glsl";
            String specularName = COMPOSITE + "SpecularTracing_FS.glsl";
            String diffuse = inventory.source(diffuseName), trace = inventory.source(traceName);
            String specular = inventory.source(specularName);
            String shapeInclude = "#include \"/Lib/PathTracing/Voxelizer/BlockShape.glsl\"";
            String tracerInclude = "#include \"/Lib/PathTracing/Tracer/SpecularTracer.glsl\"";
            if (diffuse == null || trace == null || specular == null) return Map.of();
            diffuse = change(diffuse, shapeInclude, shapeInclude + "\n" + DXR_CELL);
            diffuse = wrapDxrMain(dxrStart(diffuse, "PT_DIFFUSE_TRACING_DISTANCE", false));
            specular = change(specular, tracerInclude, DXR_CELL + "\n#define CMI_DXR_SPECULAR\n" + tracerInclude);
            specular = wrapDxrMain(specular.replaceAll("(?m)(^[ \\t]*)(imageStore\\(FBIMG_SST_TEMPORAL,)", "$1if (cmi_DxrMode != 1) $2"));
            trace = dxrStart(trace, "PT_SPECULAR_TRACING_DISTANCE", true);
            return Map.of(diffuseName, diffuse, traceName, trace, specularName, specular);
        } catch (IllegalArgumentException changed) {
            return Map.of();
        }
    }

    private static String wrapDxrMain(String source) {
        return change(source, "void main(", "void cmiDxrMain(") + "\nvoid main() { cmiDxrMain(); if (cmi_DxrMode == 1) discard; }\n";
    }

    private static String dxrStart(String source, String limit, boolean sharedInclude) {
        String original = "for (int i = 0; i < " + limit + "; i++){";
        String start = """
                int cmiDxrStart = 0;
                #if defined CMI_DXR_SPECULAR || defined CMI_DXR_DIFFUSE
                    cmiDxrStart = cmiDxrPrefix(ray, voxelCoord, totalStep, tracingNext, rayLength, int(%s));
                #endif
                for (int i = cmiDxrStart; i < %s; i++){
                """.formatted(limit, limit);
        return change(source, original, sharedInclude ? start : "#define CMI_DXR_DIFFUSE\n" + start);
    }

    private static final String DXR_CELL = """
            layout(std430, binding = 13) readonly buffer CmiIterationRpCoverage { uint cmiDxrCoverage[]; };
            layout(std430, binding = 14) writeonly buffer CmiIterationRpRays { vec4 cmiDxrRays[]; };
            layout(std430, binding = 15) readonly buffer CmiIterationRpHits { uvec4 cmiDxrHits[]; };
            uniform int cmi_DxrMode;
            uniform ivec2 cmi_DxrExtent;
            uniform ivec3 cmi_DxrAnchor;
            bool cmiDxrTried = false;

            int cmiDxrPrefix(Ray ray, inout vec3 cell, inout vec3 steps, inout vec3 entryAxis,
                    inout float distance, int budget) {
                if (cmi_DxrMode == 0 || cmiDxrTried) return 0;
                cmiDxrTried = true;
                ivec2 pixel = ivec2(gl_FragCoord.xy);
                ivec3 grid = textureSize(voxelData3D, 0);
                ivec3 voxelWorld = ivec3(floor(cameraPosition)) - grid / 2;
                vec3 localOrigin = ray.ori + vec3(voxelWorld - cmi_DxrAnchor);
                ivec3 section = (ivec3(floor(localOrigin)) + cmi_DxrAnchor) >> 4;
                ivec3 base = ivec3(cmiDxrCoverage[0], cmiDxrCoverage[1], cmiDxrCoverage[2]);
                ivec3 tile = section - base;
                bool valid = all(greaterThanEqual(tile, ivec3(0))) && all(lessThan(tile, ivec3(5, 3, 5)))
                    && all(greaterThan(abs(ray.dir), vec3(1e-5))) && all(greaterThanEqual(pixel, ivec2(0)))
                    && all(lessThan(pixel, cmi_DxrExtent)) && budget > 5;
                uint row = valid ? uint(tile.x + 5 * (tile.z + 5 * tile.y)) : 0u;
                valid = valid && cmiDxrCoverage[4u + 130u * row + 1u] != 0u;
                if (valid) {
                    float firstBlock = floor(texelFetch(voxelData3D, ivec3(cell), 0).z * 65535.0 - 999.9);
                    valid = abs(firstBlock) > 5999.0;
                }
                vec3 boxMin = vec3(section * 16 - cmi_DxrAnchor);
                vec3 exitFace = boxMin + max(ray.sdir, 0.0) * 16.0;
                vec3 farT = (exitFace - localOrigin) * ray.rdir;
                float limit = min(min(farT.x, min(farT.y, farT.z)) - 0.002, float(budget - 1));
                valid = valid && limit > 2.0;
                uint i = uint(pixel.y * cmi_DxrExtent.x + pixel.x);
                if (cmi_DxrMode == 1) {
                    if (valid) {
                        cmiDxrRays[i * 2u] = vec4(localOrigin, 0.0);
                        cmiDxrRays[i * 2u + 1u] = vec4(ray.dir, limit);
                    }
                    discard;
                }
                if (!valid) return 0;
                uvec4 hit = cmiDxrHits[i];
                if (hit.w == 2u) return 0;
                float traced = uintBitsToFloat(hit.x);
                bool miss = hit.y == 0xffffffffu;
                if (!(traced >= 0.003 && traced <= limit + 0.0002) || (miss && abs(traced - limit) > 0.0002)) return 0;
                float advance = miss ? traced - 0.002 : traced + 0.002;
                vec3 nextCell = floor(ray.ori + ray.dir * advance);
                vec3 advanceCells = (nextCell - cell) * ray.sdir;
                float count = advanceCells.x + advanceCells.y + advanceCells.z;
                if (count < 2.0 || count >= float(budget - 1) || any(lessThan(advanceCells, vec3(0.0)))) return 0;
                float nextBlock = floor(texelFetch(voxelData3D, ivec3(nextCell), 0).z * 65535.0 - 999.9);
                if (miss ? abs(nextBlock) <= 5999.0 : nextBlock < 0.0 || nextBlock > 1.0) return 0;
                vec3 updated = steps + advanceCells * abs(ray.rdir);
                vec3 nearT = mix(vec3(-1.0), updated - abs(ray.rdir), greaterThan(advanceCells, vec3(0.0)));
                float entry = max(nearT.x, max(nearT.y, nearT.z));
                vec3 axis = step(vec3(entry - 0.0002), nearT);
                if (dot(axis, axis) != 1.0 || (!miss && abs(entry - traced) > 0.002)) return 0;
                cell = nextCell;
                steps = updated;
                entryAxis = axis;
                distance = entry;
                return int(count);
            }
            """;

    public static boolean matches(ShaderPackInventory inventory) {
        return inventory.containsCode(COMPOSITE + "DiffuseTracing_FS.glsl", "imageStore\\s*\\(\\s*colorimg20\\b")
                && inventory.containsCode(COMPOSITE + "SpecularVolumetric_FS.glsl", "imageStore\\s*\\(\\s*colorimg21\\b")
                && inventory.containsCode(COMPOSITE + "Translucent_FS.glsl", "imageStore\\s*\\(\\s*colorimg20\\s*,[^;]*rrRoughness")
                && inventory.containsCode(COMPOSITE + "Volumetric_FS.glsl", "\\bcolor\\s*\\*=\\s*16\\.0\\s*;")
                && inventory.containsCode(COMPOSITE + "TAA.glsl", "\\bframebuffer_mainTemporal\\b")
                && inventory.containsCode("shaders.properties", "(?m)^flip\\.composite45\\.colortex0=false\\s*$");
    }

    public static boolean emptyReflectionPass(String vertex, String fragment) {
        return EMPTY_VERTEX.matcher(body(vertex)).matches() && EMPTY_FRAGMENT.matcher(body(fragment)).matches();
    }

    /**
     * Stock Iris 1.8 only binds colortex0-15. Use relative custom images for the external
     * guides. These images retain their identity across passes, including colortex20's
     * intentional change from scene color to normal/roughness in composite50. This
     * variant takes exposure from pixelData2D. CMI controls the render extent, so
     * the external mod's pre-exposure and colortex17 publication are unnecessary.
     */
    public static Map<String, String> rayReconstructionSources(ShaderPackInventory inventory) {
        if (!matches(inventory)) throw new IllegalArgumentException("IterationRP Ray Reconstruction source contract changed");
        var sources = new TreeMap<>(inventory.sources());
        sources.replaceAll((path, source) -> {
            if (path.endsWith(".properties")) return source;
            if (path.equals(COMPOSITE + "Exposure_CS.glsl"))
                source = source.replaceAll("(?m)^([ \\t]*)(?:layout\\(r32f\\).*\\bcolorimg17|imageStore\\(colorimg17)[^\\r\\n]*", "$1");
            String typed = source.replaceAll(
                    "layout\\s*\\(\\s*rgba16f\\s*\\)(\\s*writeonly\\s+uniform\\s+image2D\\s+colorimg22\\b)", "layout(r16f)$1");
            return HIGH_TARGET.matcher(typed).replaceAll(match ->
                    (match.group(1).equals("colorimg") ? "cmiRrImage" : "cmiRrTex") + match.group(2));
        });
        String properties = sources.get("shaders.properties").replaceAll(
                "(?m)^size\\.buffer\\.colortex17\\s*=.*$", "");
        sources.put("shaders.properties", properties + GUIDE_IMAGES);
        return Map.copyOf(sources);
    }

    /** Keeps the original scene and histories available while exercising the RR guides. */
    public static Map<String, String> diagnosticSources(ShaderPackInventory inventory) {
        if (!matches(inventory) || !inventory.containsCode("Lib/Settings.glsl", "#define\\s+PIXELDATA_EXPOSURE\\s+0\\b"))
            return Map.of();
        try {
            var edits = new TreeMap<String, String>();
            String solid = inventory.source(COMPOSITE + "Soild_FS.glsl");
            solid = declarations(solid, "layout(rgba16f) writeonly uniform image2D cmiRrImage18;", "void main(");
            solid = change(solid, "MaterialMask materialMask \t= CalculateMasks(gbuffer.materialID);", """
                    MaterialMask materialMask = CalculateMasks(gbuffer.materialID);
                    if (cmi_RrCapture) imageStore(cmiRrImage18, texelCoord, vec4(gbuffer.albedo, 0.0));
                    """);
            edits.put(COMPOSITE + "Soild_FS.glsl", solid);

            String specular = inventory.source(COMPOSITE + "SpecularVolumetric_FS.glsl");
            int guideBegin = specular.indexOf(RR_BRANCH, specular.indexOf("float specular = 1.0;"));
            int guideEnd = specular.indexOf("#else", specular.indexOf("imageStore(colorimg19,", guideBegin));
            String guide = specular.substring(guideBegin + RR_BRANCH.length(), guideEnd)
                    .replace("colorimg19", "cmiRrImage19").replaceAll("\\bspecular\\b", "rrReflectance");
            specular = declarations(specular, """
                    layout(rgba16f) writeonly uniform image2D cmiRrImage19;
                    layout(r32f) writeonly uniform image2D cmiRrImage21;
                    """, "void main(");
            specular = change(specular, "float specular = 1.0;", """
                    float specular = 1.0;
                    if (cmi_RrCapture) {
                        float rrReflectance = 1.0;
                    """ + guide + """
                        if (hitDist > 0.0) imageStore(cmiRrImage21, texelCoord, vec4(hitDist));
                    }
                    """);
            edits.put(COMPOSITE + "SpecularVolumetric_FS.glsl", specular);

            String translucent = inventory.source(COMPOSITE + "Translucent_FS.glsl");
            translucent = declarations(translucent, "layout(rgba16f) writeonly uniform image2D cmiRrImage20;", "void main(");
            translucent = change(translucent, "float waterDist \t\t\t\t= length(viewPos)", """
                    if (cmi_RrCapture && abs(depth) < 1.0)
                        imageStore(cmiRrImage20, texelCoord, vec4(gbuffer.worldNormal, gbuffer.material.roughness));
                    float waterDist = length(viewPos)""");
            edits.put(COMPOSITE + "Translucent_FS.glsl", translucent);

            String dof = declarations(inventory.source(COMPOSITE + "Dof_FS.glsl"),
                    "layout(r16f) writeonly uniform image2D cmiRrImage22;\n#define CMI_RR_DOF",
                    "#include \"/Lib/IndividualFunctions/DOF.glsl\"");
            edits.put(COMPOSITE + "Dof_FS.glsl", dof);
            String dofFunction = inventory.source("Lib/IndividualFunctions/DOF.glsl");
            dofFunction = dofFunction.replace("return vec4(dof, blendedDepth);", """
                    #ifdef CMI_RR_DOF
                        if (cmi_RrCapture) imageStore(cmiRrImage22, texelCoord, vec4(dot(dof - currData.rgb, vec3(0.25, 0.5, 0.25))));
                    #endif
                    return vec4(dof, blendedDepth);""").replace("return vec4(dof, 0.0);", """
                    #ifdef CMI_RR_DOF
                        if (cmi_RrCapture) imageStore(cmiRrImage22, texelCoord, vec4(dot(dof - currData.rgb, vec3(0.25, 0.5, 0.25))));
                    #endif
                    return vec4(dof, 0.0);""");
            if (!ShaderPackInventory.code(dofFunction).contains("#ifdef CMI_RR_DOF")) return Map.of();
            edits.put("Lib/IndividualFunctions/DOF.glsl", dofFunction);
            return Map.copyOf(edits);
        } catch (IllegalArgumentException | IndexOutOfBoundsException changed) {
            return Map.of();
        }
    }

    /** Attach private images after Iris parses the pack's own declarations. Iris owns their lifetime. */
    public static List<ImageInformation> addGuideImages(List<ImageInformation> stock, boolean rr, boolean nrd) {
        if (!rr && !nrd) return stock;
        var images = new ArrayList<>(stock);
        if (rr) {
            addGuidePlanes(images, "cmiRr");
            for (String scene : List.of("cmiRrOpaque", "cmiRrSpecular", "cmiRrScene"))
                addGuide(images, scene + "Image", scene, InternalTextureFormat.RGBA16F);
        }
        if (nrd) {
            addGuidePlanes(images, "cmiNrd");
            addGuide(images, "cmiNrdSigmaInImage", "cmiNrdSigmaIn", InternalTextureFormat.RGBA16F);
            addGuide(images, "cmiNrdSigmaOutImage", "cmiNrdSigmaOut", InternalTextureFormat.R16F);
        }
        return images;
    }

    private static void addGuidePlanes(List<ImageInformation> images, String prefix) {
        for (int i = 18; i <= 20; i++) addGuide(images, prefix + "Image" + i, prefix + "Tex" + i, InternalTextureFormat.RGBA16F);
        addGuide(images, prefix + "Image21", prefix + "Tex21", InternalTextureFormat.R32F);
        addGuide(images, prefix + "Image22", prefix + "Tex22", InternalTextureFormat.R16F);
    }

    private static void addGuide(List<ImageInformation> images, String name, String sampler, InternalTextureFormat format) {
        for (var image : images)
            if (name.equals(image.name()) || sampler.equals(image.samplerName()))
                throw new IllegalArgumentException("IterationRP RTX image name already in use: " + name);
        boolean rgba = format == InternalTextureFormat.RGBA16F;
        images.add(new ImageInformation(name, sampler, TextureType.TEXTURE_2D, rgba ? PixelFormat.RGBA : PixelFormat.RED,
                format, format == InternalTextureFormat.R32F ? PixelType.FLOAT : PixelType.HALF_FLOAT,
                0, 0, 0, false, true, 1, 1));
    }

    /** Keeps the native opaque scene for SSR while passing the unfiltered counterpart to RR. */
    public static Map<String, String> liveRayReconstructionSources(ShaderPackInventory inventory) {
        var guides = diagnosticSources(inventory);
        if (guides.isEmpty()) return guides;
        try {
            var edits = new TreeMap<>(guides);
            String diffuse = declarations(inventory.source(COMPOSITE + "DiffuseTracing_FS.glsl"),
                    "layout(rgba16f) writeonly uniform image2D cmiRrImage20;", "void main(");
            diffuse = change(diffuse, "framebuffer_mainOutput = vec4(max(lighting * 100.0, vec3(0.0)), 0.0);", """
                    framebuffer_mainOutput = vec4(max(lighting * 100.0, vec3(0.0)), 0.0);
                    if (cmi_RrCapture) imageStore(cmiRrImage20, texelCoord, framebuffer_mainOutput);
                    """);
            edits.put(COMPOSITE + "DiffuseTracing_FS.glsl", diffuse);

            String solid = declarationsWithoutCapture(edits.get(COMPOSITE + "Soild_FS.glsl"), """
                    uniform sampler2D cmiRrTex20;
                    layout(rgba16f) writeonly uniform image2D cmiRrOpaqueImage;
                    """, "void main(");
            solid = change(solid, "vec3 color = vec3(0.0);", """
                    vec3 color = vec3(0.0);
                    vec3 cmiFilteredDiffuse = vec3(0.0);
                    vec3 cmiRawOpaque = vec3(0.0);
                    """);
            solid = change(solid, "color += texelFetch(FBTEX_MAIN_OUTPUT, texelCoord, 0).rgb * 0.01;", """
                    cmiFilteredDiffuse = texelFetch(FBTEX_MAIN_OUTPUT, texelCoord, 0).rgb * 0.01;
                    color += cmiFilteredDiffuse;
                    """);
            String rawIndirect = "color - cmiFilteredDiffuse + texelFetch(cmiRrTex20, texelCoord, 0).rgb * 0.01";
            solid = change(solid, "color = color * (1.0 - metalnessMask * METALMASK_STRENGTH) + textureLighting;", """
                    if (cmi_RrCapture)
                        cmiRawOpaque = ((%s) * (1.0 - metalnessMask * METALMASK_STRENGTH)
                            + textureLighting) * gbuffer.albedo + sunlightSpecular;
                    color = color * (1.0 - metalnessMask * METALMASK_STRENGTH) + textureLighting;
                    """.formatted(rawIndirect));
            solid = change(solid, "color = (color * (1.0 - metalnessMask * METALMASK_STRENGTH) + textureLighting) * gbuffer.albedo;", """
                    if (cmi_RrCapture)
                        cmiRawOpaque = ((%s) * (1.0 - metalnessMask * METALMASK_STRENGTH)
                            + textureLighting) * gbuffer.albedo;
                    color = (color * (1.0 - metalnessMask * METALMASK_STRENGTH) + textureLighting) * gbuffer.albedo;
                    """.formatted(rawIndirect));
            solid = change(solid, "framebuffer_mainOutput = vec4(max(color, vec3(0.0)), 0.0);", """
                    framebuffer_mainOutput = vec4(max(color, vec3(0.0)), 0.0);
                    if (cmi_RrCapture)
                        imageStore(cmiRrOpaqueImage, texelCoord, vec4(max(cmiRawOpaque + materialMask.lightning, 0.0), 0.0));
                    """);
            solid = change(solid, "framebuffer_mainOutput = texelFetch(FBTEX_ALT_OUTPUT, texelCoord, 0);", """
                    framebuffer_mainOutput = texelFetch(FBTEX_ALT_OUTPUT, texelCoord, 0);
                    if (cmi_RrCapture) imageStore(cmiRrOpaqueImage, texelCoord, framebuffer_mainOutput);
                    """);
            edits.put(COMPOSITE + "Soild_FS.glsl", solid);

            String specular = declarationsWithoutCapture(edits.get(COMPOSITE + "SpecularVolumetric_FS.glsl"),
                    "layout(rgba16f) writeonly uniform image2D cmiRrSpecularImage;", "void main(");
            specular = change(specular, "framebuffer_altOutput = vec4(reflection, framebuffer_altOutput.a);", """
                    framebuffer_altOutput = vec4(reflection, framebuffer_altOutput.a);
                    if (cmi_RrCapture) imageStore(cmiRrSpecularImage, texelCoord, framebuffer_altOutput);
                    """);
            edits.put(COMPOSITE + "SpecularVolumetric_FS.glsl", specular);

            String translucent = edits.get(COMPOSITE + "Translucent_FS.glsl");
            // Rebuild these declarations before MergeSpecular as well as main.
            translucent = translucent.replace("uniform bool " + CAPTURE + ";", "")
                    .replace("layout(rgba16f) writeonly uniform image2D cmiRrImage20;", "");
            translucent = change(translucent, """
                    if (cmi_RrCapture && abs(depth) < 1.0)
                        imageStore(cmiRrImage20, texelCoord, vec4(gbuffer.worldNormal, gbuffer.material.roughness));
                    """, "");
            translucent = declarations(translucent, """
                    layout(rgba16f) writeonly uniform image2D cmiRrImage20;
                    uniform sampler2D cmiRrOpaque;
                    uniform sampler2D cmiRrSpecular;
                    layout(rgba16f) writeonly uniform image2D cmiRrSceneImage;
                    """, "void MergeSpecular(");
            translucent = change(translucent, "vec4 reflection = texelFetch(FBTEX_ALT_OUTPUT, texelCoord, 0);", """
                    vec4 reflection = cmi_RrCapture ? texelFetch(cmiRrSpecular, texelCoord, 0)
                        : texelFetch(FBTEX_ALT_OUTPUT, texelCoord, 0);
                    """);
            translucent = change(translucent, "vec2 refractCoord = GlassRefraction(viewNormal, gbuffer.vertexNormal, viewPos, viewDir, depth, refractDepth, opaqueDist, waterDist, gbuffer.material, materialMask, color, waterData);", """
                    vec2 refractCoord = texCoord;
                    if (cmi_RrCapture) {
                        color = texelFetch(cmiRrOpaque, texelCoord, 0).rgb;
                        waterData = texelFetch(FBTEX_GWATER, texelCoord, 0);
                    } else {
                        refractCoord = GlassRefraction(viewNormal, gbuffer.vertexNormal, viewPos, viewDir, depth,
                            refractDepth, opaqueDist, waterDist, gbuffer.material, materialMask, color, waterData);
                    }
                    """);
            translucent = change(translucent, "imageStore(FBIMG_SST_TEMPORAL, texelCoord, vec4(color, referenceDepth));", """
                    if (cmi_RrCapture) {
                        imageStore(cmiRrSceneImage, texelCoord, vec4(color, 0.0));
                        vec3 solidNormal = DecodeNormal(texelFetch(FBTEX_GSOLID_NORMAL, texelCoord, 0).rg);
                        imageStore(cmiRrImage20, texelCoord, vec4(solidNormal, depth == 1.0 ? 0.0 : gbuffer.material.roughness));
                        vec3 filteredOpaque = texelFetch(FBTEX_MAIN_OUTPUT, texelCoord, 0).rgb;
                        imageStore(FBIMG_SST_TEMPORAL, texelCoord, vec4(filteredOpaque, referenceDepth));
                    } else {
                        imageStore(FBIMG_SST_TEMPORAL, texelCoord, vec4(color, referenceDepth));
                    }
                    """);
            edits.put(COMPOSITE + "Translucent_FS.glsl", translucent);

            String volume = declarations(inventory.source(COMPOSITE + "Volumetric_FS.glsl"),
                    "uniform sampler2D cmiRrScene;", "void main(");
            volume = change(volume, "vec3 color = texelFetch(FBTEX_SST_TEMPORAL, texelCoord, 0).rgb;", """
                    vec3 color = cmi_RrCapture ? texelFetch(cmiRrScene, texelCoord, 0).rgb
                        : texelFetch(FBTEX_SST_TEMPORAL, texelCoord, 0).rgb;
                    """);
            edits.put(COMPOSITE + "Volumetric_FS.glsl", volume);
            return Map.copyOf(edits);
        } catch (IllegalArgumentException changed) {
            return Map.of();
        }
    }

    /** Apply the NRD edits over the RR sources, preserving both sets of uniforms on shared passes. */
    public static Map<String, String> nrdSources(ShaderPackInventory inventory) {
        var protectedSources = new TreeMap<>(inventory.sources());
        protectedSources.replaceAll((path, source) -> source.replace("cmiRr", "cmiExistingRr")
                .replace(CAPTURE, "cmi_ExistingRrCapture"));
        var edits = new TreeMap<>(nrdDiagnosticSources(ShaderPackInventory.of(protectedSources)));
        if (edits.isEmpty()) return Map.of();
        edits.replaceAll((path, source) -> source.replace("cmiRr", "cmiNrd").replace(CAPTURE, NRD_CAPTURE)
                .replace("cmiExistingRr", "cmiRr").replace("cmi_ExistingRrCapture", CAPTURE));
        attachSigma(inventory, edits);
        return Map.copyOf(edits);
    }

    /** Export the opaque visibility signal from the same warped shadow samples used by IterationRP. */
    private static void attachSigma(ShaderPackInventory inventory, Map<String, String> edits) {
        String path = "Lib/BasicFunctions/Sunlight_Shadow.glsl";
        try {
            String shadows = inventory.source(path);
            if (shadows == null) return;
            shadows = """
                    #ifndef CMI_SIGMA_CAPTURE_DECLARED
                    uniform bool cmi_SigmaCapture;
                    #endif
                    uniform bool cmi_SigmaOutput;
                    uniform sampler2D cmiNrdSigmaIn;
                    uniform sampler2D cmiNrdSigmaOut;
                    layout(rgba16f) writeonly uniform image2D cmiNrdSigmaInImage;
                    """ + shadows;
            shadows = change(shadows, "vec4 caustics = vec4(0.0);", """
                    ivec2 cmiShadowPixel = ivec2(gl_FragCoord.xy);
                    #ifdef VARIABLE_PENUMBRA_SHADOWS
                        if (cmi_SigmaOutput && texelFetch(cmiNrdSigmaIn, cmiShadowPixel, 0).z > 0.0)
                            return vec3(texelFetch(cmiNrdSigmaOut, cmiShadowPixel, 0).x);
                    #endif
                    bool cmiMixedShadow = false;
                    vec4 caustics = vec4(0.0);
                    """);
            shadows = change(shadows, "float coloredShadow = saturate(soildShadow - translucentShadow);", """
                    float coloredShadow = saturate(soildShadow - translucentShadow);
                    cmiMixedShadow = cmiMixedShadow || coloredShadow > 1e-3;
                    """);
            shadows = change(shadows, "result *= rSteps;", """
                    result *= rSteps;
                    #ifdef VARIABLE_PENUMBRA_SHADOWS
                        if (cmi_SigmaCapture && !cmiMixedShadow && caustics.a == 0.0 && maskPlant == 0.0
                                && mask.hand < 0.5 && isEyeInWater == 0 && dist > 0.0) {
                            vec2 cmiShadowUv = shadowScreenPos.xy + SampleRTWWarpSmooth(shadowScreenPos.xy);
                            float cmiCenter = textureLod(shadowtex1, cmiShadowUv, 0.0).x;
                            float cmiBlocker = (shadowScreenPos.z - cmiCenter) * zScale;
                            if (cmiBlocker <= 0.0 || vaildSampleCounts > 0.0) {
                                float cmiPenumbra = cmiBlocker > 0.0
                                    ? clamp(spread / (2.0 * max(abs(shadowProjection[0][0]), 1e-6)), 0.0, 32752.0)
                                    : 65504.0;
                                imageStore(cmiNrdSigmaInImage, cmiShadowPixel, vec4(cmiPenumbra, min(dist, 65504.0), 1.0, 0.0));
                            }
                        }
                    #endif
                    """);
            String name = COMPOSITE + "Soild_FS.glsl";
            String solid = edits.get(name);
            solid = declarationsWithoutCapture(solid, "#define CMI_SIGMA_CAPTURE_DECLARED\nuniform bool cmi_SigmaCapture;", "ivec2 texelCoord");
            // SIGMA has its input by this point. Keep the later path tracing, screen-space shadows
            // and material shading in the actual scene draw.
            String directSpecular = "vec3 sunlightSpecular = vec3(0.0);";
            solid = change(solid, directSpecular, "if (cmi_SigmaCapture) discard;\n" + directSpecular);
            String unlit = "if (isMetal) imageStore(FBIMG_SST_TEMPORAL, texelCoord, vec4(textureLighting * gbuffer.albedo, 0.0));";
            solid = change(solid, unlit, "if (cmi_SigmaCapture) discard;\n" + unlit);
            String sky = "#if !defined DIMENSION_NETHER && !defined DISABLE_SKY_RENDERING";
            solid = change(solid, sky, "if (cmi_SigmaCapture) discard;\n" + sky);
            edits.put(path, shadows);
            edits.put(name, solid);
        } catch (IllegalArgumentException changed) {
            // Keep the independently verified diffuse/specular contracts.
        }
    }

    /** Offline exports use subresources separate from every native filter and temporal attachment. */
    public static Map<String, String> nrdSignalSources(ShaderPackInventory inventory) {
        if (!matches(inventory)) return Map.of();
        try {
            var edits = new TreeMap<String, String>();
            String diffuse = inventory.source(COMPOSITE + "DiffuseTracing_FS.glsl").replace("\r\n", "\n");
            diffuse = change(diffuse, "vec2 lightmap){\n\t#ifdef LOD_RENDERING", """
                    vec2 lightmap, out float cmiHitDistance){
                        float cmiDistanceSum = 0.0;
                        uint cmiHitCount = 0u;
                        cmiHitDistance = 65504.0;
                    #ifdef LOD_RENDERING""");
            diffuse = change(diffuse, "if(sh){", """
                    if(sh){
                        cmiDistanceSum += length(posDiff);
                        cmiHitCount++;
                    """);
            diffuse = change(diffuse, "exitTracing = false;", """
                    exitTracing = false;
                    cmiDistanceSum += rayLength;
                    cmiHitCount++;
                    """);
            diffuse = change(diffuse, "result += diffuse;", """
                    result += diffuse;
                    cmiHitDistance = cmiHitCount != 0u ? cmiDistanceSum / float(cmiHitCount) : 65504.0;
                    """);
            diffuse = change(diffuse, "return diffuse;", """
                    cmiHitDistance = cmiHitCount != 0u ? cmiDistanceSum / float(cmiHitCount) : 65504.0;
                    return diffuse;
                    """);
            diffuse = declarations(diffuse, """
                    layout(rgba16f) writeonly uniform image2D cmiRrImage18;
                    layout(rgba16f) writeonly uniform image2D cmiRrImage20;
                    layout(r32f) writeonly uniform image2D cmiRrImage21;
                    """, "void main(");
            diffuse = change(diffuse, "vec3 lighting = DiffuseTracing(viewPos, depth, gbuffer.vertexNormal, gbuffer.worldNormal, gbuffer.lightmap);", """
                    float cmiHitDistance;
                    vec3 lighting = DiffuseTracing(viewPos, depth, gbuffer.vertexNormal, gbuffer.worldNormal, gbuffer.lightmap, cmiHitDistance);
                    if (cmi_RrCapture) {
                        imageStore(cmiRrImage18, texelCoord, vec4(max(lighting, 0.0), cmiHitDistance));
                        imageStore(cmiRrImage20, texelCoord, vec4(gbuffer.worldNormal, gbuffer.material.roughness));
                        float cmiViewZ = -viewPos.z;
                        #ifdef LOD_RENDERING
                            if (depth < 0.0) cmiViewZ = -ViewPos_From_ScreenPos_LOD(texCoord, -depth).z;
                        #endif
                        imageStore(cmiRrImage21, texelCoord, vec4(cmiViewZ));
                    }
                    """);
            edits.put(COMPOSITE + "DiffuseTracing_FS.glsl", diffuse);

            String specular = inventory.source(COMPOSITE + "SpecularVolumetric_FS.glsl");
            specular = declarations(specular, """
                    layout(rgba16f) writeonly uniform image2D cmiRrImage19;
                    layout(rgba16f) writeonly uniform image2D cmiRrImage20;
                    layout(r32f) writeonly uniform image2D cmiRrImage21;
                    """, "void main(");
            specular = change(specular, "framebuffer_altOutput = vec4(reflection, framebuffer_altOutput.a);", """
                    framebuffer_altOutput = vec4(reflection, framebuffer_altOutput.a);
                    if (cmi_RrCapture) {
                        imageStore(cmiRrImage19, texelCoord, vec4(reflection, min(hitDist, 65504.0)));
                        imageStore(cmiRrImage20, texelCoord, vec4(gbuffer.worldNormal, gbuffer.material.roughness));
                        imageStore(cmiRrImage21, texelCoord, vec4(-viewPos.z));
                    }
                    """);
            edits.put(COMPOSITE + "SpecularVolumetric_FS.glsl", specular);
            return Map.copyOf(edits);
        } catch (IllegalArgumentException changed) {
            return Map.of();
        }
    }

    /** Frame-local replacement of the filtered RGB at the original radiance consumers. */
    public static Map<String, String> nrdDiagnosticSources(ShaderPackInventory inventory) {
        var exports = nrdSignalSources(inventory);
        if (exports.isEmpty()) return Map.of();
        try {
            var edits = new TreeMap<>(exports);
            String diffuse = edits.get(COMPOSITE + "DiffuseTracing_FS.glsl");
            diffuse = change(diffuse, "if (cmi_RrCapture) {",
                    "if (cmi_RrCapture && depth > 0.0 && gbuffer.materialID != MATID_HAND) {");
            edits.put(COMPOSITE + "DiffuseTracing_FS.glsl", diffuse);
            String solid = inventory.source(COMPOSITE + "Soild_FS.glsl");
            solid = nrdConsumer(solid, "cmiRrTex19", "void main(");
            String cmiDiffuse = "vec4 cmiDiffuse = cmi_NrdOutput ? texelFetch(cmiRrTex19, texelCoord, 0) : vec4(0.0);\n";
            String diffuseInput = "texelFetch(FBTEX_MAIN_OUTPUT, texelCoord, 0).rgb * 0.01;";
            String selectedDiffuse = "cmiDiffuse.a > 0.0 ? cmiDiffuse.rgb : " + diffuseInput;
            String diffuseTarget = solid.contains("cmiFilteredDiffuse = " + diffuseInput) ? "cmiFilteredDiffuse = " : "color += ";
            solid = change(solid, diffuseTarget + diffuseInput, cmiDiffuse + diffuseTarget + selectedDiffuse);
            edits.put(COMPOSITE + "Soild_FS.glsl", solid);

            String specular = edits.get(COMPOSITE + "SpecularVolumetric_FS.glsl");
            specular = change(specular, "reflection *= saturate(specular);", """
                    if (cmi_RrCapture && depth > 0.0 && framebuffer_altOutput.a > 0.0
                            && hitDist > 0.0 && materialMask.water + materialMask.stainedGlass + materialMask.hand < 0.5)
                        imageStore(cmiRrImage18, texelCoord, vec4(max(reflection, 0.0), min(hitDist, 65504.0)));
                    reflection *= saturate(specular);""");
            specular = declarationsWithoutCapture(specular, "layout(r16f) writeonly uniform image2D cmiRrImage22;", "void main(");
            specular = change(specular, "imageStore(cmiRrImage19, texelCoord, vec4(reflection, min(hitDist, 65504.0)));",
                    "imageStore(cmiRrImage22, texelCoord, vec4(saturate(specular)));");
            specular = change(specular, "layout(rgba16f) writeonly uniform image2D cmiRrImage19;",
                    "layout(rgba16f) writeonly uniform image2D cmiRrImage18;");
            edits.put(COMPOSITE + "SpecularVolumetric_FS.glsl", specular);

            String translucent = inventory.source(COMPOSITE + "Translucent_FS.glsl");
            translucent = nrdConsumer(translucent, "cmiRrTex19", "void MergeSpecular(");
            String previousSpecular = "texelFetch(FBTEX_ALT_OUTPUT, texelCoord, 0);";
            String reflectionTarget = translucent.contains(": " + previousSpecular) ? ": " : "vec4 reflection = ";
            translucent = change(translucent, reflectionTarget + previousSpecular, reflectionTarget + previousSpecular + """

                    if (cmi_NrdOutput && reflection.a > 0.0) {
                        vec4 cmiSpecular = texelFetch(cmiRrTex19, texelCoord, 0);
                        if (cmiSpecular.a > 0.0) reflection.rgb = cmiSpecular.rgb;
                    }
                    """);
            edits.put(COMPOSITE + "Translucent_FS.glsl", translucent);
            return Map.copyOf(edits);
        } catch (IllegalArgumentException changed) {
            return Map.of();
        }
    }

    private static String nrdConsumer(String source, String sampler, String before) {
        return declarationsWithoutCapture(source, "uniform bool " + NRD_OUTPUT + ";\nuniform sampler2D " + sampler + ";", before);
    }

    private static String declarations(String source, String uniforms, String before) {
        return declarationsWithoutCapture(source, "uniform bool " + CAPTURE + ";\n" + uniforms, before);
    }

    private static String declarationsWithoutCapture(String source, String uniforms, String before) {
        return change(source, before, uniforms + "\n" + before);
    }

    private static String change(String source, String anchor, String replacement) {
        int first = source.indexOf(anchor);
        if (first < 0 || source.indexOf(anchor, first + anchor.length()) >= 0)
            throw new IllegalArgumentException("IterationRP guide source changed: " + anchor);
        return source.substring(0, first) + replacement + source.substring(first + anchor.length());
    }

    private static String body(String source) {
        return ShaderPackInventory.code(source)
                .replaceAll("(?m)^\\s*#(?:version|line)\\b[^\\r\\n]*", "")
                .replaceAll("\\s+", "");
    }
}
