import com.google.common.collect.ImmutableList;
import com.iridium126.createmanaindustry.client.dlss.DlssPack;
import com.iridium126.createmanaindustry.client.render.shaderpack.*;
import com.iridium126.createmanaindustry.client.xessfg.XessFgPack;
import io.github.douira.glsl_transformer.ast.query.RootSupplier;
import io.github.douira.glsl_transformer.ast.transform.ASTParser;
import net.irisshaders.iris.helpers.StringPair;
import net.irisshaders.iris.shaderpack.include.*;
import net.irisshaders.iris.shaderpack.preprocessor.JcppProcessor;
import java.nio.file.*;
import java.util.*;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.opengl.*;

/** Real Iris preprocessing/parser and driver compilation of recognized family programs, not stand-in shaders. */
public final class NativeRiftPackValidation {
    static int checks;
    static void check(boolean value,String message){checks++;if(!value)throw new AssertionError(message);}
    static String preprocess(Path root,String name){
        return preprocess(root,name,List.of());
    }
    static String preprocess(Path root,String name,List<StringPair> environment){
        var path=AbsolutePackPath.fromAbsolutePath("/"+name);var graph=new IncludeGraph(root,ImmutableList.of(path),false);
        check(graph.getFailures().isEmpty(),"include "+name+": "+graph.getFailures());
        var lines=new IncludeProcessor(graph).getIncludedFile(path);
        var defines=new ArrayList<>(List.of(new StringPair("MC_VERSION","12101"),new StringPair("MC_GL_VERSION","450"),new StringPair("MC_GLSL_VERSION","450"),new StringPair("MC_HAND_DEPTH","0.125"),new StringPair("MC_RENDER_QUALITY","1.0"),new StringPair("MC_SHADOW_QUALITY","1.0"),new StringPair("IS_IRIS","1")));
        defines.addAll(environment);
        for(var phase:net.irisshaders.iris.pipeline.WorldRenderingPhase.values())defines.add(new StringPair("MC_RENDER_STAGE_"+phase.name(),Integer.toString(phase.ordinal())));
        return JcppProcessor.glslPreprocessSource(String.join("\n",lines),defines);
    }
    static int compile(String source,int type,String label,Path output)throws Exception{
        Files.writeString(output,source);
        var parser=new ASTParser();parser.setThrowParseErrors(true);parser.parseTranslationUnit(RootSupplier.DEFAULT,source);checks++;
        int shader=GL20.glCreateShader(type);
            GL20.glShaderSource(shader,source);GL20.glCompileShader(shader);
            check(GL20.glGetShaderi(shader,GL20.GL_COMPILE_STATUS)==GL11.GL_TRUE,label+"\n"+GL20.glGetShaderInfoLog(shader)+"\n"+output);
        return shader;
    }
    static Map<String,String> options(String family,boolean off) {
        return switch(family) {
            case "complementary" -> Map.of("CLOUD_STYLE_DEFINE",off?"0":"3");
            case "bsl" -> Map.of("CLOUDS",off?"0":"1");
            case "bliss" -> off?Map.of("VOLUMETRIC_CLOUDS","-"):Map.of("CLOUDS_QUALITY","1.0");
            case "iteration","iteration-rp","solas" -> off?Map.of("VOLUMETRIC_CLOUDS","-","PLANAR_CLOUDS","-"):Map.of("VOLUMETRIC_CLOUDS","-");
            case "sildur" -> Map.of("Clouds",off?"0":"4");
            case "sundial-lite" -> off?Map.of("CLOUD_TYPE","0","PLANE_CLOUD","-"):Map.of("CLOUD_TYPE","1");
            case "photon" -> Map.of("CLOUDS_CUMULUS","-","CLOUDS_CUMULUS_CONGESTUS","-","CLOUDS_ALTOCUMULUS","-","CLOUDS_CIRRUS","-","BLOCKY_CLOUDS",off?"-":"");
            default -> throw new IllegalArgumentException(family);
        };
    }
    static Map<String,String> heightOptions(String family,boolean high){
        String y=high?"640.0":"192.0";
        return switch(family){
            case "complementary" -> Map.of("CLOUD_ALT1",high?"640":"192","CLOUD_ALT2",high?"700":"256","CLOUD_STYLE_DEFINE","1");
            case "bsl" -> Map.of("CLOUD_HEIGHT",high?"640":"192");
            case "bliss" -> Map.of("CloudLayer0_height",high?"640":"192","CloudLayer1_height",high?"800":"256","CloudLayer2_height",high?"2000":"320");
            case "iteration","iteration-rp" -> Map.of("VOLUMETRIC_CLOUDS","","PLANAR_CLOUDS","","CLOUD_CLEAR_ALTITUDE",y,"CLOUD_RAIN_ALTITUDE",y,"PC_ALTITUDE",y);
            case "solas" -> Map.of("VOLUMETRIC_CLOUDS","","PLANAR_CLOUDS","","VC_HEIGHT",y,"PLANAR_CLOUDS_HEIGHT",high?"640":"192");
            case "sildur" -> Map.of("Clouds","4","cloud_height",y);
            case "sundial-lite" -> Map.of("CLOUD_TYPE","2","PLANE_CLOUD","","CLOUD_BLOCKY_HEIGHT",y,"CLOUD_REALISTIC_HEIGHT",y,"PLANE_CLOUD_HEIGHT",y);
            case "photon" -> Map.of("BLOCKY_CLOUDS","-","CLOUDS_CUMULUS","","CLOUDS_CUMULUS_CONGESTUS","","CLOUDS_ALTOCUMULUS","","CLOUDS_CIRRUS","","CLOUDS_CUMULUS_ALTITUDE",high?"6400.0":"1200.0","CLOUDS_CIRRUS_ALTITUDE",high?"10000.0":"2400.0");
            default -> throw new IllegalArgumentException(family);
        };
    }
    static Map<String,String> configure(Map<String,String> sources,Map<String,String> options) {
        var result=new TreeMap<>(sources);
        for(var option:options.entrySet()) {
            var pattern=java.util.regex.Pattern.compile("(?m)^[ \t]*(?://[ \t]*)?#define[ \t]+"+option.getKey()+"\\b[^\\r\\n]*");int changes=0;
            for(var entry:result.entrySet()) {
                var matcher=pattern.matcher(entry.getValue());if(!matcher.find())continue;changes++;
                entry.setValue(matcher.replaceAll(java.util.regex.Matcher.quoteReplacement((option.getValue().equals("-")?"//#define ":"#define ")+option.getKey()+" "+(option.getValue().equals("-")?"":option.getValue()))));
            }
            check(changes>0,"actual option anchor "+option.getKey());
        }
        return result;
    }
    static void targetVanillaCloudProgram(Path root,String family)throws Exception{
        String entry=null;
        for(String fallback:List.of("gbuffers_clouds","gbuffers_textured","gbuffers_basic")){
            String name=Files.isRegularFile(root.resolve("world0/"+fallback+".fsh"))?"world0/"+fallback:fallback;
            if(Files.isRegularFile(root.resolve(name+".fsh"))&&Files.isRegularFile(root.resolve(name+".vsh"))){entry=name;break;}
        }
        check(entry!=null,"native vanilla cloud fallback program");
        String vertex=NativeSkySources.readOnly(preprocess(root,entry+".vsh"));
        String fragment=NativeSkySources.targetCloudFragment(NativeSkySources.isolate(preprocess(root,entry+".fsh"),family));
        String geometry=Files.isRegularFile(root.resolve(entry+".gsh"))?NativeSkySources.readOnly(preprocess(root,entry+".gsh")):null;
        var transformed=net.irisshaders.iris.pipeline.transform.TransformPatcher.patchVanilla("cmi_target_clouds",vertex,geometry,null,null,fragment,
                net.irisshaders.iris.gl.blending.AlphaTests.ONE_TENTH_ALPHA,false,true,
                new net.irisshaders.iris.gl.state.ShaderAttributeInputs(true,true,false,false,true),new it.unimi.dsi.fastutil.objects.Object2ObjectOpenHashMap<>());
        var ids=new ArrayList<Integer>();int link=GL20.glCreateProgram();
        try{
            for(var stage:transformed.entrySet()){
                if(stage.getValue()==null)continue;
                int type=stage.getKey()==net.irisshaders.iris.pipeline.transform.PatchShaderType.VERTEX?GL20.GL_VERTEX_SHADER:stage.getKey()==net.irisshaders.iris.pipeline.transform.PatchShaderType.GEOMETRY?GL32.GL_GEOMETRY_SHADER:GL20.GL_FRAGMENT_SHADER;
                int id=compile(stage.getValue(),type,family+" target vanilla clouds",root.resolve("target-clouds-"+stage.getKey()+".glsl"));ids.add(id);GL20.glAttachShader(link,id);
            }
            GL20.glLinkProgram(link);check(GL20.glGetProgrami(link,GL20.GL_LINK_STATUS)!=0,family+" target vanilla cloud link: "+GL20.glGetProgramInfoLog(link));
        }finally{ids.forEach(GL20::glDeleteShader);GL20.glDeleteProgram(link);}
    }
    static boolean depends(Map<String,String> sources,String file,Set<String> changed,Set<String> seen){
        if(changed.contains(file))return true;if(!seen.add(file))return false;
        var include=java.util.regex.Pattern.compile("(?m)^\\s*#include\\s+[\"<]([^\">]+)[\">]").matcher(ShaderPackInventory.code(sources.getOrDefault(file,"")));
        while(include.find()){
            String path=include.group(1);
            String resolved=path.startsWith("/")?path.substring(1):Optional.ofNullable(Path.of(file).getParent()).orElse(Path.of("")).resolve(path).normalize().toString().replace('\\','/');
            if(depends(sources,resolved,changed,seen))return true;
        }
        return false;
    }
    /** Compile the transitive consumers, including prepare/cloud shadows, not just rift outputs. */
    static void affectedPrograms(Path root,Map<String,String> sources,Set<String> changed,String label)throws Exception{
        var entries=new TreeMap<String,String>();
        for(String path:sources.keySet())if(path.matches("(?:world(?:0|1|-1)/)?(?:begin|prepare|shadowcomp|deferred|composite|final|shadow|gbuffers_\\w+)[0-9]*(?:_?[a-z])?\\.(?:fsh|csh)")){
            String name=path.startsWith("world0/")?path.substring(7):path;
            if(!entries.containsKey(name)||path.startsWith("world0/"))entries.put(name,path);
        }
        int count=0;
        for(String entry:entries.values()){
            String base=entry.substring(0,entry.length()-4);boolean compute=entry.endsWith(".csh");
            var files=new ArrayList<String>();files.add(entry);
            if(!compute)for(String suffix:List.of(".vsh",".gsh",".tcs",".tes"))if(sources.containsKey(base+suffix))files.add(base+suffix);
            if(files.stream().noneMatch(p->depends(sources,p,changed,new HashSet<>())))continue;
            var stage=base.contains("deferred")?net.irisshaders.iris.shaderpack.texture.TextureStage.DEFERRED:net.irisshaders.iris.shaderpack.texture.TextureStage.COMPOSITE_AND_FINAL;
            var map=new it.unimi.dsi.fastutil.objects.Object2ObjectOpenHashMap<net.irisshaders.iris.helpers.Tri<String,net.irisshaders.iris.gl.texture.TextureType,net.irisshaders.iris.shaderpack.texture.TextureStage>,String>();
            if(compute){
                String source=net.irisshaders.iris.pipeline.transform.TransformPatcher.patchCompute("affected-"+base,preprocess(root,entry),stage,map);
                int id=compile(source,GL43.GL_COMPUTE_SHADER,label+" "+entry,root.resolve("affected-"+entry.replace('/','_')+".glsl"));
                GL20.glDeleteShader(id);count++;continue;
            }
            if(!sources.containsKey(base+".vsh"))continue;
            String v=preprocess(root,base+".vsh"),f=preprocess(root,entry),g=sources.containsKey(base+".gsh")?preprocess(root,base+".gsh"):null;
            String programName=base.substring(base.lastIndexOf('/')+1);
            var key=Arrays.stream(net.irisshaders.iris.pipeline.programs.ShaderKey.values()).filter(k->k.getProgram().getSourceName().equals(programName)).findFirst().orElse(null);
            var inputs=key==null?new net.irisshaders.iris.gl.state.ShaderAttributeInputs(true,true,true,true,true)
                    :new net.irisshaders.iris.gl.state.ShaderAttributeInputs(key.getVertexFormat(),key.shouldIgnoreLightmap(),key.name().contains("LINES"),key.isGlint(),key.isText(),false);
            var transformed=base.contains("gbuffers_")||base.matches("(?:world0/)?shadow")
                    ?net.irisshaders.iris.pipeline.transform.TransformPatcher.patchVanilla("affected-"+base,v,g,null,null,f,net.irisshaders.iris.gl.blending.AlphaTests.ONE_TENTH_ALPHA,key!=null&&key.name().contains("LINES"),true,inputs,map)
                    :net.irisshaders.iris.pipeline.transform.TransformPatcher.patchComposite("affected-"+base,v,g,f,stage,map);
            int link=GL20.glCreateProgram();var ids=new ArrayList<Integer>();
            try{
                for(var part:transformed.entrySet())if(part.getValue()!=null){
                    int type=part.getKey()==net.irisshaders.iris.pipeline.transform.PatchShaderType.VERTEX?GL20.GL_VERTEX_SHADER:part.getKey()==net.irisshaders.iris.pipeline.transform.PatchShaderType.GEOMETRY?GL32.GL_GEOMETRY_SHADER:GL20.GL_FRAGMENT_SHADER;
                    int id=compile(part.getValue(),type,label+" "+entry,root.resolve("affected-"+entry.replace('/','_')+part.getKey()+".glsl"));ids.add(id);GL20.glAttachShader(link,id);
                }
                GL20.glLinkProgram(link);check(GL20.glGetProgrami(link,GL20.GL_LINK_STATUS)!=0,label+" affected link "+entry+": "+GL20.glGetProgramInfoLog(link));
            }finally{ids.forEach(GL20::glDeleteShader);GL20.glDeleteProgram(link);}
            count++;
        }
        check(count>0,"affected effective programs: "+label);
        System.out.println(label+": transitive consumers compiled="+count);
    }
    private static final Set<String> RIFT_FAMILIES=Set.of("bliss","bsl","complementary","iteration","iteration-rp",
            "photon","sildur","solas","sundial-lite");
    static void run()throws Exception{
        List<Path> samples;try(var files=Files.list(Path.of("run/shaderpacks"))){samples=files.filter(p->p.toString().endsWith(".zip")).sorted().toList();}
        Set<String> families=new TreeSet<>();
        for(Path sample:samples) {
            if(!selected(sample))continue;
            var inventory=ShaderPackInventory.readPack(sample);var layers=RawLayerPatchPlan.prepare(inventory);var combined=new TreeMap<>(inventory.sources());combined.putAll(layers.edits());
            var rift=NativeRiftPatchPlan.prepare(ShaderPackInventory.of(combined));
            if(!rift.enabled())continue;
            combined.putAll(rift.edits());
            var density=StormCloudDensityPatchPlan.prepare(ShaderPackInventory.of(combined));
            boolean hasDensity=density.enabled();
            check(hasDensity||density.reason().contains("no native density recipe"),sample.getFileName()+": density "+density.reason());
            if(hasDensity)combined.putAll(density.edits());
            var defaults=new TreeMap<>(combined);
            for(String variant:hasDensity?List.of("default","clouds-off","alternate-clouds","clouds-low","clouds-high","vanilla-clouds"):List.of("default")) {
            var selectedOptions=!hasDensity?Map.<String,String>of()
                    :variant.startsWith("clouds-l")||variant.startsWith("clouds-h")?heightOptions(rift.family(),variant.equals("clouds-high"))
                    :variant.equals("vanilla-clouds")?switch(rift.family()){case "sildur" -> Map.of("Clouds","1");case "complementary" -> Map.of("CLOUD_STYLE_DEFINE","1");default -> options(rift.family(),false);}
                    :options(rift.family(),variant.equals("clouds-off"));
            combined=new TreeMap<>(variant.equals("default")?defaults:configure(defaults,selectedOptions));
            int cloudPrograms=0;
            Path root=Path.of("build/rift-pack-validation",inventory.digest().substring(0,12),variant);Files.createDirectories(root);
            for(var entry:combined.entrySet()){Path file=root.resolve(entry.getKey());Files.createDirectories(file.getParent());Files.writeString(file,entry.getValue());}
            var changed=new HashSet<String>(rift.edits().keySet());changed.addAll(density.edits().keySet());
            affectedPrograms(root,combined,changed,sample.getFileName()+" ["+variant+"]");
            for(var program:rift.programs()){
                String baseName=program.array().toLowerCase(Locale.ROOT)+(program.index()==0?"":program.index());
                String entry=Files.isRegularFile(root.resolve("world0/"+baseName+".fsh"))?"world0/"+baseName:baseName;
                String vertex=preprocess(root,entry+".vsh"),fragment=preprocess(root,entry+".fsh");String geometry=Files.isRegularFile(root.resolve(entry+".gsh"))?preprocess(root,entry+".gsh"):null;
                check(fragment.contains(program.marker()),"effective native rift marker: "+entry);
                var transformed=net.irisshaders.iris.pipeline.transform.TransformPatcher.patchComposite("cmi-rift-"+baseName,vertex,geometry,fragment,net.irisshaders.iris.shaderpack.texture.TextureStage.COMPOSITE_AND_FINAL,new it.unimi.dsi.fastutil.objects.Object2ObjectOpenHashMap<>());
                var shaders=new ArrayList<Integer>();int linked=GL20.glCreateProgram();try {
                for(String suffix:geometry==null?List.of(".fsh",".vsh"):List.of(".fsh",".vsh",".gsh")) {
                String name=baseName+suffix;
                check(Files.isRegularFile(root.resolve(entry+suffix)),"program "+entry+suffix+" for "+sample.getFileName());
                String source=transformed.get(suffix.equals(".fsh")?net.irisshaders.iris.pipeline.transform.PatchShaderType.FRAGMENT:suffix.equals(".gsh")?net.irisshaders.iris.pipeline.transform.PatchShaderType.GEOMETRY:net.irisshaders.iris.pipeline.transform.PatchShaderType.VERTEX);
                int shader=compile(source,suffix.equals(".fsh")?GL20.GL_FRAGMENT_SHADER:suffix.equals(".gsh")?GL32.GL_GEOMETRY_SHADER:GL20.GL_VERTEX_SHADER,sample.getFileName()+" "+entry,root.resolve("cmi-"+name+".glsl"));shaders.add(shader);GL20.glAttachShader(linked,shader);
                }
                GL20.glLinkProgram(linked);check(GL20.glGetProgrami(linked,GL20.GL_LINK_STATUS)==GL11.GL_TRUE,sample.getFileName()+" "+entry+" link: "+GL20.glGetProgramInfoLog(linked));
                if(GL20.glGetUniformLocation(linked,"CmiStormCloud")>=0&&GL20.glGetUniformLocation(linked,"CmiStormCenter")>=0)cloudPrograms++;
                if(program.required()){check(GL20.glGetUniformLocation(linked,"CmiRiftEnabled")>=0,"Required main sky has no active rift enable uniform: "+sample.getFileName()+" "+entry);check(GL20.glGetUniformLocation(linked,"CmiTargetSky")>=0,"Required main sky has no native target sampler: "+sample.getFileName()+" "+entry);check(GL20.glGetUniformLocation(linked,"CmiJuliaHit")>=0,"Required main sky has no Julia projection sampler: "+sample.getFileName()+" "+entry);}
                } finally {for(int shader:shaders)GL20.glDeleteShader(shader);GL20.glDeleteProgram(linked);}
            }
            for(var program:rift.programs()) {
                String name=program.array().toLowerCase(Locale.ROOT)+(program.index()==0?"":program.index());
                String entry=Files.isRegularFile(root.resolve("world0/"+name+".fsh"))?"world0/"+name:name;
                String vertex=NativeSkySources.readOnly(preprocess(root,entry+".vsh"));
                String fragment=NativeSkySources.isolate(preprocess(root,entry+".fsh"),rift.family());
                String geometry=Files.isRegularFile(root.resolve(entry+".gsh"))?NativeSkySources.readOnly(preprocess(root,entry+".gsh")):null;
                var transformed=net.irisshaders.iris.pipeline.transform.TransformPatcher.patchComposite("cmi_target_"+name,vertex,geometry,fragment,net.irisshaders.iris.shaderpack.texture.TextureStage.COMPOSITE_AND_FINAL,new it.unimi.dsi.fastutil.objects.Object2ObjectOpenHashMap<>());
                var ids=new ArrayList<Integer>();int link=GL20.glCreateProgram();
                try {
                    for(var stage:transformed.entrySet()) {
                        if(stage.getValue()==null)continue;
                        int type=stage.getKey()==net.irisshaders.iris.pipeline.transform.PatchShaderType.VERTEX?GL20.GL_VERTEX_SHADER:stage.getKey()==net.irisshaders.iris.pipeline.transform.PatchShaderType.GEOMETRY?GL32.GL_GEOMETRY_SHADER:GL20.GL_FRAGMENT_SHADER;
                        int id=compile(stage.getValue(),type,"target "+sample.getFileName()+" "+name,root.resolve("target-"+name+"-"+stage.getKey()+".glsl"));ids.add(id);GL20.glAttachShader(link,id);
                    }
                    GL20.glLinkProgram(link);check(GL20.glGetProgrami(link,GL20.GL_LINK_STATUS)!=0,"target link "+sample.getFileName()+" "+name+": "+GL20.glGetProgramInfoLog(link));
                } finally {ids.forEach(GL20::glDeleteShader);GL20.glDeleteProgram(link);}
            }
            if(variant.equals("vanilla-clouds"))targetVanillaCloudProgram(root,rift.family());
            if(variant.equals("default")&&hasDensity)check(cloudPrograms>0,"effective default cloud field "+sample.getFileName());
            // Some packs retain cloud-shadow helpers even with visible clouds disabled; uniform liveness alone is not a visibility claim.
            System.out.println(sample.getFileName()+" ["+variant+"]: native source and isolated target sky/cloud programs compiled; cloud field programs="+cloudPrograms);
            }
            families.add(rift.family());
        }
        int cloudOnly=cloudDensityOnly();
        check(!families.isEmpty()||cloudOnly>0,"no selected archive matches a native Rift or cloud source contract");
        if (!hasSampleFilter()) {
            var missing=new TreeSet<>(RIFT_FAMILIES);missing.removeAll(families);
            check(missing.isEmpty(),"missing native Rift families: "+missing);
        }
        System.out.println("Native rift pack validation: "+checks+" assertions passed for "+families+(cloudOnly>0?"; cloud-only density archives="+cloudOnly:""));
    }
    static int cloudDensityOnly()throws Exception{
        int validated=0;
        List<Path> samples;try(var files=Files.list(Path.of("run/shaderpacks"))){samples=files.filter(p->p.toString().endsWith(".zip")).sorted().toList();}
        for(Path sample:samples){
            if(!selected(sample))continue;
            var inventory=ShaderPackInventory.readPack(sample);var layers=RawLayerPatchPlan.prepare(inventory);
            var combined=new TreeMap<>(inventory.sources());combined.putAll(layers.edits());
            if(NativeRiftPatchPlan.prepare(ShaderPackInventory.of(combined)).enabled())continue;
            var density=StormCloudDensityPatchPlan.prepare(ShaderPackInventory.of(combined));
            if(!density.enabled())continue;
            combined.putAll(density.edits());
            Path root=Path.of("build/rift-pack-validation",inventory.digest().substring(0,12),"cloud-only");Files.createDirectories(root);
            for(var entry:combined.entrySet()){Path file=root.resolve(entry.getKey());Files.createDirectories(file.getParent());Files.writeString(file,entry.getValue());}
            affectedPrograms(root,combined,density.edits().keySet(),sample.getFileName()+" [cloud-only]");
            validated++;
            System.out.println(sample.getFileName()+" [cloud-only]: transitive cloud-density consumers compiled");
        }
        return validated;
    }
    static void xessTerrain() throws Exception {
        Path samples = Path.of("run/shaderpacks");
        List<Path> archives;
        try (var files = Files.list(samples)) {
            archives = files.filter(p -> p.toString().endsWith(".zip")).sorted().toList();
        }
        var families = EnumSet.noneOf(com.iridium126.createmanaindustry.client.xessfg.XessFgPack.class);
        for (Path archive : archives) {
            if (!selected(archive)) continue;
            var pack = ShaderPackInventory.readPack(archive);
            var layers = RawLayerPatchPlan.prepare(pack);
            var sources = new TreeMap<>(pack.sources());
            sources.putAll(layers.edits());
            var rift = NativeRiftPatchPlan.prepare(ShaderPackInventory.of(sources));
            var family = com.iridium126.createmanaindustry.client.xessfg.XessFgPack.detect(pack);
            if (family == null) continue;
            if (!rift.enabled()) continue;
            if (family == com.iridium126.createmanaindustry.client.xessfg.XessFgPack.BSL
                    || family == com.iridium126.createmanaindustry.client.xessfg.XessFgPack.COMPLEMENTARY)
                check(family.hasHandDeformation(pack), family + " first-person deformation source changed");
            Path root = Path.of("build/xessfg-iris-history", family.name());
            Files.createDirectories(root);
            for (var entry : sources.entrySet()) {
                Path path = root.resolve(entry.getKey());
                Files.createDirectories(path.getParent());
                Files.writeString(path, entry.getValue());
            }
            int linked = 0;
            boolean opaqueLinked = false, geometryLinked = false;
            for (String pass : List.of("gbuffers_terrain", "gbuffers_terrain_solid", "gbuffers_terrain_cutout", "gbuffers_water")) {
                String name = sources.containsKey("world0/" + pass + ".vsh") ? "world0/" + pass : pass;
                if (pass.equals("gbuffers_terrain") && !sources.containsKey(name + ".vsh")
                        && family == com.iridium126.createmanaindustry.client.xessfg.XessFgPack.SILDUR)
                    name = sources.containsKey("gbuffers_textured_lit.vsh") ? "gbuffers_textured_lit" : "gbuffers_textured";
                if (!sources.containsKey(name + ".vsh") || !sources.containsKey(name + ".fsh")) continue;
                var materialDefines = List.of(new StringPair("MC_NORMAL_MAP", "1"), new StringPair("MC_SPECULAR_MAP", "1"));
                String vertex = preprocess(root, name + ".vsh", materialDefines);
                String geometry = sources.containsKey(name + ".gsh") ? preprocess(root, name + ".gsh", materialDefines) : null;
                String fragment = preprocess(root, name + ".fsh", materialDefines);
                var result = net.irisshaders.iris.pipeline.transform.TransformPatcher.patchSodium(name,
                        vertex, geometry, null, null, fragment, net.irisshaders.iris.gl.blending.AlphaTests.ONE_TENTH_ALPHA,
                        new it.unimi.dsi.fastutil.objects.Object2ObjectOpenHashMap<>());
                var vanilla = net.irisshaders.iris.pipeline.transform.TransformPatcher.patchVanilla(name + "_sable",
                        vertex, geometry, null, null, fragment, net.irisshaders.iris.gl.blending.AlphaTests.ONE_TENTH_ALPHA,
                        false, true, new net.irisshaders.iris.gl.state.ShaderAttributeInputs(true, true, false, true, true),
                        new it.unimi.dsi.fastutil.objects.Object2ObjectOpenHashMap<>());
                var vertexStage = net.irisshaders.iris.pipeline.transform.PatchShaderType.VERTEX;
                var fragmentStage = net.irisshaders.iris.pipeline.transform.PatchShaderType.FRAGMENT;
                var geometryStage = net.irisshaders.iris.pipeline.transform.PatchShaderType.GEOMETRY;
                var sable = com.iridium126.createmanaindustry.client.xessfg.XessFgGpuShaderSources.sable(vanilla.get(fragmentStage));
                check(sable != null, name + " Sable fragment insertion");
                int sableProgram = GL20.glCreateProgram();
                int sableVertex = linkStage(vanilla.get(vertexStage), GL20.GL_VERTEX_SHADER, root.resolve(pass + "-sable.vert"));
                int sableFragment = linkStage(sable, GL20.GL_FRAGMENT_SHADER, root.resolve(pass + "-sable.frag"));
                GL20.glAttachShader(sableProgram, sableVertex);
                GL20.glAttachShader(sableProgram, sableFragment);
                if (vanilla.get(geometryStage) != null) {
                    int sableGeometry = linkStage(vanilla.get(geometryStage), GL32.GL_GEOMETRY_SHADER, root.resolve(pass + "-sable.geom"));
                    GL20.glAttachShader(sableProgram, sableGeometry);
                    GL20.glDeleteShader(sableGeometry);
                }
                GL20.glLinkProgram(sableProgram);
                check(GL20.glGetProgrami(sableProgram, GL20.GL_LINK_STATUS) != 0,
                        name + " Sable G-buffer link: " + GL20.glGetProgramInfoLog(sableProgram));
                check(GL20.glGetUniformLocation(sableProgram, "cmiSableToPrevious") >= 0, name + " Sable motion inactive");
                GL20.glDeleteShader(sableVertex);
                GL20.glDeleteShader(sableFragment);
                GL20.glDeleteProgram(sableProgram);
                String forwarded = null;
                if (geometry != null) {
                    forwarded = com.iridium126.createmanaindustry.client.xessfg.XessFgGpuShaderSources.terrainGeometry(family,
                            result.get(net.irisshaders.iris.pipeline.transform.PatchShaderType.GEOMETRY));
                    check(forwarded != null, name + " has no XeSS geometry forwarding anchor");
                }
                var decorated = com.iridium126.createmanaindustry.client.xessfg.XessFgGpuShaderSources.terrain(family,
                        result.get(net.irisshaders.iris.pipeline.transform.PatchShaderType.VERTEX),
                        result.get(net.irisshaders.iris.pipeline.transform.PatchShaderType.FRAGMENT), pass.endsWith("water"),
                        forwarded != null);
                check(decorated != null, name + " has no XeSS vertex anchor");
                int vs = linkStage(decorated.vertex(), GL20.GL_VERTEX_SHADER, root.resolve(pass + "-history.vert"));
                int fs = linkStage(decorated.fragment(), GL20.GL_FRAGMENT_SHADER, root.resolve(pass + "-history.frag"));
                int program = GL20.glCreateProgram();
                GL20.glAttachShader(program, vs);
                GL20.glAttachShader(program, fs);
                int gs = 0;
                if (forwarded != null) {
                    gs = linkStage(forwarded, GL32.GL_GEOMETRY_SHADER, root.resolve(pass + "-history.geom"));
                    GL20.glAttachShader(program, gs);
                    geometryLinked = true;
                }
                GL20.glLinkProgram(program);
                check(GL20.glGetProgrami(program, GL20.GL_LINK_STATUS) != 0, name + ": " + GL20.glGetProgramInfoLog(program));
                check(GL31.glGetUniformBlockIndex(program, "CmiFgGrid") != GL31.GL_INVALID_INDEX, name + " motion inactive");
                GL20.glDeleteProgram(program);
                GL20.glDeleteShader(vs);
                GL20.glDeleteShader(fs);
                if (gs != 0) GL20.glDeleteShader(gs);
                opaqueLinked |= !pass.endsWith("water");
                linked++;
            }
            check(opaqueLinked, family + " did not compile an opaque terrain program");
            if (family == XessFgPack.ITERATION || family == XessFgPack.ITERATION_RP)
                check(geometryLinked, "IterationT terrain did not link its geometry stage");
            families.add(family);
            System.out.println(family + " XeSS-FG terrain programs linked: " + linked);
        }
        check(!families.isEmpty(), "no selected archive matches a XeSS-FG pack contract");
        if(!hasSampleFilter())
            check(families.equals(EnumSet.allOf(XessFgPack.class)), "not all XeSS-FG families linked: " + families);
    }

