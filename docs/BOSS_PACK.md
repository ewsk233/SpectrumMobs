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

## 史密斯内容包

`examples/agent-smith` 包含 `matrix:smith`、`matrix:smith_host` 和三个技能脚本。安装 SpectrumEncounters 和 SpectrumArsenal 后，将包内的 `mobs/`、`skills/` 合并到 SpectrumMobs 数据目录。玩家可执行 `/spectrummobs mob spawn matrix:smith` 发起演练。

`mechanic.encounters.possession_stage(stage)` 由 SpectrumEncounters 注册，`0` 建立接触阶段，`1` 开启宿主复制，`2` 发起最后一次接管。`condition.encounters.can_attack(target)` 检查本场遭遇的目标资格、传输及失衡状态。手枪脚本会在等待结束后重新检查目标和枪线。正式入口、宿主数量、打断伤害、时长和奖励编号均在 SpectrumEncounters 的遭遇 YAML 中配置。

喷发、投射物与召唤技能声明 `group = "main"`、`concurrency = "reject"`，预警等待期间不再叠加其他主要攻击。阶段反馈使用 `phase/replace`；阶段切换默认取消旧阶段的施法和归属效果。可在蓄力期间用 `/spectrummobs skill active` 查询实例，再用 `/spectrummobs skill cancel <execution-uuid>` 验证停止伤害与资源清理。已有服务器需要同步更新对应 `.sms` 文件。
