```json
{
  "title": "Industrial Ploys",
  "icon": "trickster:amethyst_knot",
  "ordinal": 7
}
```

These ploys put mana to work in kinetic machinery. They require Trickster and Create, without requiring Hex Casting. The [reading and execution tricks](*createmanaindustry:mana_industry/hexcasting_bridge/iota_bridge) used for the Hexcasting bridge are listed separately.

;;;;;

#<trickster:trick id="createmanaindustry:temporary_kinetic_stress" cost="0.008G × absolute speed × ticks" />

;;;;;

Temporarily provides rotational speed and a stress source to the kinetic block at the given position. Returns the target Vector.

Inputs are **position, speed, duration in Ticks**, in that order. A negative speed reverses rotation. Duration is rounded down and must remain positive; zero speed is invalid.

;;;;;

#<feyflower:page-title title="Duration and Cost" />

The cost scales with absolute speed and duration; a speed of 32 for 20 Ticks costs 5.12 G. The server can adjust the stress conversion rate and cost multiplier.

When the duration expires, the temporary source is removed and ordinary kinetic connections take over again. The target must be a loaded kinetic block.

Unloading the target pauses its temporary stress supply while the duration keeps counting down. Assembly into a moving contraption ends the effect.
