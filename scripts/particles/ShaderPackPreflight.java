import com.iridium126.createmanaindustry.client.render.shaderpack.ShaderPackInventory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public final class ShaderPackPreflight {
    public static void main(String[] args) throws Exception {
        if (args.length == 0)
            throw new IllegalArgumentException("usage: preflightShaderPack [path...] [--out=<file>]");
        Path report=null;
        var paths=new ArrayList<Path>();
        for (String value : args) {
            if (value.startsWith("--out=")) {
                report=Path.of(value.substring(6));
                continue;
            }
            Path path=Path.of(value);
            if (!Files.exists(path)) throw new IllegalArgumentException("missing shaderpack: " + path);
            if (Files.isDirectory(path)) {
                try (var stream=Files.list(path)) {
                    paths.addAll(stream.filter(Files::isRegularFile)
                            .filter(p->p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".zip"))
                            .sorted().toList());
                }
            } else {
                paths.add(path);
            }
        }
        if (paths.isEmpty()) throw new IllegalArgumentException("no shaderpack files matched: " + List.of(args));
        var samples=new ArrayList<com.iridium126.createmanaindustry.client.render.shaderpack.ShaderPackPreflight.Sample>();
        for (Path path : paths) {
            var inventory = ShaderPackInventory.readPack(path);
            var profile=com.iridium126.createmanaindustry.client.render.shaderpack.ShaderPackProfile.resolve(inventory);
            samples.add(new com.iridium126.createmanaindustry.client.render.shaderpack.ShaderPackPreflight.Sample(
                    path.getFileName().toString(),inventory,profile));
            System.out.println("Shader pack: " + path.getFileName());
            System.out.println("  digest: " + inventory.digest());
            System.out.println("  sources: " + inventory.sources().size() + "; attachments: " + inventory.colorBuffers());
            for (String line : com.iridium126.createmanaindustry.client.render.shaderpack.ShaderPackPreflight.report(profile).split("\\R"))
                if (!line.isEmpty()) System.out.println("  " + line);
        }
        if (report!=null) {
            if (report.getParent()!=null) Files.createDirectories(report.getParent());
            Files.writeString(report,com.iridium126.createmanaindustry.client.render.shaderpack.ShaderPackPreflight.batchMarkdown(samples));
            System.out.println("Batch report: " + report);
        } else if (samples.size()>1) {
            System.out.println();
            System.out.print(com.iridium126.createmanaindustry.client.render.shaderpack.ShaderPackPreflight.batchMarkdown(samples));
        }
    }
}
