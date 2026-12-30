package com.iridium126.createmanaindustry.client.particles.engine;

import java.io.IOException;
import java.util.ArrayList;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.*;
import static org.junit.jupiter.api.Assertions.*;

/** Actual NeoForge dispatch ordering and the lifecycle boundary, without bootstrapping the game. */
class ParticleRenderLifecycleContractTest {
    private static final String SCENE="com/iridium126/createmanaindustry/client/render/scene/";
    private static final String ENGINE="com/iridium126/createmanaindustry/client/particles/engine/";
    private static ClassNode read(String name) throws IOException {
        try(var stream=ParticleRenderLifecycleContractTest.class.getClassLoader().getResourceAsStream(name+".class")) {
            assertNotNull(stream,name);var node=new ClassNode();new ClassReader(stream).accept(node,0);return node;
        }
    }
    private static MethodNode method(ClassNode type,String name) {
        return type.methods.stream().filter(m->m.name.equals(name)).max(java.util.Comparator.comparingInt(m->m.instructions.size())).orElseThrow();
    }
    private static boolean calls(MethodNode method,String owner,String name) {
        for(var insn:method.instructions)if(insn instanceof MethodInsnNode call&&call.owner.equals(owner)&&call.name.equals(name))return true;
        return false;
    }
    @Test void packCompilationPrecedesDemandAndNeverRunsInShadowDraws() throws IOException {
        var hook=read("com/iridium126/createmanaindustry/client/particles/shaderpack/CMIPackEntityMergeHook");
        var render=method(hook,"render");
        int compile=-1, atlas=-1, demand=-1;
        for(int i=0;i<render.instructions.size();i++) if(render.instructions.get(i) instanceof MethodInsnNode call) {
            if(call.name.equals("ensureCompiledWithListener"))compile=i;
            if(call.owner.equals(ENGINE+"ParticleAtlas")&&call.name.equals("ready"))atlas=i;
            if(call.owner.equals(ENGINE+"BurnerAllayGpu")&&call.name.equals("pending"))demand=i;
        }
        assertTrue(compile>=0 && compile<atlas && compile<demand);
        assertFalse(calls(method(hook,"renderShadow"),hook.name,"ensureCompiledWithListener"));
        var compiler=read("com/iridium126/createmanaindustry/client/particles/shaderpack/ShaderPackProgramCompiler");
        for(String action : new String[]{"reset","fail"})
            assertTrue(calls(method(compiler,action),"java/util/ArrayDeque","clear"));
        assertTrue(calls(method(compiler,"isReady"),"java/util/ArrayDeque","isEmpty"));
    }

    @Test void stagedKernelsFollowBackendAndShadowSelection() {
        for(boolean nativeBackend : new boolean[]{true,false}) for(boolean shadows : new boolean[]{true,false}) {
            var expected=java.util.EnumSet.of(StormComputePrograms.DISPLAY, StormComputePrograms.POSE,
                    StormComputePrograms.INTERACTION, StormComputePrograms.BODY_TILES);
            if(nativeBackend) expected.add(StormComputePrograms.PROJECTION);
            else expected.addAll(java.util.EnumSet.of(StormComputePrograms.MOTION, StormComputePrograms.BVH));
            if(shadows) expected.addAll(java.util.EnumSet.of(StormComputePrograms.SHADOW_PREPARE,
                    StormComputePrograms.SHADOW_COLLECT, StormComputePrograms.SHADOW_FINISH));
            for(var kernel:StormComputePrograms.values())
                assertEquals(expected.contains(kernel),kernel.needed(nativeBackend,shadows),kernel.name());
        }
    }

    @Test void stagedProgramsFollowResourceLifecycle() throws IOException {
        var runtime=read(ENGINE+"ParticleRuntime");
        assertTrue(calls(method(runtime,"prepareResources"),ENGINE+"StormComputePrograms","advance"));
        for(String action : new String[]{"reloadPrograms","resetWorld","closeResources"})
            assertTrue(calls(method(runtime,action),ENGINE+"StormComputePrograms","invalidate"),action);
        for(String owner : new String[]{"ModelRenderPublication","ModelPosePublication","ModelShadowGpu",
                "StormInteractionGpu","StormProjectionGpu","spatial/OpenGlStormScene","spatial/GlSpatialIndex"})
            assertTrue(read(ENGINE+owner).methods.stream().anyMatch(m->calls(m,ENGINE+"StormComputePrograms","acquire")),owner);
    }

