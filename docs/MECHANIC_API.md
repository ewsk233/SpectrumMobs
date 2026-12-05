# SpectrumMobs 开发者 API

公开接口位于 `org.ewsk.spectrummobs.api`。运行 Gradle 任务 `:api:jar`，从 `api/build/libs/` 取出与服务端版本一致的 `SpectrumMobs-<版本>-api.jar`。例如，将开发包复制到扩展项目并命名为 `libs/SpectrumMobs-api.jar`，即可使用 `compileOnly(files("libs/SpectrumMobs-api.jar"))`。运行时由 SpectrumMobs 主插件提供这些类。

对局插件可以在 `onEnable` 或之后通过 `getServer().getServicesManager().load(SpectrumMobsAPI.class)` 获取怪物服务。在主线程上用 `definitionIds()` 查询已加载的怪物，用 `spawn("matrix:agent", location)` 在指定世界生成怪物，用 `definitionId(entity)` 识别受管实体。生成走正常的皮肤、装备、身份和技能初始化流程。未知怪物 ID 会抛出 `IllegalArgumentException`，生成失败会抛出带原因的 `IllegalStateException`。

## 注册第三方 mechanic

外部插件可在主线程调用 `interruptSkills(entity)` 终止进行中的施法、关联子技能和执行效果，保留当前施法者变量与冷却。调用 `signal(entity, "resume")` 会分发该实体配置的 `events.signal_resume`，目标为实体自身。区块重新加载只注册行为、移动和血条，实体的生成事件只在初次生成时执行。

需要持久拥有实体的对局插件可调用 `setExternallyManaged(entity, true)` 接管实体离开区块或世界时的生命周期裁决。SpectrumMobs 仍会注销临时战斗控制并重挂普通怪物行为，但不会按通用 caster-despawn 规则清空这个实体的施法状态或它所拥有的脚本召唤物。拥有者结束遭遇后必须调用 `setExternallyManaged(entity, false)`，这会清理残余施法与状态，并按怪物的召唤清理策略处理剩余召唤物。

`MobMechanics.register` 接受 `mechanic.<插件>.<动作>` 和 `condition.<插件>.<条件>`。条件回调须只读，返回布尔值，可用于 `if` 或 `requires`。同一服务的 `unregister(owner)` 会一起撤销该插件的动作与条件。`MobPlacement` 是可在 `onLoad` 获取的主线程服务，`blink(caster, target, distance, accepts)` 在执行瞬移前，把通过地面、碰撞和占用检查的候选脚部坐标传给扩展的筛选回调。返回 `false` 会继续尝试其他方向。

`MobPlacement.blinkNearby(caster, target, radius, accepts)` 逐格查找目标周围的可站位置。半径为 1～3 的整数，按正方形搜索，跳过目标所在列，先检查同层，再检查下一层、上一层。每个候选位置都要通过原有安全检查及调用方筛选，失败时返回 `false`。房间只够目标一人站立时，施法者留在原地。

`matrix:issue_loadout` 接收 YML 的 `attachments` 字符串列表，一次性配发装好全部配件的武器。`mechanic.arsenal.auto_fire(target, 2s)` 让全自动枪持续射击，可用 `mechanic.arsenal.stop_fire()` 提前停止。持续效果归本次施法所有，技能程序返回后可继续运行。默认取消施法会清理效果，`cleanupOnCancel = false` 可保留它；停用扩展或卸载施法世界会强制清理。

第三方插件可将 `MobMechanics` 服务转换为 `TickingMobMechanics`，通过 `registerTicking` 注册持续动作。开始回调返回 `null` 表示拒绝，否则返回 `Effect`。服务端逐 tick 调用 `tick()`，返回 `false` 时结束，`close()` 负责释放资源。`Type.STRING_LIST` 向 Java 传入 `List<String>`，`Type.DURATION` 传入以 tick 为单位的 `Long`。

黑客特工的 `matrix/trace_intruder.sms` 使用 SpectrumArsenal 注册的 `mechanic.arsenal.infinite_reserve(true)` 开启无限备弹。设为 `false` 可在下次换弹时恢复消耗有限备弹。该设置属于施法怪物，外部插件可通过同一注册接口提供自己的动作。

可选包 `examples/matrix-agent` 的手枪和步枪特工分别在 28、30 格内主动发现玩家。玩家从侦测圈外造成有效伤害也能触发 `events.damaged`。其中 `matrix:agent_attention` 记录最近的攻击者，`matrix:agent_retarget` 在换人时打断当前武器技能，再启动该怪物 YAML 中的 `weapon_skill`。同一玩家连续命中只续期，附近的其他玩家不会抢走目标。

记忆时长取自 `agent_attention.sms` 的 `memory` 参数，默认 `8s`。两份怪物 YAML 的 `observe_target` 每 `8t` 检查一次当前目标的有效射线，射线畅通就续期。失去射线后连续 8 秒没有再次受击，特工会恢复普通巡逻选敌。反击时有射线就原地瞄准，手枪首发等 18 tick，步枪连发前等 16 tick。射线受阻时再按武器脚本尝试有安全落点且能射击的位置，找不到就留在原地，后续行为周期会重试。

示例特工还在配枪后调用 `mechanic.arsenal.ammo_tier(bullet_tier)`，并在穿戴护具后调用 `mechanic.arsenal.armor_tier(slot, tier)`。弹级和各部位甲级由怪物 YAML 的 `events.spawn` 传入。护具材质使用 `equipment` 声明，一个怪物可以为多个槽位分别调用 `matrix:grade_armor`。

扩展插件编译时引用 `api/build/libs/SpectrumMobs-<版本>-api.jar`，服务端安装 `SpectrumMobs-<版本>.jar`。`org.ewsk.spectrummobs.api.MobMechanics` 是主线程 Bukkit 服务，公开签名仅用 Java 和 Bukkit 类型。扩展在 `plugin.yml` 声明 `depend` 或 `softdepend`，在 `onLoad` 注册，SpectrumMobs 初次编译地图技能时就能解析它。

```java
MobMechanics registry = getServer().getServicesManager().load(MobMechanics.class);
registry.register(this, "mechanic.beacon.signal",
    Collections.singletonMap("text", MobMechanics.Type.STRING),
    (caster, args) -> {
        caster.getWorld().getNearbyPlayers(caster.getLocation(), 12)
            .forEach(player -> player.sendMessage((String) args.get("text")));
        return true;
    });
```

脚本中写 `mechanic.beacon.signal("接收到信号")`。方法名唯一，多个参数用 `LinkedHashMap` 指定位置顺序。支持 `PLAYER`、`ENTITY`、`NUMBER`、`STRING`、`BOOLEAN`、`DURATION` 和 `STRING_LIST`，也支持脚本使用命名参数。运行时向回调提供实际施法者和参数，返回 `true` 表示动作成功。插件停用后对应回调失效。运行中新增动作后执行 `/spectrummobs reload` 重新编译技能。原有 `registerScriptApi` 仍可用于更复杂的类型、查询和条件。

`MobMechanics.Type.POSITION` 将脚本坐标转换为 Bukkit `Location`。位置必须有限且与施法者同世界。扩展可以用它实现标记地点、定点声效或固定落点。

`MobSelectors` 是 `MobMechanics` 服务上的可选能力。`registerSelector(owner, name, elementType, select)` 注册无参数的只读选择器，返回 `List<Entity>` 或 `List<Player>`。回调接收实际施法者，调用方自动过滤跨世界、失效和重复实体，并应用脚本目标数量预算。`unregister(owner)` 同时撤销该插件的选择器和动作。
