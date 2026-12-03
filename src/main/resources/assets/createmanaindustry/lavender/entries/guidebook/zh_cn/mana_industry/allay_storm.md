```json
{
  "title": "悦灵燃烧室与悦灵风暴",
  "icon": "createmanaindustry:allay_burner",
  "ordinal": 11,
  "associated_items": ["createmanaindustry:empty_allay_burner", "createmanaindustry:allay_burner"],
  "category": "createmanaindustry:mana_industry"
}
```

手持空悦灵燃烧室右击原版悦灵或风暴里的 GPU 悦灵，即可捕获。粒子引擎可用时，放置后的燃烧室会用 GPU 绘制笼内悦灵。关闭粒子引擎后，燃烧室用常规模型显示。

;;;;;

<|page-title@lavender:book_components|title=召唤与消散|>

执行 `/cmi particle allaystorm` 或显式指定 **1024**，即可召唤风暴。同一维度只能有一场风暴。指定其他数量时会按普通方式生成。

仪式在当前维度的已加载区块中由近及远转化最多 1024 只悦灵。原版悦灵、燃烧室里的悦灵和 Create-Biotech 的物流悦灵可在服务端分别开关，默认全部开启。被腾空的燃烧室保留唱片和储液，物流包裹留在原处。

首批剩余名额在风暴成长环同时补齐。风暴达到成员上限后，存活成员不足千分之一时消散，幸存者恢复为原版悦灵。
