```json
{
  "title": "Great Tricks",
  "icon": "trickster:mirror_of_evaluation",
  "ordinal": 9,
  "fabric:load_conditions": {
    "condition": "fabric:all_mods_loaded",
    "values": [
      "hexcasting",
      "trickster"
    ]
  }
}
```

Unlike ordinary tricks, Great Tricks use a hexagonal lattice with blue strokes. Hold a
[Mirror of Evaluation](*trickster:items/writing_casting/mirror_of_evaluation) in the main hand and a Hex
Casting staff in the offhand, then open the mirror to enter the Great Trick editor.


They pay in [Anima](*createmanaindustry:mana_industry/anima) and require a player caster. This entry covers
Ectoplasmic Inversion, Shared Fate, Tincture Shaping and Partition.

;;;;;

#<feyflower:page-title title="Drawing and Storing" />

Distant dots may be connected directly, and any intervening dots are connected in sequence. An edge cannot
be used twice, and retracing the most recently drawn line erases it. The edges identify a trick, rather than
the starting point or direction.


Great Tricks and ordinary tricks can occupy the same spell tree, and the Great Trick editor preserves
ordinary nodes for display and execution; return to the ordinary editor before redrawing their patterns.
Removing the offhand staff and reopening the mirror returns to ordinary trick drawing. A saved Great Trick
does not require the two items to remain held.

;;;;;

#<createmanaindustry:great-trick id="createmanaindustry:ectoplasmic_inversion" />

;;;;;

