```json
{
  "title": "Kinetic Mana Generator",
  "icon": "createmanaindustry:kinetic_mana_generator",
  "ordinal": 3,
  "associated_items": [
    "createmanaindustry:kinetic_mana_generator"
  ]
}
```

The Kinetic Mana Generator uses rotation to refill [Knots](*trickster:items/mana/knots). Place a
[Charging Array](*trickster:items/mana/charging_array),
[Spell Construct](*trickster:items/infrastructure/spell_construct), or
[Modular Spell Construct](*trickster:items/infrastructure/modular_spell_construct) immediately against its
output face, insert a Knot, and connect rotational power. Its shaft connection is on the opposite face.

;;;;;

#<feyflower:page-title title="Stress and Charging" />

The scroll control sets the stress demand per unit of rotational speed, from **4 to 256**, with a default of 4.


With default settings, the mana supplied each Tick is:

**stress setting × absolute speed × 0.001 G**

At a setting of 4 and a speed of 256, the generator supplies 1.024 G per Tick. A server may adjust the
conversion rate.

;;;;;

#<feyflower:page-title title="Receiving the Mana" />

A Charging Array divides the supply by the number of Knots it holds, and an empty Array charges nothing.
Both types of Spell Construct receive mana through their central Knot. Only a Knot able to accept traditional
mana benefits; one that is full, infinite, or holding another mana type cannot store more. Charging stops
without rotation, and while the network is overstressed.


Mechanical Arms can use all three as input or output points. Arrays expose every Knot slot; Constructs
expose only their central Knot, not their Spell Cores.
