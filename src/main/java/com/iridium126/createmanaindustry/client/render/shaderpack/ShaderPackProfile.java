package com.iridium126.createmanaindustry.client.render.shaderpack;

import com.iridium126.createmanaindustry.client.dlss.DlssPack;
import com.iridium126.createmanaindustry.client.particles.shaderpack.FeatherLeafSway;
import com.iridium126.createmanaindustry.client.particles.shaderpack.MaterialRules;
import com.iridium126.createmanaindustry.client.particles.shaderpack.ShadowReceiverContract;
import com.iridium126.createmanaindustry.client.xessfg.XessFgPack;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/** One immutable per-session resolution of every shader-pack capability and contract. */
public final class ShaderPackProfile {
    private final ShaderPackInventory inventory;
    private final RawLayerPatchPlan rawLayers;
    private final NativeRiftPatchPlan rift;
    private final StormCloudDensityPatchPlan clouds;
    private final PackCapabilities capabilities;
    private final XessFgPack xessFg;
    private final DlssPack dlss;
    private final String dlssReason;
    private final boolean xessFgHandDeformation;
    private final ShadowReceiverContract receiver;
    private final boolean materialInterfaceSupported;
    private final boolean tileBodies;
    private final boolean rtwWarpSource;
    private final List<String> shadowSourceTexts;
    private final ShadowDistortionConvention shadowDistortion;
    private final List<PackOptionBinding> optionBindings;
    private final List<ShaderPackFamily> families;
    private final ShaderPackCoverage coverage;

    private ShaderPackProfile(ShaderPackInventory inventory, RawLayerPatchPlan rawLayers, NativeRiftPatchPlan rift,
            StormCloudDensityPatchPlan clouds, PackCapabilities capabilities, XessFgPack xessFg, DlssPack dlss,
            String dlssReason, boolean xessFgHandDeformation, ShadowReceiverContract receiver,
            boolean materialInterfaceSupported, boolean tileBodies, boolean rtwWarpSource,
            List<String> shadowSourceTexts, ShadowDistortionConvention shadowDistortion,
            List<PackOptionBinding> optionBindings, List<ShaderPackFamily> families) {
        this.inventory=inventory;this.rawLayers=rawLayers;this.rift=rift;this.clouds=clouds;
        this.capabilities=capabilities;this.xessFg=xessFg;this.dlss=dlss;this.dlssReason=dlssReason;
        this.xessFgHandDeformation=xessFgHandDeformation;this.receiver=receiver;
        this.materialInterfaceSupported=materialInterfaceSupported;this.tileBodies=tileBodies;
        this.rtwWarpSource=rtwWarpSource;this.shadowSourceTexts=List.copyOf(shadowSourceTexts);
        this.shadowDistortion=shadowDistortion;this.optionBindings=List.copyOf(optionBindings);
        this.families=List.copyOf(families);
        this.coverage=ShaderPackCoverage.from(this);
    }

    public static ShaderPackProfile resolve(ShaderPackInventory inventory) {
        return resolve(inventory,false,false);
    }

    public static ShaderPackProfile resolve(ShaderPackInventory inventory, boolean bypass, boolean omitClouds) {
        var families=ShaderPackFamily.detect(inventory);
        var rawLayers=bypass?RawLayerPatchPlan.disabled("unmodified retry"):RawLayerPatchPlan.prepare(inventory);
        var combined=new TreeMap<>(inventory.sources());combined.putAll(rawLayers.edits());
        var rift=bypass?NativeRiftPatchPlan.disabled("unmodified retry"):NativeRiftPatchPlan.prepare(ShaderPackInventory.of(combined));
        combined.putAll(rift.edits());
        var clouds=(bypass||omitClouds)?StormCloudDensityPatchPlan.disabled(omitClouds
                ?"density candidate excluded after compilation failure; sky retained":"unmodified retry")
                :StormCloudDensityPatchPlan.prepare(ShaderPackInventory.of(combined));
        combined.putAll(clouds.edits());
        var capabilities=PackCapabilities.detect(inventory,rawLayers);
        var detectedXess=bypass?null:XessFgPack.detect(inventory);
        var dlssResult=bypass?new DlssPack.Detection(null,null,"unmodified retry")
                :DlssPack.inspect(ShaderPackInventory.of(combined),detectedXess);
        var xessFg=detectedXess!=null?detectedXess:dlssResult.family();
        var dlss=dlssResult.pack();
        var receiver=ShadowReceiverContract.resolve(inventory);
        var shadowTexts=shadowSourceTexts(inventory);
        var distortion=ShadowDistortionRegistry.detect(shadowTexts);
        var optionFamilies=optionFamilies(families,rawLayers,rift,clouds,capabilities,xessFg,receiver,distortion);
        var material=MaterialRules.resolve(inventory);
        return new ShaderPackProfile(inventory,rawLayers,rift,clouds,capabilities,xessFg,dlss,
                dlssResult.reason(),xessFg!=null&&xessFg.hasHandDeformation(inventory),receiver,
                material.supported(),material.tileBodies(),
                inventory.containsCode("Lib/Uniform/ShadowTransforms.glsl","textureLod\\(rtwWarp1D")
                        &&inventory.containsCode("Lib/RTWSM/SampleWarp.glsl","SampleRTWWarpSmooth"),
                shadowTexts,distortion,
                PackOptionBindings.forFamilies(List.copyOf(optionFamilies)),families);
    }

