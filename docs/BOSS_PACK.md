# 熔核君王 Boss 套件

可选的 `magma-lord.zip` 包含不依赖模型插件的原版 Boss `spectrum:magma_lord`，以及它召唤的 `spectrum:magma_minion`。两者都使用原版实体、显示名、属性、装备、粒子、声音和方块投射物完成表现。

将包内的 `mobs/`、`skills/` 合并到 `plugins/SpectrumMobs/` 后执行 `/spectrummobs reload`。两个 Boss 示例可以独立安装；另一个可选示例见[遗文聚合体·缄言](GLYPH_BOSS_SPEC.md)。

测试服务器可以使用：

```text
/spectrummobs mob spawn spectrum:magma_lord
```

熔核君王包含以下机制：

- 生成时播放进场 Title、声音、粒子和 BossBar；
- 攻击时沿施法者视线发射熔岩块，冷却 3 秒。命中生物造成 12 点基础伤害并点燃存活目标 3 秒；撞墙则在碰撞点显示火焰环，对 2 格内的玩家造成 4 点伤害，不放置真实方块。使用旧包时同步更新 `magma_lord_bolt.sms`、`magma_lord_behavior.sms` 并加入 `magma_lord_impact.sms`；
- 周期性释放带有预警的熔岩喷发，延迟后对范围内玩家造成伤害、点燃和击退；
- 周期性召唤熔岩仆从，仆从拥有独立攻击投射物和热脉冲；
- 生命值降到 70% 时进入炽热阶段，降到 40% 时进入过热阶段；
- 阶段切换会改变攻击力、移动速度、BossBar、粒子表现并追加召唤；
- 受击时会对玩家触发小额反击伤害；
- 使用原版装备和声明式掉落，不依赖 ModelEngine 或其他模型插件。
- 召唤物记录所属 Boss，最多同时存在 6 个；Boss 死亡、被管理命令移除或世界卸载时会自动清理。

持久 BossBar 在 `mobs/magma_lord.yml` 的 `bossbar` 节中声明，插件会按配置的范围和刷新周期实时同步血量；技能脚本只负责临时 Title、ActionBar 和战斗提示。

完整源文件位于 [examples/magma-lord](../examples/magma-lord)，包括小兵技能和 `combat.sms` 规则。原来已安装该 Boss 的服务器若要保持旧版小兵阵形，需同步三处召唤调用的 `ringRadius = 1.5`；仅更新 JAR 会改为在给定坐标生成。

喷发、投射物与召唤技能使用 `main/reject`，阶段反馈使用 `phase/replace`。管理员可以在喷发预警期间用 `/spectrummobs skill active` 找到实例，再用 `/spectrummobs skill cancel <execution-uuid>` 验证打断。

## 史密斯内容包

`agent-smith.zip` 包含史密斯本体、宿主及其技能。在支持 `MANNEQUIN` 和玩家皮肤接口的 Paper 服务器上安装 SpectrumArsenal、SpectrumEncounters，再将包中的 `mobs/`、`skills/` 合并到 SpectrumMobs 数据目录并执行 `/spectrummobs reload`。管理员可以在游戏内用 `/spectrummobs mob spawn matrix:smith` 生成本体。

本体在生成和进入复制、最后通话阶段时运行 `matrix:smith_phase`。脚本调用 `mechanic.encounters.begin()`，再按阶段启动增援或接管技能。血量阈值和阶段入口见[本体配置](../examples/agent-smith/mobs/matrix_smith.yml)，各阶段动作见[阶段脚本](../examples/agent-smith/skills/matrix/smith_phase.sms)。

`signal_pause` 和 `signal_resume` 接收遭遇插件的暂停、恢复通知。进入复制阶段时，脚本向本体发送 `rifle`，增援时也向宿主发送该信号。每个接收者用自己 `events.signal_rifle` 的 `args` 配发装备；齐射等有固定技能 ID 的动作则使用 `mechanic.skills.cast`。见[触发器与信号](TRIGGER_SPEC.md)。
