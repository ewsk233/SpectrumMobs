# 遗文聚合体·缄言（可选示例）

缄言使用原版恼鬼作为本体、恼鬼作为文字碎片、潜影贝作为语法碑和句核。名称、技能和阶段由 [examples/manuscript](../examples/manuscript) 内的 YAML 和 `.sms` 定义，无需模型插件或资源包。主插件不绘制环绕文字，简化版也不再要求玩家凭文字旋向鉴别真假分身。

## 安装与验证

1. 将构建产物 `plugin/build/distributions/manuscript.zip` 内的 `mobs/`、`skills/` 合并到 `plugins/SpectrumMobs/`，保留原有目录层级。也可以从仓库复制同名目录。
2. 执行 `/spectrummobs reload`，检查诊断。`/spectrummobs mob list` 应能看到缄言本体以及 `manuscript_fragment`、`manuscript_pillar`、`manuscript_core` 三种召唤物。
3. 由玩家执行 `/spectrummobs mob spawn spectrum:manuscript_silence`。未安装该包的新服务器不会列出缄言。

## 战斗机制

- **校订**：施法者按威胁目标悬浮，使用有直线预警的断章射线、范围爆炸和追踪投射物。文字碎片存活时，本体获得减伤。
- **现实重写（70% 血量）**：语法碑出现时显示提示；摧毁同一批语法碑可在技能结算时使本体短暂易伤。
- **终焉篇章（35% 血量）**：终章生成三枚句核并提示玩家限时击破。完整击破使本体易伤，未击破则造成范围伤害与击退。批次生成不完整时，脚本回收已生成的成员，不启动倒计时，也不奖惩。另一只缄言的核心、超时及程序清理都不会被计为击破。

## 从旧版升级

先备份服务器上修改过的怪物和脚本，结束正在进行的旧版战斗，停服更换 JAR 后完整重启。旧版生成的文字展示实体不持久化，无需清理世界中的其他展示实体。

保留缄言时，用新版包对照更新原 `mobs/manuscript_*.yml` 和 `skills/spectrum/manuscript_*.sms`。移出加载目录的废弃文件有 `manuscript_echo.yml`、`manuscript_false_manuscript.sms`、`manuscript_echo_hit.sms`、`manuscript_echo_destroyed.sms`；自定义技能若引用了它们，也应一起修改。取消伪本对应的事件、周期和规则，去掉旧 `model.provider: display` 配置。完整包已包含这些修改。

不再使用缄言时，仅把原示例的怪物和技能文件移出加载目录，不必清空 `mobs/`、`skills/`。插件不会替服主删除或覆盖自定义内容。
