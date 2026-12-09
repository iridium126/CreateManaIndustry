```json
{
  "title": "工业戏法",
  "icon": "trickster:amethyst_knot",
  "ordinal": 7
}
```

本节的戏法把魔力用于驱动机械。它们只需戏法学与机械动力，不需要咒法学。咒法学互通所用的[读取与运行戏法](*createmanaindustry:mana_industry/hexcasting_bridge)另列于后。

;;;;;

#<trickster:trick id="createmanaindustry:temporary_kinetic_stress" cost="0.008G × 转速绝对值 × 刻数" />

;;;;;

为给定位置的动力方块临时提供转速与应力来源，返回目标向量。


输入依次为**目标位置、转速、持续刻数**。负转速使方向反转；持续时间向下取整，且须大于零。零转速不能使用。

;;;;;

#<feyflower:page-title title="持续时间与耗费" />

耗费与转速绝对值、持续刻数成正比；转速 32、持续 20 刻即消耗 5.12G。服务器可调整换算比例与费用倍率。


目标必须是已加载的动力方块。时间结束后，临时来源撤去，目标重新按原有动力连接运转。目标区块卸载时暂停提供，持续时间继续流逝；把目标装配进移动结构会结束效果。
