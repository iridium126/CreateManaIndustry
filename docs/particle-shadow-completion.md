# MODEL 阴影历史实验及更新布局验证

现行投影与接收契约见 [MODEL 阴影](particle-shadow-quality.md)。本页只保留实验的决策边界，不是生产档位或新版本验收报告。

| 历史候选 | 结论 |
| --- | --- |
| 风暴分组／投影延伸体／RT 光源遮挡 | 未作为当前投影筛选方案；相关分支和专属验证已删除。原生模拟碰撞和主视图共享不透明深度不受影响。 |
| 原生阴影图／历史主深度 Hi-Z | 隐藏窗口曾验证保守归约、NPOT 边界和失效；未完成包内深度方向、偏移、过滤、副作用及可靠接收面标记的全链证明。未接入生产，内核已删除。 |
| 包内免接收 | BSL 固定源与有效结构符合契约时使用独立前向变体；其他包／修改包需要各自的原生、deferred、透明路径证明，原生回退不算免接收通过。 |
| 批量实例预留／缩小状态快照 | 既有微基准未越过采用门槛，不能从中推断整帧收益。 |
| CPU 直传／更新布局 | 仍是独立的更新资源验证。实验分别考察合并输入、成员 SSBO 和分配器 SSBO；单独内核表现不构成完整更新／反馈生产链资格。分配器 SSBO 路径曾出现明显回归，不能因布局更紧凑就启用。 |

旧数据（例如本地 `build/shadow-completion/` 和 `build/shadow-quality/`）需要对应冻结版本、硬件和采样条件。保留的原生深度实验绝不能当成本版阴影帧时间，也不再用本版命令重新生成。

## 当前输入实验

在具备 OpenGL 驱动且 GPU 空闲的同一台机器上串行执行。样本和结果留在忽略的构建目录：

```powershell
foreach ($round in 100,101,102) {
  .\gradlew.bat -I scripts/particles/validation.init.gradle validateUpdateInputsGpu "-PshadowRound=$round" --no-configuration-cache
}
python scripts/particles/summarize_shadow_completion.py 100
```

默认汇总仅需输入测试的样本。只有明确分析冻结的历史原生深度数据时才加 `--include-historical-depth`，并确保独立的旧样本齐全；不要把两种模式的输出混作新证据。