    static int linkStage(String source, int type, Path output) throws Exception {
        Files.writeString(output, source);
        int shader = GL20.glCreateShader(type);
        GL20.glShaderSource(shader, source);
        GL20.glCompileShader(shader);
        check(GL20.glGetShaderi(shader, GL20.GL_COMPILE_STATUS) != 0, output + ": " + GL20.glGetShaderInfoLog(shader));
        return shader;
    }

    static void dlssPacks() throws Exception {
        var families = EnumSet.noneOf(XessFgPack.class);
        List<Path> samples;
        try (var files = Files.list(Path.of("run/shaderpacks"))) {
            samples = files.filter(p -> p.toString().endsWith(".zip")).sorted().toList();
        }
        int programs = 0;
        for (Path sample : samples) {
            if (!selected(sample)) continue;
            var stock = ShaderPackInventory.readPack(sample);
            var sources = new TreeMap<>(stock.sources());
            sources.putAll(RawLayerPatchPlan.prepare(stock).edits());
            var rift = NativeRiftPatchPlan.prepare(ShaderPackInventory.of(sources));
            var family = XessFgPack.detect(stock);
            if (family == null) continue;
            if (!rift.enabled()) continue;
            sources.putAll(rift.edits());
            sources.putAll(StormCloudDensityPatchPlan.prepare(ShaderPackInventory.of(sources)).edits());
            var plan = DlssPack.detect(ShaderPackInventory.of(sources), family);
            check(plan != null, family + " reconstruction source contract");
            sources.putAll(plan.sources());
            programs += dlssPrograms(family, plan, sources, "default",stock.source("Lib/Programs/Composite/TAA.glsl"));
            if (family == XessFgPack.BLISS)
                programs += dlssPrograms(family, plan, configure(sources, Map.of("TAA_UPSCALING", "")), "taau","");
            if (family == XessFgPack.PHOTON)
                programs += dlssPrograms(family, plan, configure(sources, Map.of("TAAU", "")), "taau","");
            families.add(family);
        }
        check(!families.isEmpty(), "no selected archive matches a DLSS pack contract");
        if(!hasSampleFilter())
            check(families.equals(EnumSet.allOf(XessFgPack.class)), "not all DLSS families linked: " + families);
        System.out.println("DLSS Iris validation: " + programs + " linked programs, " + checks + " assertions");
    }

