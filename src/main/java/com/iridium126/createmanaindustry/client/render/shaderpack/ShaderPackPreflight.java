package com.iridium126.createmanaindustry.client.render.shaderpack;

import java.util.List;

/** Independent offline/UI preflight report for any candidate pack; no rendering state required. */
public final class ShaderPackPreflight {
    public record Sample(String name, ShaderPackInventory inventory, ShaderPackProfile profile) {}

    private ShaderPackPreflight(){}

    public static String report(ShaderPackInventory inventory){
        return report(ShaderPackProfile.resolve(inventory));
    }

    public static String report(ShaderPackProfile profile){
        var out=new StringBuilder();
        out.append("families=").append(profile.families().stream().map(ShaderPackFamily::id).toList()).append('\n');
        out.append("world=").append(profile.capabilities().worldPath())
                .append(" (").append(profile.capabilities().family()).append(")\n");
        for(var line:profile.coverage().lines())out.append(line).append('\n');
        return out.toString();
    }

    /** Batch matrix for accumulating installed packs; failures stay visible per capability. */
    public static String batchMarkdown(List<Sample> samples){
        var out=new StringBuilder("""
                # Shader-pack preflight batch

                Static source preflight only; this does not certify client visuals or compiled pipelines.

                | Sample | Digest | Families | World | Covered | Gaps |
                | --- | --- | --- | --- | --- | --- |
                """);
        for(var sample:samples){
            var profile=sample.profile();
            var entries=profile.coverage().entries();
            long covered=entries.stream().filter(ShaderPackCoverage.Entry::covered).count();
            var gaps=entries.stream().filter(e->!e.covered())
                    .map(e->e.capability()+": "+firstLine(e.detail())).toList();
            out.append('|').append(sample.name().replace("|","\\|"))
                    .append('|').append(shortDigest(sample.inventory().digest()))
                    .append('|').append(profile.families().stream().map(ShaderPackFamily::id).toList())
                    .append('|').append(profile.capabilities().worldPath())
                    .append('|').append(covered).append('/').append(entries.size())
                    .append('|').append(gaps.isEmpty()?"-":String.join("; ",gaps).replace("|","\\|"))
                    .append("|\n");
        }
        return out.toString();
    }

    private static String shortDigest(String digest){
        return digest.length()<=12?digest:digest.substring(0,12);
    }

    private static String firstLine(String text){
        String line=text==null?"":text.lines().findFirst().orElse("");
        return line.length()<=160?line:line.substring(0,157)+"...";
    }
}
