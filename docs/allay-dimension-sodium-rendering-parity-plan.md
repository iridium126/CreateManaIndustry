# ALLVR × Sodium 近景渲染

Sodium 是 ALLVR 的唯一近景地形渲染器，但为可选依赖：代码要求 Sodium `0.8.13+`，`AllvrSodiumCompatibilityProbe` 另检查实际 ABI。未安装 Sodium 或版本低于 0.8.13 时与未安装状态一致（无 ALLVR 自研地形回退）；悦灵维度仅在安装受支持版本的 Sodium 时注册（`createmanaindustry:optional_mod` 数据包条件，`modid` 为 `sodium`）。

## 数据与坐标

- ALLVR 客户端 Cube 缓存拥有外围世界数据。适配器向 Sodium 提供 section 构建快照，不构造替代的 vanilla `LevelChunk`，不改变服务端 Cube 所有权。
- 32³ Cube 对应 2×2×2 个 16³ section。`AllvrSodiumCoordinateSpace` 与 `AllvrRenderYWindow` 负责绝对 section、Cube 局部索引和 Sodium 有限窗口间的转换；Voxy 又使用独立的局部键。
- `AllvrSodiumBridge` 与 `AllvrSodiumSectionLifecycle` 维护新增、撤销、替换和重建；`AllvrSodiumSectionSource` 提供区块数据及光照快照。资源重载由 `AllvrSodiumReloadListener` 接入。
- 转换坐标后才使用 Sodium 的 packed key。更新、移除、窗口迁移与资源重载不能消费旧 section/快照。

## 验证

以 [隔离客户端流程](allay-dimension-validation.md#交给用户的客户端实机验收) 检查中央带接缝、极端正负 Y、跨窗口移动、相邻 section 更新、透明方块、水和 block entity、光照及资源重载。记录漏绘、双绘、陈旧快照、队列积压和退出后的资源回收。JVM 和专用服务器 GameTest 不证明所有渲染 pass、驱动和光影组合已经对齐。
