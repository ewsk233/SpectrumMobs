# 技能运行时规范

## 驱动方式

运行时由外部按游戏 tick 驱动。插件层调用：

```text
scheduler.tick(currentTick)
```

调用不会创建阻塞线程。每个技能实例在单次恢复中最多执行 `max-steps-per-resume` 步，达到预算后返回下一次 tick 继续执行。

每轮先处理投射物命中等 `beforeResume` 回调，再取出就绪和已经到期的实例，按实例创建顺序各恢复一次。即使中间跳过几个 tick，错过唤醒时间的实例也按创建顺序与其他就绪实例一起运行。命中回调启动的技能可以在本轮执行。技能动作内部发起的子技能和用完步数的实例从下一轮继续。每轮覆盖全部就绪实例，同时到期的齐射可以在同一 tick 执行。

## 等待

`wait 30t` 将实例登记到目标 tick 的等待队列，调度器只取到期的队列。例如在第 10 tick 执行该语句，后续动作最早在第 40 tick 执行。等待期间取消会立即移除排期。同轮中较早的动作也可以打断已经到期、尚未执行的实例。`wait 0t` 在当前恢复中继续执行，仍受单次步数限制。

## 生命周期

技能实例有以下状态：

- `RUNNABLE`：可以继续执行。
- `WAITING`：等待目标 tick。
- `COMPLETED`：执行完成。
- `CANCELLED`：被外部取消。
- `FAILED`：运行时动作或表达式执行失败。

完成、取消和失败的实例会从调度器移除。等待和预算让出的实例继续保留。

运行时还可以按施法者 UUID 或世界 UUID 批量取消实例。实体死亡、实体从世界移除、世界卸载和插件关闭都通过这一机制清理等待中的技能。

平台每 tick 从施法者快照检查实体生命周期。同一实体有多个作用域时，快照使用最早仍存活的作用域所持的引用。释放最后一个作用域时移除该实体。调度器在引用集合发生变化时更新快照，因此长时间等待的技能和仍持有效果的作用域可以共用同一份快照。

## 动作注册

动作使用完整名称注册，例如：

```text
mechanic.particles.circle
targeter.players.within
mechanic.damage
mechanic.ignite
targeter.self
targeter.target
targeter.attacker
targeter.entities.within
targeter.random
condition.all
condition.any
condition.not
condition.isPlayer
condition.isLiving
condition.healthBelow
condition.healthAbove
condition.distanceBelow
condition.eventCause
mechanic.message.send
mechanic.title.show
mechanic.actionbar.show
mechanic.sound.play
random.chance
random.number
state.get
state.set
state.increment
mechanic.skills.cast
command.run
command.raw
mechanic.entity.setHealth
mechanic.entity.teleport
mechanic.entity.velocity
mechanic.entity.remove
mechanic.entity.potion
condition.hasPotion
mechanic.projectile.launch
mechanic.projectile.forward
mechanic.mob.summon
targeter.entities.nearest
mechanic.bossbar.show
mechanic.scoreboard.set
variables.get
variables.set
variables.increment
variables.has
```

动作接收抽象参数并返回运行时值。`ScriptApiBindings` 将签名和实现一起校验并发布为不可变快照，缺失、重复或未知绑定在初始化时失败；返回类型不符合签名时生成可读的执行错误。全部签名与扩展方法见 [脚本 API](SCRIPT_API.md)。平台适配层负责把参数转换为实体和世界操作；当前插件按 Bukkit 主线程调度规则运行。

消息、Title 和 ActionBar 使用 Bukkit/TabooLib 的原生发送接口，颜色文本只转换 `&` 颜色码，已经是 `§` 的字符保持不变。Title 的三个时间参数是游戏 tick。声音名称会转换为 Bukkit `Sound` 枚举。临时 BossBar 以执行 UUID 和玩家 UUID 为键，在实例内复用；当 `progress` 使用 `caster.health.percent` 时，插件每个 Tick 自动同步血量。

命令动作分为两级：`command.run` 只查找 `commands.definitions` 白名单模板；`command.raw` 直接以控制台身份分发字符串，默认关闭。开启 `commands.allow-raw` 后，插件启动日志会明确警告服主。

