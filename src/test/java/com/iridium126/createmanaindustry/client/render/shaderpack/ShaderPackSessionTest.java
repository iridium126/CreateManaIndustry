package com.iridium126.createmanaindustry.client.render.shaderpack;

import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class ShaderPackSessionTest {
    @Test void profilingRejectsAnInactiveOrReplacedPipeline()throws Exception{
        var constructor=ShaderPackSession.class.getDeclaredConstructor(java.nio.file.Path.class,ShaderPackInventory.class,boolean.class);
        constructor.setAccessible(true);
        var session=constructor.newInstance(java.nio.file.Path.of("profile-fixture"),ShaderPackInventory.of(Map.of()),true);
        var current=ShaderPackSession.class.getDeclaredField("current");current.setAccessible(true);
        Object previous=current.get(null),pipeline=new Object();
        try{
            current.set(null,session);session.observe(pipeline,1920,1080);
            assertTrue(session.ownsPipeline(pipeline));assertFalse(session.ownsPipeline(null));assertFalse(session.ownsPipeline(new Object()));
            var oldPipeline=new RiftIrisPipeline(){
                public long cmi$riftGeneration(){return session.generation()-1;}
                public NativeSkyView cmi$targetSky(){return null;}
                public String cmi$targetSkyReport(){return "fixture";}
            };
            session.observe(oldPipeline,1920,1080);assertFalse(session.ownsPipeline(oldPipeline),"An old pipeline cannot borrow a new source inventory");
            var replacement=ShaderPackSession.candidate(ShaderPackInventory.of(Map.of()));current.set(null,replacement);
            assertFalse(session.ownsPipeline(pipeline),"A source inventory from the old session must not label a new profile");
            replacement.observe(pipeline,1920,1080);assertFalse(replacement.ownsPipeline(pipeline),"Rootless candidates are not loaded packs");
        }finally{current.set(null,previous);}
    }
    @Test void sameSourcesNewLoadAndTargetChangesInvalidateGeneration(){
        var inv=ShaderPackInventory.of(ShaderPackInventoryTest.rawLayerSources());var a=ShaderPackSession.candidate(inv);var b=ShaderPackSession.candidate(inv);
        assertNotEquals(a.generation(),b.generation());long revision=a.revision();Object pipeline=new Object();
        a.observe(pipeline,100,100);assertNotEquals(revision,a.revision());revision=a.revision();a.observe(pipeline,100,100);assertEquals(revision,a.revision());
        a.observe(pipeline,200,100);assertNotEquals(revision,a.revision());
    }
    @Test void normalDlssTargetSwitchDoesNotChangeCapturePipelineIdentity() {
        var inventory = ShaderPackInventory.of(ShaderPackInventoryTest.rawLayerSources());
        var session = ShaderPackSession.candidate(inventory);
        Object pipeline = new Object();
        session.observe(pipeline, 2560, 1600);
        long pipelineRevision = session.pipelineRevision();
        long targetRevision = session.revision();
        session.observe(pipeline, 1707, 1067);
        assertNotEquals(targetRevision, session.revision());
        assertEquals(pipelineRevision, session.pipelineRevision());
        session.observe(pipeline, 2560, 1600);
        assertEquals(pipelineRevision, session.pipelineRevision());
        session.observe(new Object(), 2560, 1600);
        assertNotEquals(pipelineRevision, session.pipelineRevision());
        assertNotEquals(session.pipelineRevision(), ShaderPackSession.candidate(inventory).pipelineRevision());
    }
    @Test void sessionInitializationDoesNotRequireIrisClasses()throws Exception{
        ClassLoader parent=getClass().getClassLoader();String sessionName=ShaderPackSession.class.getName();
        var isolated=new ClassLoader(parent){
            @Override protected Class<?> loadClass(String name,boolean resolve)throws ClassNotFoundException{
                if(name.startsWith("net.irisshaders."))throw new ClassNotFoundException("Iris intentionally absent");
                if(name.equals(sessionName)){synchronized(getClassLoadingLock(name)){Class<?> type=findLoadedClass(name);if(type==null)try(var in=parent.getResourceAsStream(name.replace('.','/')+".class")){byte[] bytes=java.util.Objects.requireNonNull(in).readAllBytes();type=defineClass(name,bytes,0,bytes.length);}catch(java.io.IOException e){throw new ClassNotFoundException(name,e);}if(resolve)resolveClass(type);return type;}}
                return super.loadClass(name,resolve);
            }
        };
        assertNotNull(Class.forName(sessionName,true,isolated));
    }
}
