# GPU 樱花叶与原版的对齐边界

`/cmi particle emit cherry_leaves` 使用 CMI 的 GPU 预设，并不证明所有由原版生成的樱花粒子被替换。以 `EmitterPresets.CHERRY_LEAVES`、`classic_spawn.glsl`、`basic_motion.glsl`、`update.comp` 和 `textured.vsh/.fsh` 为准。

## 已实现

- 零初速度、15 秒标称寿命、0.3 格／秒² 重力、无拖曳。基底边长 0.15 格；出生在 1 与 2/3 两档尺度间选择，最终 billboard 完整边长为 0.15／0.10 格，不再少一倍。
- 使用世界游戏 tick（步长 0.05 秒），暂停不推进。碰撞写出前检查落地；flutter 路径还检查初期后的水平速度清零，不再只有落地销毁。
- 旋转计算包含“先增加转速再累积转角”的离散修正：`roll = roll0 + (v0 + 0.5*a*(t+0.05))*t`。这对齐累计公式，不证明和原版每帧插值逐位相同。
- CMI sprite 图集中的 12 张叶片使用 OPAQUE、alpha 裁剪、深度写入。叶片不会按寿命渐隐，渲染读取 lightmap。

## 仍不保证等价

| 部分 | 现有差异 |
| --- | --- |
| 碰撞 | 通用 GPU 精灵按位置扫掠本地整格碰撞体素，不是原版粒子有限 AABB 对真实形状的移动；半砖、墙边、未覆盖区域可能提前、延后或不发生接触。 |
| 时间与轨迹 | 固定步消除了旧的随屏幕帧率改变积分步长；flutter 从写入时的年龄与种子 hash 取值，寿终、首次加速和显示插值仍需逐 tick 对照。 |
| 贴图 | GPU 按 seed hash 在 12 个帧间选取，使用 CMI 图集；不继承原版 `MutableSpriteSet` 的整数映射或 Minecraft 翻改樱花粒子的资源包声明。 |
| 亮度与远景 | 空间灯光等级在出生点取样，当前 lightmap 仍随游戏变化；移动后的等级不动态重采。OPAQUE 路径没有原版粒子 fragment 的逐粒子雾混色，距离剔除不等于雾。 |

建议在同一世界单独对照尺寸、碰墙／着地、暂停、跨亮度变化、雾与资源包。图集 alpha 回归或其他 GPU 粒子测试不能代替樱花叶专用轨迹读回和并排实机检查。通用矩阵见 [GPU 粒子与原版视觉对齐](allay-particle-vanilla-alignment.md)。
