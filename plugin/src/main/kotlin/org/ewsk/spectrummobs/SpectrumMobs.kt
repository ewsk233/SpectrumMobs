package org.ewsk.spectrummobs

import org.ewsk.spectrummobs.config.MobConfigReloadResult
import org.ewsk.spectrummobs.config.MobConfigRepository
import org.ewsk.spectrummobs.config.SpawnerRepository
import org.ewsk.spectrummobs.spawner.SpawnerService
import org.ewsk.spectrummobs.runtime.SkillRuntimeService
import org.ewsk.spectrummobs.runtime.ProjectileService
import org.ewsk.spectrummobs.skill.SkillFileRepository
import org.ewsk.spectrummobs.skill.SkillReloadResult
import org.ewsk.spectrummobs.mob.MobService
import org.ewsk.spectrummobs.mob.MobSpawnResult
import org.ewsk.spectrummobs.mob.MobTriggerRouter
import org.ewsk.spectrummobs.mob.MobIntervalService
import org.ewsk.spectrummobs.mob.MobBossBarService
import org.ewsk.spectrummobs.mob.MobThreatService
import org.ewsk.spectrummobs.mob.MobMovementService
import org.ewsk.spectrummobs.runtime.RuntimeLifecyclePolicy
import org.ewsk.spectrummobs.runtime.RuntimePolicyLoader
import org.ewsk.spectrummobs.command.CommandPolicy
import org.ewsk.spectrummobs.command.CommandPolicyLoader
import org.ewsk.spectrummobs.integration.MobIntegrationFailure
import org.ewsk.spectrummobs.integration.ExternalMechanics
import org.ewsk.spectrummobs.integration.BukkitMobApi
import org.ewsk.spectrummobs.api.MobMechanics
import org.ewsk.spectrummobs.api.MobPlacement
import org.ewsk.spectrummobs.spawner.SpawnerGround
import org.ewsk.spectrummobs.api.SpectrumMobsAPI
import org.bukkit.event.server.PluginDisableEvent
import org.bukkit.plugin.ServicePriority
import taboolib.common.platform.event.SubscribeEvent
import taboolib.platform.BukkitPlugin
import org.ewsk.spectrummobs.i18n.SpectrumMobsI18n
import org.ewsk.spectrummobs.script.ScriptApiBindings
import org.ewsk.spectrummobs.script.RuntimeValue
import taboolib.common.platform.Platform
import taboolib.common.platform.Plugin
import taboolib.common.platform.function.getDataFolder
import taboolib.common.platform.function.pluginVersion
import taboolib.common.platform.function.submit
import taboolib.common.platform.function.releaseResourceFolder
import taboolib.common.platform.service.PlatformExecutor
import taboolib.module.metrics.Metrics
import java.io.File

object SpectrumMobs : Plugin() {
    private val mechanics = ExternalMechanics()
    private val owner get() = BukkitPlugin.getProvidingPlugin(SpectrumMobs::class.java)

    override fun onLoad() {
        owner.server.servicesManager.register(MobMechanics::class.java, mechanics, owner, ServicePriority.Normal)
        owner.server.servicesManager.register(MobPlacement::class.java, SpawnerGround, owner, ServicePriority.Normal)
    }

    @SubscribeEvent
    private fun onProviderDisable(event: PluginDisableEvent) {
        mechanics.unregister(event.plugin)
    }
    lateinit var mobConfigs: MobConfigRepository
        private set
    lateinit var skillRuntime: SkillRuntimeService
        private set
    lateinit var projectiles: ProjectileService
        private set
    lateinit var mobService: MobService
        private set
    internal lateinit var spawners: SpawnerService
        private set
    internal fun spawnersIfReady() = if (::spawners.isInitialized) spawners else null
    lateinit var mobIntervals: MobIntervalService
        private set
    lateinit var mobBossBars: MobBossBarService
        private set
    lateinit var mobTriggers: MobTriggerRouter
        private set
    lateinit var mobThreats: MobThreatService
        private set
    lateinit var mobMovement: MobMovementService
        private set
    lateinit var lifecyclePolicy: RuntimeLifecyclePolicy
        private set
    lateinit var commandPolicy: CommandPolicy
        private set
    private var runtimeTask: PlatformExecutor.PlatformTask? = null
    private var runtimeTick: Long = 0
    private val scriptApiExtensions = mutableListOf<ScriptApiBindings.Builder.() -> Unit>()

    fun currentRuntimeTick(): Long = runtimeTick

