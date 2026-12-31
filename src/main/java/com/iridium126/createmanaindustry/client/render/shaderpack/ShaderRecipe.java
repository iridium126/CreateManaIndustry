package com.iridium126.createmanaindustry.client.render.shaderpack;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Shared atomic executor for declarative shader-pack source recipes. */
public final class ShaderRecipe {
    private ShaderRecipe() {}

    public sealed interface Step permits Before, After, Replace, ReplaceLiteral, ReplaceAll, ReplaceAllRegex,
            MainStart, Prefix, MainPrelude, Helper, Wrap, Parameter, AppendAfterFunction, InjectBefore, RequireContains {}

    public record Before(String regex,String text) implements Step {}
    public record After(String regex,String text) implements Step {}
    public record Replace(String regex,String text) implements Step {}
    public record ReplaceLiteral(String expected,String replacement) implements Step {}
    public record ReplaceAll(String expected,String replacement,int expectedCount) implements Step {}
    public record ReplaceAllRegex(String regex,String replacement,int expectedCount) implements Step {}
    public record MainStart(String text,boolean first) implements Step {
        public static MainStart unique(String text){return new MainStart(text,false);}
        public static MainStart first(String text){return new MainStart(text,true);}
    }
    public record Prefix(String text) implements Step {}
    public record MainPrelude(String marker) implements Step {}
    public record Helper(String function) implements Step {}
    public record Wrap(String function,String body) implements Step {}
    public record Parameter(String function,String value) implements Step {}
    public record AppendAfterFunction(String signatureRegex,String text) implements Step {}
    public record InjectBefore(String declaration,String text) implements Step {}
    public record RequireContains(String literal) implements Step {}

    public record FileEdit(String path,List<Step> steps) {
        public FileEdit(String path,Step... steps){this(path,List.of(steps));}
    }

    /** Applies ordered edits on top of one immutable inventory; any failure aborts the whole candidate. */
    public static final class Context {
        private final ShaderPackInventory inventory;
        private final Map<String,String> edits=new LinkedHashMap<>();
        public Context(ShaderPackInventory inventory){this.inventory=inventory;}
        public void apply(FileEdit edit) {
            String path=resolve(edit.path());
            String input=edits.getOrDefault(path,inventory.source(path));
            ShaderPackInventory.require(!input.isEmpty(),"missing "+path);
            String result=input;
            int stepIndex=0;
            for (var step:edit.steps()) {
                try {
                    result=ShaderRecipe.apply(step,result);
                } catch (IllegalArgumentException failure) {
                    throw new IllegalArgumentException(path+" step "+(stepIndex+1)+" ("+step+"): "+failure.getMessage(),failure);
                }
                stepIndex++;
            }
            edits.put(path,result);
        }
        public void apply(String path,Step... steps){apply(new FileEdit(path,List.of(steps)));}
        public Map<String,String> edits(){return edits;}
        public ShaderPackInventory inventory(){return inventory;}
        private String resolve(String path) {
            if(!path.startsWith("?"))return ShaderPackInventory.normalize(path);
            String suffix=path.substring(1);
            String resolved=inventory.uniqueSuffix(suffix);
            ShaderPackInventory.require(resolved!=null,"missing "+suffix);
            return resolved;
        }
    }

    public static String apply(Step step,String source) {
        return switch (step) {
            case Before s -> before(source,s.regex(),expand(s.text()));
            case After s -> after(source,s.regex(),expand(s.text()));
            case Replace s -> replace(source,s.regex(),expand(s.text()));
            case ReplaceLiteral s -> {
                String changed=replaceLiteral(source,s.expected(),expand(s.replacement()));
                ShaderPackInventory.require(changed!=null,"missing or ambiguous literal: "+s.expected());
                yield changed;
            }
            case ReplaceAll s -> replaceAll(source,s.expected(),expand(s.replacement()),s.expectedCount());
            case ReplaceAllRegex s -> replaceAllRegex(source,s.regex(),expand(s.replacement()),s.expectedCount());
            case MainStart s -> s.first()?firstMainStart(source,expand(s.text())):mainStart(source,expand(s.text()));
            case Prefix s -> expand(s.text())+source;
            case MainPrelude s -> mainPrelude(source,s.marker());
            case Helper s -> before(source,"\\b(?:vec[234]|float|bool|void)\\s+"+s.function()+"\\s*\\(",RiftShaderSources.source()+"\n");
            case Wrap s -> wrap(source,s.function(),expand(s.body()));
            case Parameter s -> parameter(source,s.function(),expand(s.value()));
            case AppendAfterFunction s -> appendAfterFunction(source,s.signatureRegex(),expand(s.text()));
            case InjectBefore s -> injectBefore(source,s.declaration(),expand(s.text()));
            case RequireContains s -> {
                ShaderPackInventory.require(source.contains(s.literal()),"missing "+s.literal());
                yield source;
            }
        };
    }

    private static String expand(String text) {
        return text.contains("{{riftSources}}")?text.replace("{{riftSources}}",RiftShaderSources.source()):text;
    }