    private static boolean hasSampleFilter() {
        return !System.getProperty("cmi.shaderpack.sample","").isEmpty();
    }

    private static boolean selected(Path archive) {
        String filter=System.getProperty("cmi.shaderpack.sample","");
        return archive.getFileName().toString().contains(filter);
    }

    static int dlssPrograms(XessFgPack family,DlssPack plan,Map<String,String> sources,String variant,String stockTaa)throws Exception {
        Path root = Path.of("build/dlss-iris-validation", family.name(), variant);
        for (var entry : sources.entrySet()) {
            Path file = root.resolve(entry.getKey());
            Files.createDirectories(file.getParent());
            Files.writeString(file, entry.getValue());
        }
        int linked = 0;
        for (String dimension : List.of("", "world0/", "world-1/", "world1/")) {
            String base = dimension + plan.pass();
            if (!sources.containsKey(base + ".fsh")) continue;
            check(depends(sources, base + ".fsh", plan.sources().keySet(), new HashSet<>()),
                    family + " effective reconstruction entry " + base);
            String fragment = preprocess(root, base + ".fsh");
            String vertex = preprocess(root, base + ".vsh");
            String geometry = sources.containsKey(base + ".gsh") ? preprocess(root, base + ".gsh") : null;
            var transformed = net.irisshaders.iris.pipeline.transform.TransformPatcher.patchComposite(
                    "cmi-dlss-" + base, vertex, geometry, fragment,
                    net.irisshaders.iris.shaderpack.texture.TextureStage.COMPOSITE_AND_FINAL,
                    new it.unimi.dsi.fastutil.objects.Object2ObjectOpenHashMap<>());
            int program = GL20.glCreateProgram();
            var shaders = new ArrayList<Integer>();
            try {
                for (var stage : transformed.entrySet()) {
                    if (stage.getValue() == null) continue;
                    int type = switch (stage.getKey()) {
                        case VERTEX -> GL20.GL_VERTEX_SHADER;
                        case FRAGMENT -> GL20.GL_FRAGMENT_SHADER;
                        case GEOMETRY -> GL32.GL_GEOMETRY_SHADER;
                        default -> throw new IllegalStateException("Unexpected composite stage " + stage.getKey());
                    };
                    int id = compile(stage.getValue(), type, family + " " + base,
                            root.resolve(base.replace('/', '_') + "-" + stage.getKey() + ".glsl"));
                    shaders.add(id);
                    GL20.glAttachShader(program, id);
                }
                GL20.glLinkProgram(program);
                check(GL20.glGetProgrami(program, GL20.GL_LINK_STATUS) != 0,
                        family + " " + base + ": " + GL20.glGetProgramInfoLog(program));
                int uniform = GL20.glGetUniformLocation(program, DlssPack.RESOLVE);
                check(uniform >= 0, family + " active reconstruction switch");
                check(GL20.glGetUniformi(program, uniform) == 0, family + " original reconstruction is the default");
                GL41.glProgramUniform1i(program, uniform, 1);
                check(GL20.glGetUniformi(program, uniform) == 1, family + " reconstruction switch");
                if(family==XessFgPack.ITERATION_RP){
                    int stock=stockIterationRpTaa(root,base,vertex,stockTaa,plan.sources().get("Lib/Programs/Composite/TAA.glsl"));
                    try{iterationRpResolve(program,uniform,stock,root,base);}
                    finally{GL20.glDeleteProgram(stock);}
                }
                System.out.println(family + "/" + variant + " " + base + " linked");
            } finally {
                shaders.forEach(GL20::glDeleteShader);
                GL20.glDeleteProgram(program);
            }
            linked++;
        }
        check(linked >= 3, family + " all dimension programs");
        return linked;
    }