    /** 扩展插件在主线程注册；启用后追加 API 需要 reload 才会重新编译现有脚本。 */
    fun registerScriptApi(configure: ScriptApiBindings.Builder.() -> Unit) {
        if (::skillRuntime.isInitialized) {
            skillRuntime.registerApi(configure)
        } else {
            scriptApiExtensions += configure
        }
    }

    override fun onEnable() {
        releaseResourceFolder("mobs")
        releaseResourceFolder("skills")
        val dataFolder = getDataFolder()
        ensureResource("config.yml", File(dataFolder, "config.yml"))
        SpectrumMobsI18n.configure(File(dataFolder, "config.yml"))
        lifecyclePolicy = RuntimePolicyLoader.load(File(dataFolder, "config.yml"))
        val runtimeLimits = RuntimePolicyLoader.loadLimits(File(dataFolder, "config.yml"))
        val debugPolicy = RuntimePolicyLoader.loadDebug(File(dataFolder, "config.yml"))
        val commandPolicyResult = CommandPolicyLoader.load(File(dataFolder, "config.yml"))
        commandPolicy = commandPolicyResult.policy
        commandPolicyResult.diagnostics.forEach { SpectrumMobsI18n.log("error-command-policy-diagnostic", it) }
        if (commandPolicy.allowRaw) {
            SpectrumMobsI18n.log("warning-raw-command-enabled")
        }
        projectiles = ProjectileService(runtimeLimits.maxActiveProjectiles)
        projectiles.cleanupOrphans()
        mobConfigs = MobConfigRepository(File(dataFolder, "mobs"))
        mobThreats = MobThreatService()
        mobMovement = MobMovementService(mobConfigs) { owner -> mobThreats.top(owner) }
        skillRuntime = SkillRuntimeService(
            SkillFileRepository(File(dataFolder, "skills")),
            limits = runtimeLimits,
            lifecyclePolicy = lifecyclePolicy,
            commandPolicy = commandPolicy,
            traceSkills = debugPolicy.traceSkills,
            projectileService = projectiles,
            summonMob = { request ->
                mobService.summon(request.owner, request.id, request.location, request.batchId, request.executionId, request.tag)
            },
            threatTop = ::selectThreatTarget,
            threatList = { owner -> mobThreats.entries(owner).map { it.first } },
            threatAmount = mobThreats::amount,
            threatAdd = { owner, target, amount -> mobThreats.add(owner, target, amount, runtimeTick) },
            threatSet = { owner, target, amount -> mobThreats.set(owner, target, amount, runtimeTick) },
            threatRemove = mobThreats::remove,
            threatClear = mobThreats::clear,
            extendApi = {
                scriptApiExtensions.forEach { it.invoke(this) }
            }
        )
        skillRuntime.externalBindings = mechanics::bind
        mobTriggers = MobTriggerRouter(mobConfigs, skillRuntime, debugPolicy.traceSkills)
        skillRuntime.onSignal = mobTriggers::signal
        mobIntervals = MobIntervalService(mobConfigs, mobTriggers)
        mobBossBars = MobBossBarService(mobConfigs)
        mobService = MobService(mobConfigs) { entity ->
            mobMovement.register(entity)
            mobIntervals.register(entity, runtimeTick)
            mobBossBars.register(entity, runtimeTick)
            mobTriggers.trigger("spawn", entity)
        }
        when (val result = skillRuntime.reload()) {
            is SkillReloadResult.Success -> {
                SpectrumMobsI18n.log("info-skills-loaded", result.snapshot.skills.size)
                result.diagnostics.forEach(SpectrumMobsI18n::logScriptDiagnostic)
            }
            is SkillReloadResult.Failure -> {
                SpectrumMobsI18n.log("error-skills-load-failed")
                result.diagnostics.forEach(SpectrumMobsI18n::logScriptDiagnostic)
            }
        }
        when (val result = mobConfigs.reload(skillRuntime::validateMobDefinition)) {
            is MobConfigReloadResult.Success -> {
                SpectrumMobsI18n.log("info-mobs-loaded", result.snapshot.definitions.size)
                result.diagnostics.forEach(SpectrumMobsI18n::logConfigurationDiagnostic)
            }
            is MobConfigReloadResult.Failure -> {
                SpectrumMobsI18n.log("error-mobs-load-failed")
                result.diagnostics.forEach(SpectrumMobsI18n::logConfigurationDiagnostic)
            }
        }
        spawners = SpawnerService(SpawnerRepository(File(dataFolder, "spawners")), mobService, File(dataFolder, "spawner-state.dat"))
        val spawnerReload = spawners.reload(mobConfigs.current())
        spawnerReload.diagnostics.forEach(SpectrumMobsI18n::logConfigurationDiagnostic)
        SpectrumMobsI18n.log("info-spawners-loaded", spawners.ids().size)
        org.bukkit.Bukkit.getWorlds().flatMap { it.entities }.forEach {
            skillRuntime.summons.cleanupOrphan(it)
            spawners.loaded(it)
        }
        mobIntervals.registerLoaded(runtimeTick)
        mobBossBars.registerLoaded(runtimeTick)
        mobMovement.registerLoaded()
        runtimeTask = submit(period = 1) {
            runtimeTick++
            spawners.tick(runtimeTick)
            mobThreats.decay(runtimeTick)
            mobMovement.tick(runtimeTick)
            mobIntervals.tick(runtimeTick)
            mobBossBars.tick(runtimeTick)
            mechanics.tick()
            skillRuntime.tick(runtimeTick).forEach { event ->
                if (event is org.ewsk.spectrummobs.script.RuntimeEvent.Failed) {
                    SpectrumMobsI18n.log("error-runtime-execution", event.executionId, event.message)
                }
                if (event is org.ewsk.spectrummobs.script.RuntimeEvent.EffectCleanupFailed) {
                    SpectrumMobsI18n.log("error-runtime-effect-cleanup", event.executionId, event.effectKey, event.message)
                }
            }
        }
        owner.server.servicesManager.register(SpectrumMobsAPI::class.java, BukkitMobApi(mobConfigs, mobService), owner, ServicePriority.Normal)
        Metrics(35234, pluginVersion, Platform.BUKKIT)
        SpectrumMobsI18n.log("info-plugin-enabled")
    }

