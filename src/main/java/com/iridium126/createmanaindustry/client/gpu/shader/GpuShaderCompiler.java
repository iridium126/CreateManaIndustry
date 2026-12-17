package com.iridium126.createmanaindustry.client.gpu.shader;

import com.iridium126.createmanaindustry.client.gpu.GpuCapabilities;
import org.lwjgl.opengl.ARBParallelShaderCompile;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL43;

/** Compiles owned programs without depending on a particle engine or a business module. */
public final class GpuShaderCompiler {
    private GpuShaderCompiler() {}
    private static final java.util.Map<Integer,String> COMPUTE_SOURCES=new java.util.HashMap<>();
    private static final java.util.Map<Integer,int[]> STORAGE_LAYOUTS=new java.util.HashMap<>();
    public static String computeSource(int program){return COMPUTE_SOURCES.get(program);}
    public static int[] storageLayout(int program){return STORAGE_LAYOUTS.get(program);}
    public static int storageBinding(int program,int logical){
        int[] layout=storageLayout(program);
        if(layout!=null)for(int slot=0;slot<layout.length;slot++)if(layout[slot]==logical)return slot;
        return logical;
    }
    public static void forget(int program){COMPUTE_SOURCES.remove(program);STORAGE_LAYOUTS.remove(program);}

    private static GpuStorageLayout compactLayout(){
        int limit=GpuCapabilities.current().storageBindings();
        return limit>0&&limit<32?new GpuStorageLayout(limit):null;
    }

    private static void install(int program,String label,GpuStorageLayout layout,String computeSource){
        int[] mapping=layout==null?null:layout.install(program,label);
        if(mapping!=null)STORAGE_LAYOUTS.put(program,mapping);
        if(computeSource!=null)COMPUTE_SOURCES.put(program,mapping==null?computeSource:layout.replay(computeSource,mapping));
    }


    public static final class Compilation implements AutoCloseable {
        private final String label;
        private final String[] sources;
        private final GpuStorageLayout storage;
        private final int[] types, shaders;
        private final boolean parallel;
        private int index, program;
        private boolean submitted, linked, complete, closed;

        private Compilation(String label, String[] sources, int[] types) {
            this.label = label;
            this.sources = sources;
            storage=compactLayout();
            this.types = types;
            this.shaders = new int[sources.length];
            parallel = GL.getCapabilities().GL_ARB_parallel_shader_compile;
        }
        public boolean poll() { return advance(false); }

        /** Finish the same in-flight job if its first consumer arrives before the next poll. */
        public int finish() {
            while (!advance(true)) { /* blocking status queries advance one stage */ }
            return take();
        }

        private boolean advance(boolean wait) {
            if (closed) throw new IllegalStateException("Shader compilation is closed: " + label);
            if (complete) return true;
            if (index < shaders.length) {
                if (!submitted) {
                    int shader = GL20.glCreateShader(types[index]);
                    if (shader == 0) throw new IllegalStateException(label + ": cannot allocate shader");
                    shaders[index] = shader;
                    GL20.glShaderSource(shader, storage==null?sources[index]:storage.stage(sources[index]));
                    GL20.glCompileShader(shader);
                    submitted = true;
                    return false;
                }
                if (!wait && parallel && GL20.glGetShaderi(shaders[index], ARBParallelShaderCompile.GL_COMPLETION_STATUS_ARB) == 0) return false;
                if (GL20.glGetShaderi(shaders[index], GL20.GL_COMPILE_STATUS) == 0)
                    throw new IllegalStateException(label + ": " + GL20.glGetShaderInfoLog(shaders[index]));
                index++;
                submitted = false;
                return false;
            }
            if (!linked) {
                program = GL20.glCreateProgram();
                if (program == 0) throw new IllegalStateException(label + ": cannot allocate program");
                for (int shader : shaders) GL20.glAttachShader(program, shader);
                GL20.glLinkProgram(program);
                linked = true;
                return false;
            }
            if (!wait && parallel && GL20.glGetProgrami(program, ARBParallelShaderCompile.GL_COMPLETION_STATUS_ARB) == 0) return false;
            if (GL20.glGetProgrami(program, GL20.GL_LINK_STATUS) == 0)
                throw new IllegalStateException(label + ": " + GL20.glGetProgramInfoLog(program));
            for (int shader : shaders) GL20.glDetachShader(program, shader);
            complete = true;
            return true;
        }
        public int take() {
            if (closed || !complete || program == 0) throw new IllegalStateException("Shader compilation is incomplete: " + label);
            install(program,label,storage,types.length==1&&types[0]==GL43.GL_COMPUTE_SHADER?sources[0]:null);
            int result = program;
            program = 0;
            return result;
        }
        @Override public void close() {
            closed = true;
            if (program != 0) {
                GL20.glDeleteProgram(program);
                program = 0;
            }
            for (int stage = 0; stage < shaders.length; stage++) {
                if (shaders[stage] != 0) {
                    GL20.glDeleteShader(shaders[stage]);
                    shaders[stage] = 0;
                }
            }
        }
    }
    public static Compilation beginCompute(String label, String source) {
        return new Compilation(label, new String[] {source}, new int[] {GL43.GL_COMPUTE_SHADER});
    }
    public static Compilation beginGraphics(String label, String vertex, String fragment) {
        return new Compilation(label, new String[] {vertex, fragment}, new int[] {GL20.GL_VERTEX_SHADER, GL20.GL_FRAGMENT_SHADER});
    }