    private static EnumSet<ShaderPackFamily> optionFamilies(List<ShaderPackFamily> detected,
            RawLayerPatchPlan rawLayers,NativeRiftPatchPlan rift,StormCloudDensityPatchPlan clouds,
            PackCapabilities capabilities,XessFgPack xess,ShadowReceiverContract receiver,
            ShadowDistortionConvention distortion) {
        var families=EnumSet.noneOf(ShaderPackFamily.class);
        families.addAll(detected);
        addFamily(families,rift.family());
        addFamily(families,clouds.family());
        addFamily(families,receiver.pack());
        if(rawLayers.rawLayers())families.add(ShaderPackFamily.ITERATION);
        if(capabilities.worldPath()==PackCapabilities.WorldPath.TRANSLUCENT)families.add(ShaderPackFamily.BLISS);
        if(capabilities.nativeScene()!=null)addFamily(families,capabilities.nativeScene().family());
        if(xess!=null){var family=ShaderPackFamily.byXess(xess);if(family!=null)families.add(family);}
        if(distortion!=null&&distortion.family()!=null)families.add(distortion.family());
        return families;
    }

    private static void addFamily(EnumSet<ShaderPackFamily> families,String id){
        var family=ShaderPackFamily.byId(id);
        if(family!=null)families.add(family);
    }

    public static List<String> shadowSourceTexts(ShaderPackInventory inventory) {
        return inventory.sources().entrySet().stream().filter(e -> {
            String path=e.getKey().toLowerCase(Locale.ROOT);
            return path.endsWith(".properties")||path.contains("shadow")||path.contains("setting")
                    ||path.contains("warp")||path.equals("lib/common.glsl");
        }).map(Map.Entry::getValue).toList();
    }

    public boolean anySourcePatch() {
        return rawLayers.enabled()||rift.enabled()||clouds.enabled()||dlss!=null;
    }

    public FeatherLeafSway.Plan leafSway(String terrainSource) {
        return FeatherLeafSway.resolve(inventory,terrainSource);
    }

    public ShaderPackInventory inventory(){return inventory;}
    public List<ShaderPackFamily> families(){return families;}
    public RawLayerPatchPlan rawLayers(){return rawLayers;}
    public NativeRiftPatchPlan rift(){return rift;}
    public StormCloudDensityPatchPlan clouds(){return clouds;}
    public PackCapabilities capabilities(){return capabilities;}
    public XessFgPack xessFg(){return xessFg;}
    public DlssPack dlss(){return dlss;}
    public String dlssReason(){return dlssReason;}
    public boolean xessFgHandDeformation(){return xessFgHandDeformation;}
    public ShadowReceiverContract receiver(){return receiver;}
    public String receiverPack(){return receiver.pack();}
    public boolean materialInterfaceSupported(){return materialInterfaceSupported;}
    public boolean tileBodies(){return tileBodies;}
    public boolean rtwWarpSource(){return rtwWarpSource;}
    public List<String> shadowTexts(){return shadowSourceTexts;}
    public ShadowDistortionConvention shadowDistortion(){return shadowDistortion;}
    public List<PackOptionBinding> optionBindings(){return optionBindings;}
    public ShaderPackCoverage coverage(){return coverage;}
}
