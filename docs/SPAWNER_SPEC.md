# 刷怪规则

在 `plugins/SpectrumMobs/spawners/` 中放置 YAML，每个文件一条规则，执行 `/spectrummobs reload` 后生效。新安装默认没有规则。可从 `plugin/build/distributions/spawner-samples.zip` **选取**下列示例，把 `scope.world`、坐标和 `mob` 改成实际值；这三条规则可以独立使用。

|目标|示例|触发方式|
|---|---|---|
|有人靠近祭坛时生成一只 Boss|[固定点](../examples/spawner-samples/spawners/forge_boss.yml)|`fixed`，在 `placement.center` 周围选点|
|整个生存世界的玩家附近生成巡游怪物|[世界](../examples/spawner-samples/spawners/wilderness.yml)|`around-players`，只配置 `scope.world`|
|只在地下矿区内部遇怪|[区域](../examples/spawner-samples/spawners/mine.yml)|同上，增加 `scope.region` 的最小与最大方块坐标，包含边界；玩家与最终落点都须在区域内|

`schema-version: 1`、`id`、`mode`、`mob`、`scope.world`、`placement`、`schedule`、`limits.max-alive` 均必填。`id` 是规则自身的完整资源 ID，`mob` 是已加载的怪物 ID。未知字段或跨模式字段会报出文件和路径。有合法文件时其他错误文件单独跳过；全部出错保留旧规则，清空目录则撤销全部规则。修改配置不主动清除现有怪物。

## 时间、玩家与名额

- `fixed`：`center` 指脚底坐标；`radius` 是水平取点半径（可为 0）；`activation-radius` 是从中心起算的三维玩家距离。首次满足条件即可生成。每只成员死亡或确认移除后，其名额分别等待 `respawn-delay`，到期且有人才补位。使用真实时间，停服期间也计入冷却。
- `around-players`：每隔 `interval` 游戏时间选择玩家；`min-distance` 和 `max-distance` 限定落点与选中玩家的距离。只选同世界存活的生存或冒险玩家，并避开所有距离落点小于 `min-distance` 的这类玩家，包括区域边界外的玩家。
- 两种模式均每 20 tick 检查一次；时间接受整数 `t`、`s`、`m`，范围为 1 秒到 365 天。不足整秒的周期在下一次检查时生效。服务器无人、区块不可用或规则满额，不积攒待补刷的批次。
- `schedule.amount`（1～64）是**整条规则每轮**的上限。轮流选玩家，规则总量 `limits.max-alive`（1～10000）和可选 `limits.nearby: {radius: 48, max-alive: 4}` 在同一轮内也有效。附近配额按候选落点的三维距离统计。不同规则即使生成同种怪、区域重叠，也各自计数；命令怪和技能召唤物不占名额。

## 安全落点

`terrain` 当前使用 `ground`。只在玩家或固定点脚下高度上、下 4 格内找地面；地下规则不会跳到地表。每个名额最多尝试 8 个水平位置，找不到就结束本轮。允许的水平半径及距离上限为 1024 格。需要已加载区块、完整可站立顶面、符合实体实际宽度和高度的空间；会避开液体、火、仙人掌等危险方块、世界边界外及已有生物占用的位置。它不加载世界或区块，不替换原版自然生成，也不要求原版刷怪笼。

## 卸载、恢复与排查

- 固定怪移动或区块、世界卸载时仍然占额。插件在实体 PDC 标注来源，并在 `spawner-state.dat` 保存 UUID、最近区块和独立补位到期时间。保存采用临时文件和原子替换。状态文件不可读时暂停固定点，野外规则仍可运行；修复或还原文件后重启。**备份或恢复世界时，也应同步备份或恢复本文件。**
- 记录中的实体暂未加载时保留名额，不强制加载。最近区块及其中的实体都加载、且找不到对应 UUID 后才结清失联名额并开始冷却。管理员用 `mob kill` / `killall` 移除也会开始冷却。已经结清的旧实体从过期区块备份重新出现时会被回收。
- 野怪离开所有参与玩家 `max(64, max-distance + 16)` 格达 60 游戏秒后回收；区块、世界卸载或插件关闭也会回收。回收直接移除实体，不给予经验、掉落或死亡技能。玩家正常击杀仍按怪物配置处理。
- `/spectrummobs spawner list` 列出有效规则。`/spectrummobs spawner info <id>` 显示世界、怪物、存活/总名额、等待冷却的名额及最近一次检查结果。常见原因有世界未加载、没有玩家、附近已满、落点过近和没有安全落点。两个命令都需要 `spectrummobs.admin`。
- 刷怪成功后照常触发怪物的 `spawn` 技能，无需额外脚本。想改巡逻、施法或掉落，请修改怪物和技能配置。