Returns the state after the toggle: {#33ab89}True{} when enabled, {#aa3355}False{} when disabled.


Within one casting chain, cast once to enable inversion, then cast again to disable it. Disabling also pays
soul; an insufficient balance leaves the switch unchanged.

;;;;;

#<feyflower:page-title title="Note: Reach and Cost" />

Hex Casting's ordinary spatial ambit becomes its exterior, including sentinel extensions, and Trickster's
own close-range reading, writing, channel and mana-converter checks are inverted as well. Tricks that had no
distance limit gain none; world bounds, loaded chunks and editing permissions still apply.


Operations that normally spend media instead spend mana, and those spending mana instead spend media, at
**double** the equivalent. Equivalence compares only the server's content per bucket: by default a bucket of
Liquid Media represents 40 amethyst-dust equivalents and a bucket of Liquid Mana holds 2,048G, so 1 dust
becomes 102.4G and 1,024G becomes 40 dust equivalents. Anima itself is not exchanged.

;;;;;

#<feyflower:page-title title="Note: True Names and Chains" />

While inversion is active, true-name scans from any player or casting environment skip the caster's true
name, including playerless circles and scans from another dimension. Other unprotected true names can still
cause a mishap, and skipping the caster's name does not exempt a whole List.


Inversion follows sub-calls and long-running continuations of the same chain; independent casts neither
exchange costs nor invert reach. The exemption ends when every branch finishes, is cancelled, or the caster
disconnects, unless another inverted chain belonging to the same player remains.

;;;;;

#<createmanaindustry:great-trick id="createmanaindustry:shared_fate" />

;;;;;

Takes one Entity fragment and returns its input.


It binds the caster's fate to the target: whenever the caster suffers a Hex Casting mishap, the target
suffers that same mishap, using the target's own health, items and other attributes. One that halves the
caster's health also halves the target's current health.

;;;;;

#<feyflower:page-title title="Note: Binding and Following" />

The target must exist in the caster's dimension and lie inside their current spatial ambit, including
sentinel extensions and this chain's Ectoplasmic Inversion; a true-name distance exemption does not apply
here. The caster cannot bind themselves, bind the same entity twice across their active chains, or close a
directed cycle, and a failed binding spends no Anima. Entities without life may be bound; attributes they
lack are unaffected.


A caster may bind several entities, and pale blue threads mark the bindings for observers in the same
dimension. A binding ends with its casting chain, or when the target leaves the ambit, dies, is removed or
changes dimension; a broken binding does not return when the target comes back. Running Shared Fate alone
from an evaluation mirror ends its chain as soon as it returns, so keep that spell delayed or running to
maintain the thread.

;;;;;

#<feyflower:page-title title="Note: One Direction" />

Fate travels from caster to target. If A binds B and B binds C, A's mishap reaches B and C; B's mishap
reaches C and never travels back to A, so B cannot bind A.


An entity receives each original mishap once, even when several paths reach it, and the last mishap can
still travel onward if it kills the caster. Recipients use their own casting state; inversion is not passed
along the thread.

;;;;;

#<createmanaindustry:great-trick id="createmanaindustry:tincture_shaping" />

;;;;;

Takes an Entity fragment and a [Potion fragment](*createmanaindustry:mana_industry/potion_fragments), in that
order, and returns its input.


It applies a fresh copy of the complete stored effect to a living creature. The caster may target
themselves.

;;;;;

#<feyflower:page-title title="Note: Reach and Merging" />

The target must resolve in the current dimension and be in an entity-ticking chunk. Hex Casting's entity
ambit applies, including sentinel extensions and this chain's Ectoplasmic Inversion, and a configured player
true-name exemption lets an exempt target be reached beyond ordinary spatial limits.


Existing effects merge by Minecraft's ordinary level, duration and display rules, while entity immunity and
mod effect events remain effective. A change to hidden fallback effects also counts as success. Instant
effects are added as a stored status instance, as with /effect, and may act repeatedly on effect ticks.

;;;;;

#<feyflower:page-title title="Note: Paying in Soul" />

Insufficient Anima prevents application. Immunity, blocked application or an unchanged complete effect
causes a blunder without payment, while a successful application can draw from several batteries.


The cost is unchanged by Ectoplasmic Inversion's exchanged and doubled media and mana costs.

;;;;;

#<createmanaindustry:great-trick id="createmanaindustry:partition" />

;;;;;

Takes two Vectors and returns {#33ab89}True{} or {#aa3355}False{}. Both vectors are rounded down to block
positions; the two blocks become opposite corners of an inclusive cuboid.


Invalid arguments, coordinates, range, boundaries or balance return {#aa3355}False{} without spending Anima
or replacing the old domain.

;;;;;

#<feyflower:page-title title="Note: Inside and Outside" />

The cuboid's six outer faces separate space. Casting between its inside and outside requires infinite
distance, which ordinary finite ambits and sentinel extensions cannot cross. Two points both outside retain
their ordinary distance, even if the line between them passes through the cuboid, and nested partitions each
contribute their own distinction.


Player true-name exemptions still apply, and Ectoplasmic Inversion still complements the resulting ambit.
Distance-priced tricks fail across a partition before spending anything, and exchanging resources cannot pay
an infinite cost.

;;;;;

#<feyflower:page-title title="Note: Drawing a Boundary" />

Each enclosed block costs 1 Anima, so a 3 × 3 × 3 volume costs 27 Anima. Both endpoint block centres must
lie in this chain's spatial ambit. Boundaries belonging to different chains may nest strictly but cannot
intersect or even touch.


Each chain holds one partition. A replacement pays its full new volume and takes effect immediately, with
the old boundary ignored during validation. Moving away or unloading its chunks does not end a partition.

;;;;;

#<feyflower:page-title title="Note: An Unseen Wall" />

Ordinary entities, projectiles and vehicles collide with its faces like block surfaces, and same-dimension
teleports cannot cross a partition, though outside-to-outside teleports remain possible. Spectators,
no-physics entities and interdimensional travel retain their usual behaviour.


An entity cut by a newly created boundary may clear it before becoming constrained by its current side.
Create contraptions, including trains, pass through with their passengers by default, though spell range and
costs are still checked.

;;;;;

#<feyflower:page-title title="Note: Holding the Domain" />

Pale blue edges and translucent particle membranes mark the boundary for nearby observers. It ends with its
casting chain, cancellation, or its caster's death or logout.


Running this trick alone in a mirror ends its domain as soon as execution finishes, so keep the chain
running or delayed, or retain it in a staff session. Saved long spells restore their partition without
charging again, and a conflicting saved partition is dropped while the rest of the spell continues.
