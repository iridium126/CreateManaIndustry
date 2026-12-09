```json
{
  "title": "The Hexcasting Bridge",
  "icon": "trickster:amethyst_knot",
  "ordinal": 20,
  "fabric:load_conditions": {
    "condition": "fabric:all_mods_loaded",
    "values": [
      "hexcasting",
      "trickster"
    ]
  }
}
```

Hex Casting represents information as **iotas**; the Great Language uses **fragments**. When read, Numbers,
Vectors, Booleans and Entities convert directly to their corresponding fragments, while Lists and other iotas
are carried by an **Iota Fragment**.


Converted directly, both Hex Casting null and garbage become Void; values inside a wrapped list remain
intact. The two systems' empty values are not identical.

;;;;;

#<trickster:trick id="createmanaindustry:read_iota" />

;;;;;

Reads an iota from an item in the given Slot and returns its corresponding fragment; omitting the Slot
selects the other hand. The reading range is **16 blocks**, and an item without a readable iota causes a
blunder.


Lists remain whole in a single **Iota Fragment**, using Hex Casting's display and ready to pass directly to
**Eval Iota**. Nested lists and data are preserved, but Great Language list operations cannot manipulate the
wrapped list directly.

;;;;;

#<trickster:trick id="createmanaindustry:eval_iota" />

;;;;;

Accepts an **Iota Fragment** containing an executable iota or Hex list; the remaining inputs become the
initial Hex Casting stack. It runs through **Hermes' Gambit**, following its list evaluation and Halt
boundary rules: only the outermost list supplies instructions, nested lists are not automatically unpacked,
and an empty list executes none.


On success it returns the top of that stack, or the empty value corresponding to null if the stack is
empty; a failed execution returns Void. Hex Casting's media supply pays the cost.

;;;;;

#<feyflower:page-title title="Media in Constructs" />

A Spell Construct can hold a separate media reserve for this execution. The reserve and the central Knot
supply different resources, and all four cores of a Modular Spell Construct share one reserve.


Insert media items eligible for battery construction, such as Amethyst Dust, Amethyst Shards or Charged
Amethyst; hoppers can supply them automatically. An ordinary Media Battery cannot be emptied into the
reserve, which provides neither a player's inventory nor an offhand item. It is saved with the construct, and
inserting a Media Cube makes it unlimited.

;;;;;

#<feyflower:page-title title="The Casting Environment" />

Player casting uses the player's media items and permits overcasting when the ordinary conditions are met;
no staff needs to be held. Construct casting uses the internal media reserve, with a 32-block ambit centred
on the construct.


Calls between the two systems share one execution budget, and cross-language nesting defaults to a limit of
32, adjustable by the server.

;;;;;

#<feyflower:page-title title="Sources and Recovery" />

Spell circles and Spell Constructs cast a Trick Iota at the current Slate or Construct, and tricks requiring
a player still require one. A playerless block source may keep at most five spells running; unloading or
restarting dissipates them, and a waiting spell can be cancelled from the spell slot.


A circle bound to a caster remembers the Slate's position, facing and world when it was called, so the
caster may be in another dimension while the original Slate still casts. Offline players or unloaded source
chunks pause the saved spell until the same source is available again; removing or replacing the source
terminates it.