    private static int stockIterationRpTaa(Path root,String base,String vertex,String stock,String patched)throws Exception{
        Path library=root.resolve("Lib/Programs/Composite/TAA.glsl");
        Files.writeString(library,stock);
        String fragment;
        try{fragment=preprocess(root,base+".fsh");}
        finally{Files.writeString(library,patched);}
        var stages=net.irisshaders.iris.pipeline.transform.TransformPatcher.patchComposite(
                "stock-"+base,vertex,null,fragment,net.irisshaders.iris.shaderpack.texture.TextureStage.COMPOSITE_AND_FINAL,
                new it.unimi.dsi.fastutil.objects.Object2ObjectOpenHashMap<>());
        int vs=linkStage(stages.get(net.irisshaders.iris.pipeline.transform.PatchShaderType.VERTEX),GL20.GL_VERTEX_SHADER,root.resolve("stock.vert"));
        int fs=linkStage(stages.get(net.irisshaders.iris.pipeline.transform.PatchShaderType.FRAGMENT),GL20.GL_FRAGMENT_SHADER,root.resolve("stock.frag"));
        int result=GL20.glCreateProgram();
        GL20.glAttachShader(result,vs);GL20.glAttachShader(result,fs);GL20.glLinkProgram(result);
        GL20.glDeleteShader(vs);GL20.glDeleteShader(fs);
        check(GL20.glGetProgrami(result,GL20.GL_LINK_STATUS)!=0,base+" stock composite65 links");
        return result;
    }

