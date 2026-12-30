package com.iridium126.createmanaindustry.client.render.shaderpack;

import com.iridium126.createmanaindustry.client.dlss.DlssPack;
import com.iridium126.createmanaindustry.client.particles.shaderpack.FeatherLeafSway;
import com.iridium126.createmanaindustry.client.particles.shaderpack.ShadowReceiverContract;
import com.iridium126.createmanaindustry.client.particles.shaderpack.StormMaterialInputs;
import com.iridium126.createmanaindustry.client.xessfg.XessFgPack;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/** One immutable per-session resolution of every shader-pack capability and contract. */
public final class ShaderPackProfile {
    private final ShaderPackInventory inventory;
    private final ShaderPatchPlan coloredLight;
    private final NativeRiftPatchPlan rift;
    private final StormCloudDensityPatchPlan clouds;
    private final PackCapabilities capabilities;
    private final XessFgPack xessFg;
    private final DlssPack dlss;
    private final boolean xessFgHandDeformation;
    private final ShadowReceiverContract receiver;
    private final boolean materialInterfaceSupported;
    private final boolean tileBodies;
    private final boolean rtwWarpSource;
    private final List<String> shadowSourceTexts;
    private final ShadowDistortionConvention shadowDistortion;
    private final List<PackOptionBinding> optionBindings;

    private ShaderPackProfile(ShaderPackInventory inventory, ShaderPatchPlan coloredLight, NativeRiftPatchPlan rift,
            StormCloudDensityPatchPlan clouds, PackCapabilities capabilities, XessFgPack xessFg, DlssPack dlss,
            boolean xessFgHandDeformation, ShadowReceiverContract receiver, boolean materialInterfaceSupported,
            boolean tileBodies, boolean rtwWarpSource, List<String> shadowSourceTexts,
            ShadowDistortionConvention shadowDistortion, List<PackOptionBinding> optionBindings) {
        this.inventory=inventory;this.coloredLight=coloredLight;this.rift=rift;this.clouds=clouds;
        this.capabilities=capabilities;this.xessFg=xessFg;this.dlss=dlss;
        this.xessFgHandDeformation=xessFgHandDeformation;this.receiver=receiver;
        this.materialInterfaceSupported=materialInterfaceSupported;this.tileBodies=tileBodies;
        this.rtwWarpSource=rtwWarpSource;this.shadowSourceTexts=List.copyOf(shadowSourceTexts);
        this.shadowDistortion=shadowDistortion;this.optionBindings=List.copyOf(optionBindings);
    }

    public static ShaderPackProfile resolve(ShaderPackInventory inventory) {
        return resolve(inventory,false,false);
    }

    public static ShaderPackProfile resolve(ShaderPackInventory inventory, boolean bypass, boolean omitClouds) {
        var coloredLight=bypass?ShaderPatchPlan.disabled("unmodified retry"):ShaderPatchPlan.prepare(inventory);
        var combined=new TreeMap<>(inventory.sources());combined.putAll(coloredLight.edits());
        var rift=bypass?NativeRiftPatchPlan.disabled("unmodified retry"):NativeRiftPatchPlan.prepare(ShaderPackInventory.of(combined));
        combined.putAll(rift.edits());
        var clouds=(bypass||omitClouds)?StormCloudDensityPatchPlan.disabled(omitClouds
                ?"density candidate excluded after compilation failure; sky retained":"unmodified retry")
                :StormCloudDensityPatchPlan.prepare(ShaderPackInventory.of(combined),rift.family());
        combined.putAll(clouds.edits());
        var capabilities=PackCapabilities.detect(inventory,coloredLight);
        var xessFg=XessFgPack.detect(inventory,rift.family());
        var dlss=bypass?null:DlssPack.detect(ShaderPackInventory.of(combined),xessFg);
        var receiver=ShadowReceiverContract.resolve(inventory);
        var shadowTexts=shadowSourceTexts(inventory);
        return new ShaderPackProfile(inventory,coloredLight,rift,clouds,capabilities,xessFg,dlss,
                xessFg!=null&&xessFg.hasHandDeformation(inventory),receiver,
                StormMaterialInputs.supported(receiver.pack()),StormMaterialInputs.tileBodies(receiver.pack()),
                inventory.containsCode("Lib/Uniform/ShadowTransforms.glsl","textureLod\\(rtwWarp1D")
                        &&inventory.containsCode("Lib/RTWSM/SampleWarp.glsl","SampleRTWWarpSmooth"),
                shadowTexts,ShadowDistortionRegistry.detect(shadowTexts),
                PackOptionBindings.forFamily(ShaderPackFamily.byId(rift.family())));
    }

    public static List<String> shadowSourceTexts(ShaderPackInventory inventory) {
        return inventory.sources().entrySet().stream().filter(e -> {
            String path=e.getKey().toLowerCase(Locale.ROOT);
            return path.endsWith(".properties")||path.contains("shadow")||path.contains("setting")
                    ||path.equals("lib/common.glsl");
        }).map(Map.Entry::getValue).toList();
    }

    public boolean anySourcePatch() {
        return coloredLight.enabled()||rift.enabled()||clouds.enabled()||dlss!=null;
    }

    public FeatherLeafSway.Plan leafSway(String terrainSource) {
        return FeatherLeafSway.resolve(inventory,terrainSource);
    }

    public ShaderPackInventory inventory(){return inventory;}
    public ShaderPackFamily family(){return ShaderPackFamily.byId(rift.family());}
    public ShaderPatchPlan coloredLight(){return coloredLight;}
    public NativeRiftPatchPlan rift(){return rift;}
    public StormCloudDensityPatchPlan clouds(){return clouds;}
    public PackCapabilities capabilities(){return capabilities;}
    public XessFgPack xessFg(){return xessFg;}
    public DlssPack dlss(){return dlss;}
    public boolean xessFgHandDeformation(){return xessFgHandDeformation;}
    public ShadowReceiverContract receiver(){return receiver;}
    public String receiverPack(){return receiver.pack();}
    public boolean materialInterfaceSupported(){return materialInterfaceSupported;}
    public boolean tileBodies(){return tileBodies;}
    public boolean rtwWarpSource(){return rtwWarpSource;}
    public List<String> shadowTexts(){return shadowSourceTexts;}
    public ShadowDistortionConvention shadowDistortion(){return shadowDistortion;}
    public List<PackOptionBinding> optionBindings(){return optionBindings;}
}
