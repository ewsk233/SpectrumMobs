# SpectrumMobs

SpectrumMobs 是基于 Kotlin 与 TabooLib 的 Minecraft 怪物与技能引擎。用 YAML 定义怪物、阶段、掉落和刷怪规则，用 Spectrum Script（`.sms`）编写可静态检查、等待和打断的技能。

新安装自带熔火守卫。它在半血时进入狂暴阶段，受击可触发带火圈预警的范围技能。具有 `spectrummobs.admin` 权限的玩家可以用 `/spectrummobs mob spawn spectrum:ember_guardian` 体验。

## 项目模块

- `api`：供第三方插件编译引用的 Java/Bukkit 服务接口。
- `core`：纯 Kotlin 的领域模型和版本定义，不依赖 Bukkit、Paper 或 TabooLib。
- `script`：Spectrum Script 的词法、语法、类型检查、Typed IR 和可暂停运行时。
- `plugin`：TabooLib 插件入口、配置加载、事件监听、实体适配和服务器命令。

## 文档

- [架构设计](docs/ARCHITECTURE.md)
- [配置规范](docs/CONFIG_SPEC.md)
- [固定点、世界与区域刷怪](docs/SPAWNER_SPEC.md)
- [脚本规范](docs/SCRIPT_SPEC.md)
- [Targeter、Condition 与 Mechanics API](docs/SCRIPT_API.md)
- [第三方插件开发 API 与 mechanic 注册](docs/MECHANIC_API.md)
- [运行时规范](docs/RUNTIME_SPEC.md)
- [施法管理与打断](docs/CASTING_SPEC.md)
- [参数化技能与规则模块](docs/PARAMETER_RULE_SPEC.md)
- [威胁表、行为策略与规则计算器](docs/THREAT_BEHAVIOR_SPEC.md)
- [遗文聚合体·缄言](docs/GLYPH_BOSS_SPEC.md)
- [召唤结果、批次归属与临时资源](docs/SUMMON_LIFECYCLE_SPEC.md)
- [消息与语言](docs/I18N_SPEC.md)
- [触发器与信号](docs/TRIGGER_SPEC.md)
- [怪物运行时](docs/MOB_RUNTIME_SPEC.md)
- [实现历程](docs/IMPLEMENTATION_PLAN.md)
- [设计决策](docs/DECISIONS.md)
- [协作约定](AGENTS.md)

## 构建与安装

Windows：

```text
.\gradlew.bat clean build
```

Linux 或 macOS：

```text
sh gradlew clean build
```

将 `plugin/build/libs/SpectrumMobs-<版本>.jar` 放入服务器的 `plugins/` 并启动。默认释放熔火守卫及其两个技能。可选包在 `plugin/build/distributions/`，将所选包内的目录合并到 `plugins/SpectrumMobs/`，再执行 `/spectrummobs reload` 并检查诊断。

- `magma-lord.zip`、`manuscript.zip` 是原版实体 Boss 包，`skill-samples.zip` 提供独立技能示例。
- `matrix-agent.zip` 需要 SpectrumArsenal，`agent-smith.zip` 还需要 SpectrumEncounters。两个示例都使用 `MANNEQUIN` 和 `player-skin`，需要提供相应实体及皮肤接口的 Paper 版本。

如需自动刷怪，从 `spawner-samples.zip` 选择固定点、全世界或区域示例，修改世界名和坐标后放入 `plugins/SpectrumMobs/spawners/`。[刷怪规则](docs/SPAWNER_SPEC.md)说明了人数、附近上限和重启后的补位行为。

## 调试命令

```text
/spectrummobs reload
/spectrummobs skill list
/spectrummobs skill cast spectrum:flame_nova
/spectrummobs skill active
/spectrummobs skill active <page>
/spectrummobs skill cancel <execution-uuid>
/spectrummobs mob list
/spectrummobs mob spawn spectrum:ember_guardian
/spectrummobs mob kill spectrum:ember_guardian <uuid>
/spectrummobs mob killall
/spectrummobs spawner list
/spectrummobs spawner info spectrum:forge_boss
```