    /** Run the actual composite65; success must ignore the two different histories. */
    private static void iterationRpResolve(int program,int resolve,int stock,Path root,String base)throws Exception{
        int size=256;
        int color=GL45.glCreateTextures(GL11.GL_TEXTURE_2D);
        int history=GL45.glCreateTextures(GL11.GL_TEXTURE_2D);
        int depth=GL45.glCreateTextures(GL11.GL_TEXTURE_2D);
        int output=GL45.glCreateTextures(GL11.GL_TEXTURE_2D);
        int target=GL45.glCreateFramebuffers(),vao=GL30.glGenVertexArrays(),vertices=GL45.glCreateBuffers();
        try{
            for(int texture:new int[]{color,history,output}){
                GL45.glTextureStorage2D(texture,1,GL30.GL_RGBA32F,size,size);
                GL45.glTextureParameteri(texture,GL11.GL_TEXTURE_MIN_FILTER,GL11.GL_NEAREST);
                GL45.glTextureParameteri(texture,GL11.GL_TEXTURE_MAG_FILTER,GL11.GL_NEAREST);
            }
            GL45.glTextureStorage2D(depth,1,GL30.GL_R32UI,size,size);
            GL44.glClearTexImage(depth,0,GL30.GL_RED_INTEGER,GL11.GL_UNSIGNED_INT,new int[]{Float.floatToRawIntBits(1f)});
            GL44.glClearTexImage(color,0,GL11.GL_RGBA,GL11.GL_FLOAT,new float[]{.125f,.25f,.5f,4});
            GL45.glNamedFramebufferTexture(target,GL30.GL_COLOR_ATTACHMENT0,output,0);
            check(GL45.glCheckNamedFramebufferStatus(target,GL30.GL_FRAMEBUFFER)==GL30.GL_FRAMEBUFFER_COMPLETE,base+" replay target");
            GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER,target);
            GL30.glBindVertexArray(vao);
            int position=GL20.glGetAttribLocation(program,"Position");
            check(position>=0,base+" Iris fullscreen vertex input");
            GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER,vertices);
            GL15.glBufferData(GL15.GL_ARRAY_BUFFER,new float[]{0,0,0,2,0,0,0,2,0},GL15.GL_STATIC_DRAW);
            GL20.glEnableVertexAttribArray(position);
            GL20.glVertexAttribPointer(position,3,GL11.GL_FLOAT,false,12,0L);
            GL11.glViewport(0,0,size,size);
            GL45.glBindTextureUnit(0,color);
            GL45.glBindTextureUnit(1,history);
            GL45.glBindTextureUnit(2,depth);
            for(int linked:new int[]{stock,program}){
                check(GL20.glGetAttribLocation(linked,"Position")==position,base+" stock and candidate share the Iris vertex layout");
                GL20.glUseProgram(linked);
                GL20.glUniform1i(GL20.glGetUniformLocation(linked,"colortex6"),0);
                GL20.glUniform1i(GL20.glGetUniformLocation(linked,"colortex7"),1);
                GL20.glUniform1i(GL20.glGetUniformLocation(linked,"depthtexS"),2);
                GL20.glUniform1i(GL20.glGetUniformLocation(linked,"waterDepth2D"),2);
                GL20.glUniform2f(GL20.glGetUniformLocation(linked,"pixelSize"),1f/size,1f/size);
                GL20.glUniform2f(GL20.glGetUniformLocation(linked,"screenSize"),size,size);
                GL20.glUniform1f(GL20.glGetUniformLocation(linked,"far"),256);
            }
            var rows=new ArrayList<>(List.of("mode,frame,r,g,b,alpha_bits"));
            float[] firstNative=null;
            int switched=0;
            for(int frame=0;frame<12;frame++){
                // Frames 0 and 2 emulate stock and a failed NGX evaluation, respectively.
                boolean dlss=(frame%3)==1;
                float h=dlss&&frame%2==0?.95f:.75f;
                GL44.glClearTexImage(history,0,GL11.GL_RGBA,GL11.GL_FLOAT,new float[]{h,h,h,0});
                GL20.glUniform1i(resolve,dlss?1:0);
                GL11.glDrawArrays(GL11.GL_TRIANGLES,0,3);
                float[] result=new float[4];
                GL11.glReadPixels(size/2,size/2,1,1,GL11.GL_RGBA,GL11.GL_FLOAT,result);
                if(dlss){
                    switched++;
                    check(result[0]==.125f&&result[1]==.25f&&result[2]==.5f,base+" DLSS preserves RGB independent of history");
                    if(!base.startsWith("world-1/"))check(result[3]==4,base+" reconstructed alpha");
                }else{
                    GL20.glUseProgram(stock);
                    GL11.glDrawArrays(GL11.GL_TRIANGLES,0,3);
                    float[] reference=new float[4];
                    GL11.glReadPixels(size/2,size/2,1,1,GL11.GL_RGBA,GL11.GL_FLOAT,reference);
                    GL20.glUseProgram(program);
                    check(Arrays.equals(reference,result),base+" native history matches the unmodified ZIP");
                    if(firstNative==null)firstNative=result;
                    else check(Arrays.equals(firstNative,result),base+" native history path restored after a skipped resolve");
                }
                rows.add((dlss?"dlss":"native")+","+frame+","+result[0]+","+result[1]+","+result[2]+","+Float.floatToRawIntBits(result[3]));
            }
            check(switched==4&&GL11.glGetError()==0,base+" matched replay sequence");
            Files.write(root.resolve(base.replace('/','_')+"-resolve.csv"),rows);
            iterationRpTaaTiming(program,resolve,stock,root.resolve(base.replace('/','_')+"-timing.csv"));
        }finally{
            GL20.glUseProgram(0);GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER,0);GL30.glBindVertexArray(0);
            for(int texture:new int[]{color,history,depth,output})GL11.glDeleteTextures(texture);
            GL15.glDeleteBuffers(vertices);
            GL30.glDeleteFramebuffers(target);GL30.glDeleteVertexArrays(vao);
        }
    }

    private static void iterationRpTaaTiming(int program,int resolve,int stock,Path output)throws Exception{
        int query=GL15.glGenQueries();
        var rows=new ArrayList<>(List.of("round,mode,draws,cpu_submit_ns,gpu_ns"));
        var modes=List.of("stock_a","stock_a_repeat","patched_inactive","patched_dlss");
        int draws=8;
        try{
            for(int round=-3;round<24;round++){
                for(int step=0;step<modes.size();step++){
                    int modeIndex=Math.floorMod(round+step,modes.size());
                    GL20.glUseProgram(modeIndex<2?stock:program);
                    GL41.glProgramUniform1i(program,resolve,modeIndex==3?1:0);
                    GL15.glBeginQuery(GL33.GL_TIME_ELAPSED,query);
                    long cpuBegin=System.nanoTime();
                    for(int i=0;i<draws;i++)GL11.glDrawArrays(GL11.GL_TRIANGLES,0,3);
                    long cpu=System.nanoTime()-cpuBegin;
                    GL15.glEndQuery(GL33.GL_TIME_ELAPSED);
                    long gpu=GL33.glGetQueryObjectui64(query,GL15.GL_QUERY_RESULT);
                    if(round>=0)rows.add(round+","+modes.get(modeIndex)+","+draws+","+cpu+","+gpu);
                }
            }
            Files.write(output,rows);
        }finally{GL15.glDeleteQueries(query);}
    }

    public static void main(String[] args)throws Exception{
        check(GLFW.glfwInit(),"GLFW");GLFW.glfwWindowHint(GLFW.GLFW_VISIBLE,GLFW.GLFW_FALSE);GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MAJOR,4);GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MINOR,5);GLFW.glfwWindowHint(GLFW.GLFW_OPENGL_PROFILE,GLFW.GLFW_OPENGL_COMPAT_PROFILE);
        long window=GLFW.glfwCreateWindow(32,32,"Native rift pack validation",0,0);check(window!=0,"OpenGL context");
        try {
            GLFW.glfwMakeContextCurrent(window);
            GL.createCapabilities();
            System.out.println(GL11.glGetString(GL11.GL_RENDERER));
            if (Arrays.asList(args).contains("--dlss")) dlssPacks();
            else if (Arrays.asList(args).contains("--xess-terrain")) xessTerrain();
            else run();
        }
        finally{GpuValidationSupport.close(window);}
    }
}
