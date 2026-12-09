```json
{
  "title": "魔力齿轮",
  "icon": "createmanaindustry:mana_cogwheel",
  "ordinal": 6,
  "associated_items": [
    "createmanaindustry:mana_cogwheel",
    "createmanaindustry:andesite_encased_mana_cogwheel",
    "createmanaindustry:brass_encased_mana_cogwheel"
  ]
}
```

魔力齿轮从雾场中获得转动。用动力雾化器持续供应[液态魔力](*createmanaindustry:mana_industry/liquid_mana)，并让齿轮处在其雾场中，即可得到 **256** 的转速；若供给的是液态媒质雾，转速则为 **−256**，使齿轮反向转动。


齿轮的应力容量为 **8 SU × 转速绝对值**，在上述转速下即 2,048SU。离开有效雾场后，它不再提供转动；而雾化器需要流体与旋转动力共同维持雾场，因此要让齿轮驱动产线，须先为雾化器安排持续的供给。