`skill cast spectrum:flame_nova` 也会检查技能的半血条件，测试时施法玩家的生命值需在 50% 或以下。命令需要 `spectrummobs.admin` 权限。`skill cast` 和 `mob spawn` 只能由玩家执行，并以玩家当前位置作为上下文。

技能可以使用 `command.run("registered_id", target)` 执行配置白名单命令。`command.raw("...")` 默认关闭，开启 `commands.allow-raw` 后插件启动会警告服主。

技能还支持实体生命/传送/速度/药水/移除、BossBar、记分板、受控方块投射物、附近玩家和最近实体查询，以及 `skill`、`caster`、`target`、`world`、`global` 变量作用域。

三种方块投射物都可指定 `onHit = "命名空间:技能"`：命中子技能读取 `target`、`event.hitType` 和 `event.hitPosition`，可以在同一发射技能中区分挡弹与撞墙。可运行示例见[熔核君王](docs/BOSS_PACK.md)。

技能 API 已统一为 `targeter.*`、`condition.*`、`mechanic.*`，使用同一份签名和运行时绑定快照。内置技能已迁移；旧顶层动作与条件成员不再支持。已有服务器的 `.sms` 文件需要按 [脚本 API](docs/SCRIPT_API.md) 更新。

施法组和 `parallel/reject/replace` 策略在 `.sms` 中声明。阶段切换、手动打断和父子技能取消会按策略清理实例所属的投射物、临时血条、召唤批次和临时标签。`mechanic.skills.cast(id, caster, target, linked?, ignoreRejected?)` 显式传入目标并返回结构化结果，执行 UUID 位于 `result.id`；子技能共用调用链深度限制。完整规则见 [施法管理与打断](docs/CASTING_SPEC.md)。

召唤操作同样返回结构化结果，通过 `result.success` 检查完整生成；`targeter.summons` 按主人和批次查询，`condition.summons.defeated` 区分真实死亡与程序清理。已有服务器应按照 [迁移步骤](docs/SUMMON_LIFECYCLE_SPEC.md) 更新自定义脚本和缄言示例。

技能支持带类型和默认值的参数，事件、周期触发、子技能和 `/spectrummobs skill cast` 都可以传入参数。`.sms` 还支持显式导入的只读 `fn` 规则模块；规则不能等待、执行 Mechanics、写状态或启动子技能。完整规则见 [参数化技能与规则模块](docs/PARAMETER_RULE_SPEC.md)。

怪物文件可以声明 `boss.phases`、`drops`、`model` 和 `intervals`。受管怪物攻击实体时可以通过 `events.attack` 触发技能。模型提供方通过 `MobModelIntegration` 接口注册，SpectrumMobs 不直接依赖具体模型插件。技能文本使用 `&` 或 `§` 颜色码，不使用 MiniMessage。插件消息使用 TabooLib I18n，语言文件位于 `plugin/src/main/resources/lang/`；配置和 Script 编译错误统一以英文正文输出，并由插件层通过 I18n 格式化来源和位置。

怪物还可以使用威胁表、周期 `behavior`、`target-rules`、`damage-rules` 和掉落规则函数，让 `fn` 同时参与目标选择、伤害倍率和掉落概率计算。详细字段与运行时语义见 [威胁表、行为策略与规则计算器](docs/THREAT_BEHAVIOR_SPEC.md)。

可选的[熔核君王](docs/BOSS_PACK.md)和[遗文聚合体·缄言](docs/GLYPH_BOSS_SPEC.md)均可直接使用原版实体。使用过文字环和真假分身的服务器可按缄言文档迁移。

## TabooLib 说明

TabooLib 负责平台抽象、模块化依赖和跨版本适配。涉及实体尺寸、碰撞箱或其他 NMS 行为时，仍然需要通过 TabooLib 的 NMS 代理或版本实现提供能力。项目不会把某一个服务器版本当作最终支持范围。
