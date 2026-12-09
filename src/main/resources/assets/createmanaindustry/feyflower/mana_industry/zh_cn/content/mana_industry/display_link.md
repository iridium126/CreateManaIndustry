```json
{
  "title": "显示链接器与参数",
  "icon": "create:display_link",
  "ordinal": 5,
  "associated_items": [
    "create:display_link"
  ]
}
```

显示链接器可以把机器读数送进[法术组构台](*trickster:items/infrastructure/spell_construct)，作为法术的参数。


先将组构台选为显示目标，再把链接器放在提供读数的方块上。选择来源内容后，指定要写入的参数位置。普通组构台最多接收八个参数；[模块式法术组构台](*trickster:items/infrastructure/modular_spell_construct)为四枚核心各提供八个，因此还要选对核心。

;;;;;

#<feyflower:page-title title="读到的是文字" />

显示链接器写入的是**字符串片段**。物品数量显示为“32”时，法术收到的也是字符串“32”，而非数片段；需要计算时，应先把文字解析为数。


每个写入位置可包含多行文字。未写入的位置保留原参数；为较后位置补齐的空位则是空类型。


读数更新后，正在运行的法术也会得到新的参数，因此长时法术可以反复读取同一参数，根据库存或其他机器读数行动。
