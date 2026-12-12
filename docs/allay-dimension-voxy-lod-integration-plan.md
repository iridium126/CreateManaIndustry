# ALLVR × Voxy 远景渲染

Voxy 是可选客户端适配。近景由 [Sodium 与 Cube 缓存](allay-dimension-sodium-rendering-parity-plan.md) 负责，服务端不发送额外的远景 Cube 世界数据。`rendering.lod` 控制 ALLVR LOD。见 `gradle.properties` 的 Voxy 固定版本和 `VoxyApi_0215_1211` 的绑定。

## 当前路径

- `AllvrVoxyClientIngest` 将已接收的 Cube 和中央带 vanilla section 按完整绝对坐标去重排队，并在预算内提交带光照的快照。Voxy 的 `rawIngest` 负责后续转换、层级、脏标记和持久化；近景 forget 不删除远景记录。
- `AllvrVoxyYSlab` 使用 32 格 L0 宽度、256 个 L0 cell，即 8192 格一带。世界 Y 先按 `floorDiv(y + 512, 8192)` 选择 slab；每带使用不同 `WorldIdentifier` 命名空间。原始世界种子和服务端持久化格式不变。
- slab 宽度不等于输入门控。`rawIngest` 用 16 格 section 坐标，当前允许的虚拟 section Y 是 `[-256,255]`，须通过适配器转换和检查。相机、输入、视口和 Voxy 世界标识使用同一活动 slab。
- 跨 slab 清队列，刷新 renderer，重排已驻留 Cube；刷新失败退回上一 slab。接近边界会预热下一 slab；换世界清队列并作废旧级别任务。
- 不将 enqueue 当作 Voxy resident 或实际可见的证明。是否存在近远景空洞、重叠或跨层旧数据，必须到实机验收。

## 验证

执行 [ALLVR 隔离客户端验证](allay-dimension-validation.md#交给用户的客户端实机验收)，分别用同版本 Sodium、有 Voxy 与无 Voxy 两组。跨 slab、快速移动、反复进出近景并改变方块/光照；检查粗细层更新、无陈旧发布、资源重载和换维度后的恢复。近景验收仍需 Sodium；无 Sodium 或低于 0.8.13 时维度不注册，仅确认该回退行为。
