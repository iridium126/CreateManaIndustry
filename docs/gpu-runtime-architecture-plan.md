# GPU 运行时架构边界

本文指向现行所有权、功能契约和测量入口。不以旧阶段计划、源码行数、局部 benchmark 或已淘汰的候选认定生产行为。

| 范围 | 当前所有者及文档 |
| --- | --- |
| GL 基础设施 | `client/gpu` 提供能力、程序、资源、异步读回、计时和状态边界，不实现业务规则。 |
| 世界帧 | `ClientGpuScene` 组合输入、模拟、生成、剔除排序、发布和绘制；详见[调度与预算](gpu-runtime-stage4.md)。 |
| 通用粒子 | `CMIParticleEngine` 提供发射 API，`ParticleRuntime` 与 GPU 资源所有者持有共享池和通用 pass；见[引擎](particle-engine-dev.md)、[方块发射器](gpu-block-emitters.md)与[MODEL](gpu-model-rendering.md)。 |
| 悦灵风暴 | 服务端拥有身份、生命、生命周期和最终结算；客户端负责成员运动、接触和候选反馈。见[同步契约](allay-storm-sync.md)和[验证](allay-storm-validation.md)。 |
| 包裹 | authority、simulation、world、render、feedback 各有自己的所有权和时钟；见[包裹总览](gpu-packages.md)及[环境语义缺口](gpu-package-environment-14.md)。 |
| Hex 与卓越戏法 | Hex 粒子发射接入共享池；[Hex 图案](hex-pattern-gpu.md) 的世界、阴影、预览及法术 UI 有独立上下文。Shared Fate 与 Partition 的构形归各自模块。 |

## 变更边界

- 发布必须关联资源代次。写入错误不发布候选，也不能回退成同一帧的旧主图/阴影；异步结果在对应 fence、生命周期与版本校验通过后才可消费。
- 共享 GPU 存储与异步机制，不合并相互独立的时钟、命令语义和退役责任。包裹事务、Storm 关键身份以及 Hex UI 不随装饰粒子节流。
- 对照同等工作量，分别观察 CPU 提交、GPU pass、整帧分位数、排队与有效传输量；不叠加嵌套计时，不把 SSBO 分配量当作实际驻留量。原始局部结果见[性能报告](benchmarks/gpu-runtime-architecture.md)。
- 算法或容量策略变更需要受控对照和过载行为回归；多人事务、驱动兼容和画面不能用局部数据代替。验证入口见[测试](testing.md)，游戏内范围见[客户端验收](gpu-runtime-client-acceptance.md)。

原分批方案及旧实现分析见 [变更前的 Git 版本](https://github.com/iridium126/CreateManaIndustry/blob/be7c49879393d76aaf181df5d84990321d93851b/docs/gpu-runtime-architecture-plan.md)。
