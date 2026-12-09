```json
{
  "title": "灵魂与 Anima",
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

[卓越戏法](*createmanaindustry:mana_industry/great_tricks)以灵魂施放，其代价以 **Anima** 计量。


用注液器把液态灵魂注入咒法学的**媒质之瓶**，即可储存它。每桶默认含 32 Anima，此值可由服务器调整。液态灵魂可由悦灵燃烧室产生的灵魂雾冷凝获得，冷凝时需要冷却液。

;;;;;

#<feyflower:page-title title="容量与取用" />

只有媒质之瓶能接收液态灵魂。它的灵魂容量取决于瓶子自身的最大媒质容量，因此只装了一部分媒质的瓶子，灵魂容量也与装满时相同。默认每份紫水晶粉等价容量对应 **0.125 Anima**；额定可存 64,000 份紫水晶粉等价媒质的瓶子，可再存 8,000 Anima。媒质与灵魂分别记录。


把装有 Anima 的瓶子带在物品栏中：施放时按物品栏顺序取用，必要时由多个瓶子共同支付，余额不足则失策且不作部分支付。接近满容量时，注液器只接纳能容纳的液量；灵魂目前不能通过分液池抽回。
