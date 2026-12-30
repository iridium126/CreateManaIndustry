package com.iridium126.createmanaindustry.client.render.shaderpack;

/** One declared shader-pack option key with its type, shipped fallback and owning capability. */
public record PackOptionBinding(String key, Kind kind, String fallback, String meaning, ShaderPackFamily family) {
    public enum Kind { BOOLEAN, NUMBER }

    public boolean fallbackBoolean() { return Boolean.parseBoolean(fallback); }
    public double fallbackNumber() { return Double.parseDouble(fallback); }
}
