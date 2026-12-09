```json
{
  "title": "Kinetics Spell Core",
  "icon": "createmanaindustry:kinetics_spell_core",
  "ordinal": 4,
  "associated_items": [
    "createmanaindustry:kinetics_spell_core"
  ],
  "fabric:load_conditions": {
    "condition": "fabric:all_mods_loaded",
    "values": [
      "trickster",
      "bits_n_bobs"
    ]
  }
}
```

The Kinetics Spell Core is a [Spell Core](*trickster:items/infrastructure/spell_core) driven by a
**Bits 'n' Bobs cogwheel chain**. Inscribe the core, fit it into a
[Modular Spell Construct](*trickster:items/infrastructure/modular_spell_construct), and connect the construct
to the chain.


A chain controller is only found within 8 blocks of the core. Without a connected, rotating chain, this core
does not execute its spell.

;;;;;

#<feyflower:page-title title="Budget and Load" />

A chain speed of 32 gives the ordinary execution budget, and doubling that speed doubles the budget. This
changes the number of circles that may execute per Tick, rather than the mana a spell requires. Each of the
four cores runs its own spell and draws from the construct's central Knot.


Each core adds **4 × absolute speed SU** to the load of its chain controller. Only cores fitted in a Modular
Spell Construct on that chain count, and several add their loads together, so provide enough stress capacity
for the whole chain.
