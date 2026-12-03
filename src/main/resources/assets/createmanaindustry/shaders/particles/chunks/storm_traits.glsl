uniform uint uStormTraitsStamp;

vec4 cmiReadStormTraits(uint member, out float flags) {
    flags = 0.;
    uint offset = (262144u + member) * 2u;
    if (uStormTraitsStamp == 0u || member >= 131072u || offset + 1u >= uint(correction.c.length()))
        return vec4(1., 1., 1., 0.);
    vec4 metadata = correction.c[offset + 1u];
    if (floatBitsToUint(metadata.w) != uStormTraitsStamp) return vec4(1., 1., 1., 0.);
    flags = metadata.x;
    return correction.c[offset];
}
