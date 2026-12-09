```json
{
  "title": "动力注魔台",
  "icon": "createmanaindustry:kinetic_mana_generator",
  "ordinal": 3,
  "associated_items": [
    "createmanaindustry:kinetic_mana_generator"
  ]
}
```

动力注魔台将旋转动力用于补充[晶结](*trickster:items/mana/knots)。把[充能阵列](*trickster:items/mana/charging_array)、[法术组构台](*trickster:items/infrastructure/spell_construct)或[模块式法术组构台](*trickster:items/infrastructure/modular_spell_construct)放在它输出面紧邻的一格，放入晶结并接通动力。传动轴位于输出面的另一侧。

;;;;;

#<feyflower:page-title title="应力与充能" />

滚动控件设定每单位转速的应力需求，范围为 **4 至 256**，默认为 4。


默认设定下，每刻获得的魔力为：

**应力设定 × 转速绝对值 × 0.001 G**

例如，应力设定为 4、转速为 256 时，每刻供给 1.024G。服务器可调整换算比例。

;;;;;

#<feyflower:page-title title="留出容器" />

充能阵列中的魔力按其持有的晶结数量平分，空阵列则无法充能。两种法术组构台都只通过中央晶结接收魔力。只有能够接收常规魔力的晶结会受益；已满、无限或存有其他类型魔力的晶结无法继续储存。没有转动，或网络过应力时，充能停止。


动力臂可以把这三者设为取料点或送料点。阵列开放全部晶结槽；组构台只开放中央晶结，不搬运法术核心。