    public static int compute(String label, String source) {
        var storage=compactLayout();
        int shader = stage(label, GL43.GL_COMPUTE_SHADER, storage==null?source:storage.stage(source));
        try {
            return finish(label,shader,0,storage,source);
        } finally {
            GL20.glDeleteShader(shader);
        }
    }

    public static int graphics(String label, String vertex, String fragment) {
        var storage=compactLayout();
        int vsh = 0, fsh = 0;
        try {
            vsh = stage(label + " vertex", GL20.GL_VERTEX_SHADER, storage==null?vertex:storage.stage(vertex));
            fsh = stage(label + " fragment", GL20.GL_FRAGMENT_SHADER, storage==null?fragment:storage.stage(fragment));
            return finish(label,vsh,fsh,storage,null);
        } finally {
            if (vsh != 0) GL20.glDeleteShader(vsh);
            if (fsh != 0) GL20.glDeleteShader(fsh);
        }
    }

    private static int finish(String label,int first,int second,GpuStorageLayout layout,String computeSource){
        int program=link(label,first,second);
        try{install(program,label,layout,computeSource);return program;}
        catch(RuntimeException|Error failure){GpuPrograms.delete(program);throw failure;}
    }

    private static int stage(String label, int type, String source) {
        int shader = GL20.glCreateShader(type);
        if (shader == 0) throw new IllegalStateException(label + ": cannot allocate shader");
        try {
            GL20.glShaderSource(shader, source);
            GL20.glCompileShader(shader);
            if (GL20.glGetShaderi(shader, GL20.GL_COMPILE_STATUS) == 0)
                throw new IllegalStateException(label + ": " + GL20.glGetShaderInfoLog(shader));
            return shader;
        } catch (RuntimeException | Error failure) {
            GL20.glDeleteShader(shader);
            throw failure;
        }
    }

    private static int link(String label, int first, int second) {
        int program = GL20.glCreateProgram();
        try {
            if (program == 0) throw new IllegalStateException(label + ": cannot allocate program");
            GL20.glAttachShader(program, first);
            if (second != 0) GL20.glAttachShader(program, second);
            GL20.glLinkProgram(program);
            if (GL20.glGetProgrami(program, GL20.GL_LINK_STATUS) == 0)
                throw new IllegalStateException(label + ": " + GL20.glGetProgramInfoLog(program));
            GL20.glDetachShader(program, first);
            if (second != 0) GL20.glDetachShader(program, second);
            return program;
        } catch (RuntimeException | Error failure) {
            if (program != 0) com.iridium126.createmanaindustry.client.gpu.shader.GpuPrograms.delete(program);
            throw failure;
        }
    }
}
