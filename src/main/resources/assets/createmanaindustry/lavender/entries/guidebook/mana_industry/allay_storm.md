```json
{
  "title": "Allay Burner and Storm",
  "icon": "createmanaindustry:allay_burner",
  "ordinal": 11,
  "associated_items": ["createmanaindustry:empty_allay_burner", "createmanaindustry:allay_burner"],
  "category": "createmanaindustry:mana_industry"
}
```

Use an empty Allay Burner on a vanilla allay or a GPU storm member to catch it. A placed burner uses the GPU allay model when the particle engine is ready. The cage remains usable with the regular model when the engine is disabled.

;;;;;

<|page-title@lavender:book_components|title=Summoning and Dispersal|>

Run `/cmi particle allaystorm` or give it a count of **1024** to summon a storm. Only one storm can run per dimension. Other counts start ordinary storms.

The ritual takes up to 1024 allays from loaded chunks in the dimension, starting with the closest. Vanilla allays, occupied burners and Create-Biotech carriers each have their own server setting and are enabled by default. Converted burners keep their records and stored fluid. Courier packages stay behind.

Any places left in the initial group are filled simultaneously at the storm's growth ring. After the storm reaches its population limit, it disperses when fewer than one in a thousand of its members remain alive. Survivors return as vanilla allays.
