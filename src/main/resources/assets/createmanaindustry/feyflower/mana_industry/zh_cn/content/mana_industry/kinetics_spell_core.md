```json
{
  "title": "动力法术核心",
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

动力法术核心是一种由 **Bits 'n' Bobs 齿轮链**驱动的[法术核心](*trickster:items/infrastructure/spell_core)。先在核心上抄入法术，再把它装入[模块式法术组构台](*trickster:items/infrastructure/modular_spell_construct)的核心槽，并把组构台接入齿轮链。


链的控制端只在核心周围 8 格内被找到。没有接入转动的链时，这枚核心不会执行法术。

;;;;;

#<feyflower:page-title title="额度与负载" />

链速为 32 时，执行额度与普通核心相同；链速加倍，额度也相应加倍。它改变的是每刻可执行的圆数，而不是法术所需的魔力。四枚核心分别执行各自的法术，仍从组构台中央的晶结中取用魔力。


每枚核心会给所在链的控制端增加 **4 SU × 转速绝对值** 的负载。只有装在链上模块式法术组构台里的核心才计入，多枚核心的负载会相加，应为整条链留足应力容量。
