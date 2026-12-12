package com.iridium126.createmanaindustry.infrastructure.config;

/**
 * Which index segment the allay wing geometry is baked into. Read once by
 * {@code AllayModelGeometry}'s static bake, so a change only takes effect
 * after restarting the game.
 */
public enum ModelWingSegments {
    /** Both wings whole in the blended ghost segment (cmd4); the cutout segment carries no wing geometry. */
    GHOST,
    /** The two opaque texel rows (y 22-23) in the cutout segment (cmd2), the translucent tail (y 24-26) in the ghost segment (cmd4). */
    SPLIT,
    /** Both wings whole in the cutout segment (cmd2); the ghost segment holds only the cloak. */
    CUTOUT
}