    @Test void selectedUpdateBindsActualPoolCapacityBeforeDispatch()throws IOException{
        var simulate=method(read(ENGINE+"ParticleRuntime$FrameCandidate"),"simulate");
        int parameters=-1,selected=-1,capacity=-1,identities=-1,dispatch=-1;
        for(int i=0;i<simulate.instructions.size();i++)if(simulate.instructions.get(i) instanceof MethodInsnNode call){
            if(call.owner.equals(ENGINE+"SimulationParameters")&&call.name.equals("upload"))parameters=i;
            if(parameters>=0&&call.owner.endsWith("/GpuBindings")&&call.name.equals("program"))selected=i;
            if(call.owner.equals(ENGINE+"ParticleBuffers")&&call.name.equals("bindUpdateCapacity"))capacity=i;
            if(capacity>=0&&call.owner.equals(ENGINE+"ParticleBuffers")&&call.name.equals("bindIdentities"))identities=i;
            if(capacity>=0&&call.owner.equals(ENGINE+"ParticleBuffers")&&call.name.equals("dispatch")){dispatch=i;break;}
        }
        assertTrue(parameters>=0&&parameters<selected&&selected<capacity&&capacity<identities&&identities<dispatch,
                "Dedicated update kernels use the tick UBO and legacy column recovery receives its explicit capacity");
        assertTrue(calls(method(read(ENGINE+"SimulationParameters"),"upload"),
                "com/iridium126/createmanaindustry/client/gpu/state/GpuBindings","bindBase"));
    }
    @Test void goldManualCommandsArmTheSharedAmbientOwner()throws IOException{
        var runtime=method(read(ENGINE+"ParticleRuntime"),"ensureEmitterRuntime");
        assertTrue(calls(runtime,ENGINE+"AllayFeatherGpu","source"));boolean gold=false;
        for(var insn:runtime.instructions)if(insn instanceof IntInsnNode literal&&literal.operand==9)gold=true;
        assertTrue(gold,"manual allay_gold must arm counters before GPU emission");
    }
    @Test void feathersUseEntityMergeButNeverModelShadowDraw() throws IOException {
        var hook=read("com/iridium126/createmanaindustry/client/particles/shaderpack/CMIPackEntityMergeHook");
        assertTrue(calls(method(hook,"drawEntities"),ENGINE+"AllayFeatherGpu","drawMerged"));
        assertFalse(calls(method(hook,"renderShadow"),ENGINE+"AllayFeatherGpu","drawMerged"));
        var renderer=read(SCENE+"ParticleRenderer");
        var draw=method(renderer,"draw");
        assertTrue(calls(draw,renderer.name,"drawOwned"));
        assertTrue(calls(draw,"com/iridium126/createmanaindustry/client/gpu/state/GpuComputeState","capture"));
        assertTrue(calls(draw,"com/iridium126/createmanaindustry/client/gpu/state/GpuComputeState","restore"));
        assertTrue(draw.tryCatchBlocks.stream().anyMatch(block->block.type==null));
        assertTrue(calls(method(renderer,"drawOwned"),ENGINE+"AllayFeatherGpu","draw"));
        assertFalse(calls(method(renderer,"drawModels"),ENGINE+"AllayFeatherGpu","draw"));
    }
    @Test void featherUniformsFollowProgramSelectionAndUnloadedAtlasesNeverEnterMerge() throws IOException {
        var cull=method(read(ENGINE+"ParticleRuntime$FrameCandidate"),"cullSort");
        int program=-1,feather=-1;
        for(int i=0;i<cull.instructions.size();i++)if(cull.instructions.get(i) instanceof MethodInsnNode call){
            if(call.owner.endsWith("/GpuBindings")&&call.name.equals("program"))program=i;
            if(call.owner.equals(ENGINE+"AllayFeatherGpu")&&call.name.equals("bind")){
                feather=i;assertTrue(program>=0&&program<i,"Feather glUniform calls require the census program to be current");
            }
        }
        assertTrue(feather>=0);
        assertTrue(calls(method(read(ENGINE+"ModelRenderPublication"),"prepareMainLists"),ENGINE+"AllayFeatherGpu","publishDisplay"));
        var hook=read("com/iridium126/createmanaindustry/client/particles/shaderpack/CMIPackEntityMergeHook");
        for(String entry:new String[]{"render","renderShadow"})
            assertTrue(calls(method(hook,entry),ENGINE+"ParticleAtlas","ready"),entry+" must skip the unallocated atlas");
        var lod=method(read(ENGINE+"StormLodGpu"),"prepare");
        assertTrue(calls(lod,ENGINE+"ParticleAtlas","ensureLoaded"),"LOD-only storms need the atlas without a MODEL emitter");
    }
    @Test void featherGroundRestoresDispatchCommandsAndWaveFeedbackBindsItsOwn() throws IOException {
        var ground=method(read(ENGINE+"AllayFeatherGpu"),"ground");
        assertTrue(calls(ground,ENGINE+"ParticleBuffers","bindDispatch"));
        assertTrue(ground.tryCatchBlocks.stream().anyMatch(block->block.type==null),"Dispatch binding must also be restored on failure");
        var wave=method(read(ENGINE+"ParticleRuntime"),"captureWaveContacts");int binding=-1,dispatch=-1;
        for(int i=0;i<wave.instructions.size();i++)if(wave.instructions.get(i) instanceof MethodInsnNode call&&call.owner.equals(ENGINE+"ParticleBuffers")){
            if(call.name.equals("bindDispatch"))binding=i;
            if(call.name.equals("dispatch"))dispatch=i;
        }
        assertTrue(binding>=0&&dispatch>binding,"Storm feedback must not inherit the feather grid as indirect command storage");
    }
    @Test void reportsAreOnlyBuiltOnDemandAndModesAreLatchedBeforeRendering()throws IOException {
        var hook=read("com/iridium126/createmanaindustry/client/particles/shaderpack/CMIPackEntityMergeHook");
        assertFalse(calls(method(hook,"renderShadow"),"com/iridium126/createmanaindustry/client/gpu/profile/GpuPassTelemetry","report"));
        var command=read("com/iridium126/createmanaindustry/client/particles/command/CMIParticleCommand");
        assertFalse(calls(method(command,"status"),"com/iridium126/createmanaindustry/client/gpu/profile/GpuBudgetLedger","snapshot"));
        assertTrue(calls(method(command,"showProfile"),"com/iridium126/createmanaindustry/client/gpu/profile/GpuBudgetLedger","snapshot"));
        String storm="com/iridium126/createmanaindustry/client/allaystorm/AllayStormRuntime";
        assertFalse(calls(method(command,"status"),storm,"attackStatus"),"Basic status must not include the full storm diagnostic report, even with profiling enabled");
        var status=method(command,"status");
        String output="com/iridium126/createmanaindustry/infrastructure/output/CMICommandOutput";
        int reports=0;
        for(var insn:status.instructions)if(insn instanceof MethodInsnNode call
                &&call.owner.equals(output)&&call.name.equals("sendReport"))reports++;
        assertEquals(1,reports,
                "status must send exactly one structured particle summary through CMICommandOutput");
        assertTrue(calls(method(command,"status"),command.name,"engine"),
                "Basic status must keep the shared engine availability guard");
        assertTrue(calls(method(command,"showProfile"),storm,"attackStatus"));
        assertFalse(calls(method(read(storm),"attackStatus"),"com/iridium126/createmanaindustry/client/allaystorm/StormCollisionRuntime","status"),"Detailed reports must not append the old unformatted collision dump");
        var scene=read(SCENE+"ClientGpuScene");
        assertTrue(calls(method(scene,"enterLevelFrame"),SCENE+"ClientGpuScene","measurementBoundary"));
        assertTrue(calls(method(scene,"measurementBoundary"),ENGINE+"ParticleDiagnostics","applyRequestedState"));
        assertTrue(calls(method(scene,"onLevelChanged"),SCENE+"ClientGpuScene","resetMeasurements"));
        assertTrue(calls(method(scene,"close"),SCENE+"ClientGpuScene","resetMeasurements"));
    }
    @Test void irisShadowAccountingIncludesPreparationAndEveryDrawWithoutAddingTheDetailTwice()throws IOException {
        var shadow=method(read("com/iridium126/createmanaindustry/client/particles/shaderpack/CMIPackEntityMergeHook"),"renderShadow");
        int begin=-1,prepare=-1,lastDraw=-1,end=Integer.MAX_VALUE;
        String telemetry="";
        for(int i=0;i<shadow.instructions.size();i++){
            if(shadow.instructions.get(i) instanceof FieldInsnNode field&&field.owner.endsWith("/CMIPackEntityMergeHook")&&field.desc.endsWith("/GpuPassTelemetry;"))telemetry=field.name;
            if(!(shadow.instructions.get(i) instanceof MethodInsnNode call))continue;
            if(call.owner.endsWith("/GpuPassTelemetry")&&call.name.equals("begin")&&telemetry.equals("SHADOW_TIMING"))begin=i;
            if(call.owner.endsWith("/ModelShadowGpu")&&call.name.equals("prepare"))prepare=i;
            if(call.owner.equals(ENGINE+"ParticleBuffers")&&call.name.startsWith("drawModel"))lastDraw=i;
            if(call.owner.endsWith("/GpuPassTelemetry")&&call.name.equals("end")) {
                if(telemetry.equals("SHADOW_TIMING"))end=Math.min(end,i);assertEquals("(Z)V",call.desc,"Failed shadow samples must be discarded");
            }
        }
        assertTrue(begin>=0&&prepare>begin&&lastDraw>prepare&&end>lastDraw);
    }
    @Test void neoForgeLateStageIsOutsideLevelRendererAndInsideGameRenderer() throws IOException {
        var render=method(read("net/minecraft/client/renderer/GameRenderer"),"renderLevel");
        int world=-1,stage=-1,dispatch=-1;
        for(int i=0;i<render.instructions.size();i++) {
            var insn=render.instructions.get(i);
            if(insn instanceof MethodInsnNode call&&call.owner.equals("net/minecraft/client/renderer/LevelRenderer")&&call.name.equals("renderLevel"))world=i;
            if(insn instanceof FieldInsnNode field&&field.name.equals("AFTER_LEVEL"))stage=i;
            if(stage>=0&&insn instanceof MethodInsnNode call&&call.owner.equals("net/neoforged/neoforge/client/ClientHooks")&&call.name.equals("dispatchRenderStage")){dispatch=i;break;}
        }
        assertTrue(world>=0&&stage>world&&dispatch>stage,"Late material draws run after LevelRenderer returns");
        var mixin=read("com/iridium126/createmanaindustry/mixin/render/ParticleLevelFrameMixin");
        var scope=method(mixin,"cmi$particleRenderScope");var annotations=new ArrayList<AnnotationNode>();
        if(scope.visibleAnnotations!=null)annotations.addAll(scope.visibleAnnotations);
        if(scope.invisibleAnnotations!=null)annotations.addAll(scope.invisibleAnnotations);
        var wrapper=annotations.stream().filter(a->a.desc.endsWith("/WrapMethod;")).findFirst().orElseThrow();
        assertTrue(wrapper.values.toString().contains("renderLevel(Lnet/minecraft/client/DeltaTracker;)V"));
        assertTrue(calls(scope,SCENE+"ClientGpuScene","enterLevelFrame"));
        assertTrue(calls(scope,SCENE+"ClientGpuScene","leaveLevelFrame"));
        assertTrue(scope.tryCatchBlocks.stream().anyMatch(b->b.type==null),"Scope must close on exceptions too");
        var capture=method(mixin,"cmi$particleLevelFrame");
        assertTrue(calls(capture,SCENE+"ClientGpuScene","captureLevelFrame"));
        assertFalse(calls(capture,SCENE+"ClientGpuScene","leaveLevelFrame"),"Returning from LevelRenderer must not disarm AFTER_LEVEL");
    }
    @Test void everyLateMaterialRebindsItsInputsAndHexSelectsItsOwnProgram() throws IOException {
        var draws=read(SCENE+"ParticleRenderer");
        assertTrue(calls(method(draws,"drawPass"),ENGINE+"ParticleBuffers","bindBillboardDrawInputs"));
        assertTrue(calls(method(draws,"drawModels"),ENGINE+"ParticleBuffers","bindModelDrawInputs"));
        var compute=method(read(ENGINE+"ParticleRuntime$FrameCandidate"),"input");
        assertTrue(calls(compute,SCENE+"ParticleRenderer","beginFrame"));
        assertTrue(calls(compute,"com/iridium126/createmanaindustry/client/packages/render/PackageRuntime","prepare"));
        for(var owner:java.util.Map.of(SCENE+"ParticleRenderer","beginFrame",
                "com/iridium126/createmanaindustry/client/packages/render/PackageRuntime","prepare").entrySet()) {
            boolean cleared=false;
            for(var insn:method(read(owner.getKey()),owner.getValue()).instructions)
                if(insn instanceof FieldInsnNode field&&field.name.startsWith("hook")&&field.getOpcode()==org.objectweb.asm.Opcodes.PUTFIELD) {
                    var value=insn.getPrevious();while(value!=null&&value.getOpcode()<0)value=value.getPrevious();
                    if(value!=null&&value.getOpcode()==org.objectweb.asm.Opcodes.ICONST_0)cleared=true;
                }
            assertTrue(cleared,"Previous arbitration survived an aborted draw: "+owner);
        }
        assertFalse(draws.methods.stream().anyMatch(m->m.name.equals("drawHexPatterns")),"Legacy pool Hex renderer returned");
    }
    @Test void aPublicationCanOnlyFollowPreflightAndAllResourceCommits() throws IOException {
        String coordinator="com/iridium126/createmanaindustry/client/gpu/frame/GpuFrameCoordinator";
        var scene=read(SCENE+"ClientGpuScene");var compute=method(scene,"computeFrameInternal");
        assertTrue(calls(compute,coordinator,"begin"));assertTrue(calls(compute,coordinator,"simulate"));
        assertTrue(calls(compute,SCENE+"ClientGpuScene","finishComputedFrame"));
        compute=method(scene,"finishComputedFrame");
        var phases=new ArrayList<String>();int validation=-1,commit=-1,publish=-1,consume=-1;
        for(int i=0;i<compute.instructions.size();i++)if(compute.instructions.get(i) instanceof MethodInsnNode call){
            if(call.owner.equals(coordinator)&&!call.name.equals("abort"))phases.add(call.name);
            if(call.owner.equals(SCENE+"ScenePublicationPolicy")&&call.name.equals("validate"))validation=i;
            if(call.owner.equals(ENGINE+"ParticleRuntime$FrameCandidate")&&call.name.equals("commit"))commit=i;
            if(call.owner.equals(coordinator)&&call.name.equals("publish"))publish=i;
            if(call.owner.equals(ENGINE+"ParticleRuntime$FrameCandidate")&&call.name.equals("consumeInputs"))consume=i;
        }
        assertEquals(java.util.List.of("generate","cullSort","publish"),phases);
        assertTrue(validation>=0&&commit>validation&&publish>commit&&consume>publish);
        var candidate=read(ENGINE+"ParticleRuntime$FrameCandidate");
        assertTrue(calls(method(candidate,"preparePublication"),ENGINE+"ParticleBuffers","copySnapshot"));
        assertFalse(calls(method(candidate,"preparePublication"),ENGINE+"ParticleBuffers","swap"));
        int swap=-1,population=-1,storm=-1;
        var promotion=method(candidate,"commit");
        for(int i=0;i<promotion.instructions.size();i++)if(promotion.instructions.get(i) instanceof MethodInsnNode call){
            if(call.owner.equals(ENGINE+"ParticleBuffers")&&call.name.equals("swap"))swap=i;
            if(call.owner.equals(ENGINE+"ParticleBuffers")&&call.name.equals("commitPopulation"))population=i;
            if(call.owner.endsWith("/AllayStormRuntime")&&call.name.equals("commitWaves"))storm=i;
        }
        assertTrue(swap>=0&&population>swap&&storm>population);
        assertFalse(calls(promotion,"com/iridium126/createmanaindustry/client/particles/interaction/ModelInteractionRuntime","commitInputs"));
        assertTrue(calls(method(candidate,"consumeInputs"),"com/iridium126/createmanaindustry/client/particles/interaction/ModelInteractionRuntime","commitInputs"));
        assertTrue(calls(method(scene,"currentFrameReady"),SCENE+"ClientGpuScene","preparedFrameReady"));assertTrue(calls(method(scene,"preparedFrameReady"),coordinator,"publication"));
        for(String entry:new String[]{"computeFrameInternal","prepareCurrentFrame","close"})
            assertTrue(calls(method(scene,entry),coordinator,"abort"),entry);
    }
    @Test void lateSharedFateHeaderIsUploadedBeforeItsFirstGpuDispatch() throws IOException {
        var generate=method(read("com/iridium126/createmanaindustry/client/greattrick/sharedfate/SharedFateGpu"),"generate");
        int allocation=-1,upload=-1,dispatch=-1;
        for(int i=0;i<generate.instructions.size();i++) {
            if(!(generate.instructions.get(i) instanceof MethodInsnNode call))continue;
            if(call.owner.equals(ENGINE+"ParticleAppendTarget")&&call.name.equals("ensureEmitter"))allocation=i;
            if(call.owner.equals(ENGINE+"ParticleAppendTarget")&&call.name.equals("flushHeaders"))upload=i;
            if((call.owner.equals("org/lwjgl/opengl/GL43")&&call.name.equals("glDispatchCompute"))||(call.owner.equals("com/iridium126/createmanaindustry/client/gpu/buffer/GpuReplayCommands")&&call.name.equals("dispatchCompute"))){dispatch=i;break;}
        }
        assertTrue(allocation>=0&&upload>allocation&&dispatch>upload,
                "Shared Fate allocates after the ordinary header upload; its first frame must upload the new header before dispatch");
        assertTrue(calls(method(read(ENGINE+"ParticleRuntime"),"flushHeaders"),ENGINE+"ParticleBuffers","uploadDirtyEmitters"));
        var output=method(read(ENGINE+"ParticleRuntime"),"bind");
        assertTrue(calls(output,ENGINE+"ParticleBuffers","bindCounter"));
        assertTrue(calls(output,ENGINE+"ParticleBuffers","bindParticleWrite"));
    }
    @Test void sharedFateRestoresPhaseInputsBeforePublishingItsDrawWork() throws IOException {
        var candidate=read(ENGINE+"ParticleRuntime$FrameCandidate");
        assertTrue(calls(method(candidate,"generate"),"com/iridium126/createmanaindustry/client/greattrick/sharedfate/SharedFateGpu","generate"));
        var cull=method(candidate,"cullSort");int restore=-1,publication=-1;
        for(int i=0;i<cull.instructions.size();i++)if(cull.instructions.get(i) instanceof MethodInsnNode call){
            if(call.owner.equals(ENGINE+"ParticleBuffers")&&call.name.equals("bindDispatchInputs"))restore=i;
            if(call.owner.equals(ENGINE+"ParticleDispatch")&&call.name.equals("prepareModelPublication")){publication=i;break;}
        }
        assertTrue(restore>=0&&publication>restore,"Cull publication must restore every binding after generators");
        var binding=method(read(ENGINE+"ParticleBuffers"),"bindDispatchInputs");
        for(String input:new String[]{"bindDispatch","bindIndirect","bindCounter","bindPrevCounter"})
            assertTrue(calls(binding,ENGINE+"ParticleBuffers",input),"Phase publication omitted "+input);
    }
}