    static String before(String source,String regex,String text){
        Matcher m=ShaderPackInventory.unique(ShaderPackInventory.code(source),regex);
        return source.substring(0,m.start())+text+source.substring(m.start());
    }
    static String after(String source,String regex,String text){
        Matcher m=ShaderPackInventory.unique(ShaderPackInventory.code(source),regex);
        return source.substring(0,m.end())+"\n"+text+source.substring(m.end());
    }
    static String replace(String source,String regex,String text){
        Matcher m=ShaderPackInventory.unique(ShaderPackInventory.code(source),regex);
        return source.substring(0,m.start())+text+source.substring(m.end());
    }
    static String mainStart(String source,String text){return after(source,"void\\s+main\\s*\\(\\s*\\)\\s*\\{",text);}
    static String firstMainStart(String source,String text){
        Matcher main=Pattern.compile("void\\s+main\\s*\\(\\s*\\)\\s*\\{").matcher(ShaderPackInventory.code(source));
        ShaderPackInventory.require(main.find(),"missing main");
        return source.substring(0,main.end())+"\n"+text+source.substring(main.end());
    }
    static String mainPrelude(String source,String marker) {
        Matcher main=Pattern.compile("\\bvoid\\s+main\\s*\\(\\s*(?:void)?\\s*\\)\\s*\\{").matcher(ShaderPackInventory.code(source));
        ShaderPackInventory.require(main.find(),"missing fragment main");int position=main.start();
        if(main.find())ShaderPackInventory.require(Pattern.compile("#\\s*ifdef\\s+(?:FRAGMENT_SHADER|FSH)\\b").matcher(ShaderPackInventory.code(source.substring(0,position))).find(),"ambiguous main");
        return source.substring(0,position)+RiftShaderSources.source()+"\nconst int "+marker+" = 1;\n"+source.substring(position);
    }
    static String wrap(String source,String name,String body) {
        String code=ShaderPackInventory.code(source);
        var match=ShaderPackInventory.unique(code,"\\b(?:float|bool|vec[234])\\s+"+name+"\\s*\\([^)]*\\)\\s*\\{");
        int open=match.end()-1,end=open,depth=1;
        while(++end<code.length()&&depth>0){char c=code.charAt(end);if(c=='{')depth++;else if(c=='}')depth--;}
        ShaderPackInventory.require(depth==0,"unbalanced cloud function "+name);end--;
        String header=source.substring(match.start(),open+1);
        String stock=header.replaceFirst("\\b"+name+"\\b","cmiStock_"+name);
        return source.substring(0,match.start())+RiftShaderSources.source()+"\n"+stock+source.substring(open+1,end+1)
                +"\n"+header+"\n"+body+"\n}\n"+source.substring(end+1);
    }
    static String parameter(String source,String name,String value){
        String code=ShaderPackInventory.code(source);var m=Pattern.compile("\\b"+name+"\\s*\\(").matcher(code);
        var edits=new ArrayList<int[]>();int definitions=0;
        while(m.find()){
            int close=m.end(),depth=1;while(depth>0&&close<code.length()){char c=code.charAt(close++);if(c=='(')depth++;if(c==')')depth--;}
            ShaderPackInventory.require(depth==0,"unbalanced density call "+name);int next=close;while(next<code.length()&&Character.isWhitespace(code.charAt(next)))next++;
            boolean definition=next<code.length()&&code.charAt(next)=='{';if(definition)definitions++;edits.add(new int[]{close-1,definition?1:0});
        }
        ShaderPackInventory.require(definitions==1&&edits.size()>=2,"density definition/call contract "+name);
        var out=new StringBuilder(source);for(int i=edits.size()-1;i>=0;i--){var e=edits.get(i);out.insert(e[0],","+(e[1]==1?"float ":"")+value);}return out.toString();
    }
    static String appendAfterFunction(String source,String signatureRegex,String text) {
        String code=ShaderPackInventory.code(source);
        Matcher function=ShaderPackInventory.unique(code,signatureRegex);
        int end=function.end(),depth=1;
        while(depth>0&&end<code.length()){char c=code.charAt(end++);if(c=='{')depth++;if(c=='}')depth--;}
        ShaderPackInventory.require(depth==0,"unbalanced function "+signatureRegex);
        return source.substring(0,end)+"\n"+text+source.substring(end);
    }
    static String replaceLiteral(String source,String expected,String replacement) {
        if(source==null)return null;
        int position=ShaderPackInventory.code(source).indexOf(expected);
        if(position<0||source.indexOf(expected,position+expected.length())>=0)return null;
        return source.substring(0,position)+replacement+source.substring(position+expected.length());
    }
    static String replaceAll(String source,String expected,String replacement,int expectedCount) {
        ShaderPackInventory.require(source.split(Pattern.quote(expected),-1).length==expectedCount+1,
                "literal count mismatch: "+expected);
        return source.replace(expected,replacement);
    }
    static String replaceAllRegex(String source,String regex,String replacement,int expectedCount) {
        Matcher matcher=Pattern.compile(regex).matcher(ShaderPackInventory.code(source));
        var edits=new ArrayList<int[]>();
        var texts=new ArrayList<String>();
        while(matcher.find()){
            edits.add(new int[]{matcher.start(),matcher.end()});
            texts.add(expandGroups(replacement,matcher));
        }
        ShaderPackInventory.require(edits.size()==expectedCount,"regex count mismatch: "+regex);
        var out=new StringBuilder(source);
        for(int i=edits.size()-1;i>=0;i--)out.replace(edits.get(i)[0],edits.get(i)[1],texts.get(i));
        return out.toString();
    }
    private static String expandGroups(String template,Matcher matcher) {
        if(!template.contains("$"))return template;
        Matcher reference=Pattern.compile("\\$(\\d+)").matcher(template);
        var out=new StringBuilder();
        while(reference.find()){
            int group=Integer.parseInt(reference.group(1));
            String value=group<=matcher.groupCount()?matcher.group(group):null;
            reference.appendReplacement(out,Matcher.quoteReplacement(value==null?"":value));
        }
        reference.appendTail(out);
        return out.toString();
    }
    static String injectBefore(String source,String declaration,String text) {
        Matcher match=Pattern.compile("\\b"+Pattern.quote(declaration)+"\\s*\\(").matcher(ShaderPackInventory.code(source));
        ShaderPackInventory.require(match.find(),"missing "+declaration+" declaration");
        return source.substring(0,match.start())+text+source.substring(match.start());
    }
}
