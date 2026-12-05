# 触发器与重载规范

所有怪物技能触发都使用同一种上下文模型。上下文包含：

- `event.name`：手动施法为 `manual`，其余触发名包括 `spawn`、`attack`、`damaged`、`death`、`summon_death`、`interval`、`behavior`、`phase_enter`、`phase_exit`、`projectile_hit` 和 `signal_<name>`。
- `event.damage`：事件伤害，没有伤害时为 `0`；
- `event.attacker`：普通怪物事件中保存关联目标的快照，例如 `damaged` 的直接伤害来源、`attack` 的受击者。`projectile_hit` 保存弹体的原施法者；
- `event.cause` 和 `event.hand`：平台事件提供的原因与手部信息；
- `phase`：施法者当前 Boss 阶段；
- `interval`：定时触发项的 ID。`intervals` 使用 YAML 中的 ID，周期行为使用调度器的内部 ID；判断周期行为应读取 `event.name == "behavior"`。
- `target`：当前触发目标实体快照，没有目标时保留默认运行时目标。

`attack` 和 `damaged` 由 Bukkit 事件路由，`interval` 由每个实体独立的 UUID 计时器路由，`phase_enter` 与 `phase_exit` 由 Boss 阶段转换路由，命令和 `mechanic.skills.cast` 使用相同的技能运行时入口。所有入口都会复用冷却、条件、活动实例上限、调用深度和生命周期取消。

`spawn` 在首次生成时触发；加载已有实体时重新登记周期行为与血条。`death` 在受管怪物死亡时触发，`summon_death` 发给其有效主人。

`events.signal_<name>` 由发送方显式触发。脚本 `mechanic.skills.signal(unit, "rifle", target)` 在 `unit` 的 YAML 查找 `signal_rifle`，用各条绑定自己的 `args` 启动技能，至少一条启动时返回 `true`。外部插件也可以调用 `SpectrumMobsAPI.signal(unit, "rifle")`，此时目标是 `unit` 自身。直接调用 `mechanic.skills.cast(id, caster, target, ...)` 则由调用方指定技能与参数，返回 `OperationResult`。

每个实体的 interval 调度器只在到期的 tick 触发一次。实体死亡、从世界移除、无效或世界卸载时会清理其计时器；重新加载区块后重新注册受管实体。

`projectile_hit` 是弹体 `onHit` 指定的子技能上下文，不需要在怪物 YAML 再绑定一次。`caster` 是原施法者，`event.hitPosition` 是首次碰撞点的坐标快照。`event.hitType` 为 `"entity"` 时，`target` 是实际挡弹的生物或玩家；为 `"block"` 时，`target` 明确为空，不会回退到施法者。其他事件的 `hitType` 为 `"none"`，`hitPosition` 为空。实体基础伤害先结算；目标可能已死亡，使用实体动作前可用 `condition.isLiving(target)` 判断。

每枚弹体最多触发一次。超时、主动清理或卸载不会产生模拟命中。子技能复用普通施法的条件、冷却、施法组、活动实例与调用深度预算，并与发射者的执行实例联动。发射脚本正常结束后仍可触发；父实例被取消或失败后，即使 `cleanupOnCancel = false` 留下了弹体，其基础碰撞仍可结算，但不再启动子技能。预期拒绝只跳过该次回调，可通过 `debug.trace-skills` 查看；深度溢出等错误单独报告。

阶段转换先按实例的 `cancelOnPhaseChange` 策略取消旧阶段技能及其联动后代，再发起阶段离开和进入技能。不同入口统一经过施法组并发策略、完整资源 ID 冷却和实例预算。`mechanic.skills.cast` 显式传入目标，继承事件上下文与根调用深度，不隐式复制父实例局部变量。详见 [施法管理规范](CASTING_SPEC.md)。

重载后新事件使用生效的怪物与技能定义。各目录替换快照的顺序，以及部分文件出错时的行为见[配置规范](CONFIG_SPEC.md#重载行为)。

将 `config.yml` 的 `debug.trace-skills` 设为 `true` 后，触发器、技能施放结果和运行时事件会通过 I18n 输出调试日志；默认关闭。