实体动作全部在服务器主线程执行。`mechanic.entity.teleport` 使用脚本位置值，`mechanic.entity.velocity` 使用 x/y/z 数字，`mechanic.entity.potion` 的 amplifier 从 0 开始。`mechanic.projectile.launch` 创建带 PDC 标记的方块投射物，由插件 Tick 服务执行射线和实体碰撞检测，命中后造成一次伤害并移除；`mechanic.projectile.forward` 使用施法者视线方向发射；追踪型 `mechanic.projectile.homing` 每 tick 朝目标转向。三种投射物均支持可选的 `onHit` 命中技能和 `placeOnHit`；只有显式启用 `placeOnHit` 才会在可放置的方块碰撞点放置真实方块。`mechanic.mob.summon` 只生成配置中已注册的受管怪物，单次最多 64 个，返回结构化结果并登记召唤批次资源。BossBar 在持续时间结束后自动移除，记分板动作写入目标玩家自己的 Bukkit Scoreboard。

## 预算

运行时执行以下限制：

- 单次恢复最大步数
- 全局活动实例数量
- 单次技能最大循环次数
- 单个施法者最大状态项数量
- 单次查询最大目标数量
- 变量作用域最大状态项数量
- 动作调用最大深度
- 跨 tick、跨施法者和解除联动的子技能链最大深度

超过限制会产生失败或预算让出结果，避免配置错误拖垮服务器 tick。

施法实例以完整技能资源 ID 管理冷却，并支持按施法者、施法组处理并行、拒绝和替换。`max-active-executions` 包括已经完成但仍持有资源或联动后代的作用域。程序完成只移除执行任务；作用域在资源和后代释放后回收。手动取消、阶段切换和实例失败会按策略取消联动子树、清理投射物与临时血条。完整规则见 [施法管理规范](CASTING_SPEC.md)。

`parallel` 启动时直接检查容量。`reject` 和 `replace` 按施法者与组查找冲突。满员替换会先检查冲突子树能释放的名额，`cleanupOnCancel = false` 保留的效果继续占用容量。替换通过后会预留启动名额，清理旧效果的同步回调可使用其余空位。

## 插件接入

启动和 `/spectrummobs reload` 均先加载技能与规则，再校验怪物和刷怪定义。各目录的快照与失败处理见[配置规范](CONFIG_SPEC.md#重载行为)。

手动施法命令是 `/spectrummobs skill cast <namespace:id>`。它使用玩家作为施法者，验证技能运行时与 Bukkit 动作绑定。`/spectrummobs mob spawn <namespace:id>` 会生成带 PDC 身份标记的怪物，`/spectrummobs mob kill <namespace:id> <uuid>` 只移除匹配的受管实体，`/spectrummobs mob killall` 移除已加载的受管实体；`damaged` 事件会根据怪物定义触发技能。

受管怪物作为攻击者造成实体伤害时会触发 `attack` 事件。怪物 YAML 中的 `intervals` 由插件为每个实体保存独立的下次触发 tick；实体死亡、从世界移除或世界卸载时会清理计时器。

触发事件会向脚本提供 `target` 和 `event` 上下文：`event.name` 是触发器名称，`event.damage` 是事件伤害值。

`damaged` 触发时，`event.attacker` 保存直接伤害来源（可能是投射物）；`attack` 触发时，该字段取本次事件目标。`event.cause` 为 Bukkit 伤害原因，未提供的 `event.hand` 为 `unknown`。`repeat` 可在同一 tick 内迭代；单次恢复步数用尽时让出到下一轮，单次执行的累计循环次数超限则失败。

技能可以保存实体位置快照再等待，例如 `blue_flame_ring.sms` 会先保存目标玩家的 `position`，等待 60 tick 后在原位置生成第二个粒子环，并通过 `in` 比较原目标是否仍在伤害范围内。

`RuntimeEntityResolver` 由平台注入。Targeter 的新查询和实体 Condition 会检查当前对象；已死亡、失效、下线的实体不再作为有效目标。已保存的数据快照保持不变，Mechanic 使用实体身份解析平台对象并拒绝失效目标。范围查询采用球形距离，先排序再限制结果数；第三方 Targeter 也受相同的返回类型和数量预算约束。