    override fun onDisable() {
        runtimeTask?.cancel()
        if (::spawners.isInitialized) spawners.close()
        if (::projectiles.isInitialized) projectiles.clear()
        if (::mobThreats.isInitialized) mobThreats.clearAll()
        if (::mobMovement.isInitialized) mobMovement.clear()
        if (::mobBossBars.isInitialized) mobBossBars.clear()
        if (::skillRuntime.isInitialized) {
            skillRuntime.clearBossBars()
            skillRuntime.cancelAll("Plugin disabled")
        }
        SpectrumMobsI18n.log("info-plugin-disabled")
    }

    fun reportIntegrationFailures(failures: List<MobIntegrationFailure>) {
        failures.forEach { failure ->
            SpectrumMobsI18n.log(
                "error-integration-failed",
                failure.integrationId,
                failure.error.message ?: failure.error.javaClass.simpleName
            )
        }
    }

    /** 先读取纯 UUID 威胁表，再按怪物 YAML 的 target-rules.threat 交给 Typed fn 选择。 */
    private fun selectThreatTarget(owner: org.bukkit.entity.Entity): org.bukkit.entity.Entity? {
        val candidates = mobThreats.entries(owner).map { it.first }
        if (candidates.isEmpty()) return null
        val definition = mobConfigs.current().find(org.ewsk.spectrummobs.mob.MobIdentity.definitionId(owner) ?: return candidates.first())
        val rule = definition?.targetRules?.get("threat") ?: return candidates.first()
        val candidateValues = RuntimeValue.ListValue(candidates.map(skillRuntime::runtimeEntity))
        val variables = mapOf(
            "caster" to skillRuntime.runtimeEntity(owner),
            "target" to skillRuntime.runtimeEntity(candidates.first())
        )
        val result = runCatching {
            skillRuntime.evaluateRule(rule.toString(), variables, mapOf("candidates" to candidateValues))
                ?: throw IllegalArgumentException("Rule not found: $rule")
        }.onFailure {
            SpectrumMobsI18n.log("error-rule-evaluation", rule, it.message ?: it.javaClass.simpleName)
        }.getOrNull()
        val selected = (result as? RuntimeValue.EntityValue)?.origin as? org.bukkit.entity.Entity
        return selected?.takeIf { entity -> candidates.any { it.uniqueId == entity.uniqueId } }
            ?: candidates.first()
    }

    private fun ensureResource(path: String, target: File) {
        if (target.exists()) return
        target.parentFile.mkdirs()
        SpectrumMobs::class.java.classLoader.getResourceAsStream(path)?.use { input ->
            target.outputStream().use { output -> input.copyTo(output) }
        }
    }

}
