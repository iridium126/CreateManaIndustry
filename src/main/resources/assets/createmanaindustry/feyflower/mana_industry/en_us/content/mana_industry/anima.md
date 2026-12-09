```json
{
  "title": "Soul and Anima",
  "icon": "createmanaindustry:liquid_soul_bucket",
  "ordinal": 10,
  "fabric:load_conditions": {
    "condition": "fabric:all_mods_loaded",
    "values": [
      "hexcasting",
      "trickster"
    ]
  },
  "associated_items": [
    "hexcasting:battery",
    "createmanaindustry:liquid_soul_bucket"
  ]
}
```

The soul spent by [Great Tricks](*createmanaindustry:mana_industry/great_tricks) is measured in **Anima**.


A Spout can fill a Hex Casting **Media Battery** with Liquid Soul. A bucket supplies **32 Anima** by default,
and a server may change this amount. Liquid Soul can be condensed from the soul mist produced by a burning
Allay Burner, and condensation requires Coolant.

;;;;;

#<feyflower:page-title title="Capacity and Payment" />

Only a Media Battery accepts Liquid Soul. Its soul capacity follows the battery's own maximum media capacity,
so a partly filled battery has the same soul capacity as a full one. By default, each amethyst-dust
equivalent of capacity allows **0.125 Anima**; a battery rated for 64,000 dust equivalents can therefore also
store 8,000 Anima. Media and soul keep separate balances.


Carry batteries holding Anima in the inventory: casting draws from them in inventory order, using several if
needed, and an insufficient balance causes a blunder without a partial payment. Near capacity a Spout accepts
only the fluid that fits, and Anima cannot currently be recovered through an Item Drain.
