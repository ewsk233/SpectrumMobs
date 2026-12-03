package org.ewsk.spectrummobs.runtime

import org.ewsk.spectrummobs.script.RuntimeValue
import org.ewsk.spectrummobs.script.ScriptApiRegistry
import org.ewsk.spectrummobs.script.ScriptType
import org.ewsk.spectrummobs.script.RuntimeActionRegistry
import org.ewsk.spectrummobs.script.RuntimeEvent
import org.ewsk.spectrummobs.script.SkillScheduler
import org.ewsk.spectrummobs.script.SkillStartResult
import org.ewsk.spectrummobs.script.TypedSkill
import org.ewsk.spectrummobs.config.MobConfigReloadResult
import org.ewsk.spectrummobs.config.MobConfigRepository
import org.ewsk.spectrummobs.core.ResourceId
import org.ewsk.spectrummobs.skill.SkillFileRepository
import org.ewsk.spectrummobs.skill.SkillReloadResult
import org.ewsk.spectrummobs.skill.SkillSnapshot
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertFailsWith
import org.bukkit.plugin.Plugin
import org.ewsk.spectrummobs.api.MobMechanics.Type
import org.ewsk.spectrummobs.integration.ExternalMechanics
import org.mockito.Mockito.mock

internal val agentArsenalSignatures = mapOf(
    "condition.arsenal.clear_shot" to mapOf("target" to Type.PLAYER),
    "condition.arsenal.magazine_empty" to emptyMap(),
    "mechanic.arsenal.blink_to_shot" to linkedMapOf("target" to Type.PLAYER, "distance" to Type.NUMBER),
    "mechanic.arsenal.blink_to_nearby_shot" to linkedMapOf("target" to Type.PLAYER, "distance" to Type.NUMBER),
    "mechanic.arsenal.equip" to linkedMapOf("gun" to Type.STRING, "reserve" to Type.NUMBER),
    "mechanic.arsenal.equip_with" to linkedMapOf("gun" to Type.STRING, "reserve" to Type.NUMBER, "attachments" to Type.STRING_LIST),
    "mechanic.arsenal.fire" to mapOf("target" to Type.PLAYER),
    "mechanic.arsenal.aim" to mapOf("enabled" to Type.BOOLEAN),
    "mechanic.arsenal.infinite_reserve" to mapOf("enabled" to Type.BOOLEAN),
    "mechanic.arsenal.ammo_tier" to mapOf("tier" to Type.NUMBER),
    "mechanic.arsenal.armor_tier" to linkedMapOf("slot" to Type.STRING, "tier" to Type.NUMBER),
    "mechanic.arsenal.reload" to emptyMap()
)

class SkillRuntimeApiTest {
    @Test
    fun agentSkillsCompileUsingOnlyPublicMechanicsAndRejectDuplicateOwners() {
        val skills = java.io.File(requireNotNull(javaClass.getResource("/examples/matrix-agent/skills")).toURI())
        val runtime = SkillRuntimeService(SkillFileRepository(skills), projectileService = ProjectileService(),
            summonMob = { error("No summon expected") })
        val owner = mock(Plugin::class.java)
        val other = mock(Plugin::class.java)
        val registry = ExternalMechanics { true }
        agentArsenalSignatures.forEach { (name, parameters) -> registry.register(owner, name, parameters) { _, _ -> true } }
        registry.registerTicking(owner, "mechanic.arsenal.auto_fire", linkedMapOf("target" to Type.PLAYER, "duration" to Type.DURATION)) { _, _ -> null }
        assertFailsWith<IllegalStateException> { registry.register(other, "mechanic.arsenal.reload", emptyMap()) { _, _ -> false } }
        registry.unregister(other)
        runtime.externalBindings = registry::bind
        val result = assertIs<SkillReloadResult.Success>(runtime.reload())
        assertEquals(emptyList(), result.diagnostics)
        assertEquals(7, result.snapshot.skills.size)
        val rifle = result.snapshot
        assertEquals(listOf("fire@16"), runRifle(rifle, visible = true))
        assertEquals(listOf("blink10@8", "blink5@8", "fire@24"), runRifle(rifle, visible = false, safeRadius = 5))
        assertEquals(listOf("blink10@8", "blink5@8", "near2@8", "fire@24"), runRifle(rifle, visible = false, safeRadius = 2))
        assertEquals(listOf("blink10@8", "blink5@8", "near2@8"), runRifle(rifle, visible = false))
        assertEquals(emptyList(), runRifle(rifle, visible = false, leaveAt = 8))
        assertEquals(listOf("blink10@8"), runRifle(rifle, visible = false, safeRadius = 10, leaveAt = 24))
        // Smith is an optional raid pack. Both entry points use the same YAML and skill signatures.
        registry.registerSelector(other, "targeter.encounters.members", Type.ENTITY) { emptyList() }
        registry.registerSelector(other, "targeter.encounters.players", Type.PLAYER) { emptyList() }
        val groupActions = mapOf(
            "mechanic.encounters.begin" to emptyMap(), "mechanic.encounters.clear_members" to emptyMap(),
            "mechanic.encounters.clear_channel" to emptyMap(), "mechanic.encounters.reset_round" to emptyMap(),
            "condition.encounters.ready" to emptyMap(), "mechanic.arsenal.stop_fire" to emptyMap(),
            "condition.encounters.can_attack" to mapOf("target" to Type.PLAYER),
            "condition.encounters.participant" to mapOf("target" to Type.PLAYER),
            "mechanic.encounters.reinforce" to linkedMapOf("base" to Type.NUMBER, "extra" to Type.NUMBER, "cap" to Type.NUMBER, "max_new" to Type.NUMBER, "respect_losses" to Type.BOOLEAN),
            "mechanic.encounters.hold" to mapOf("duration" to Type.DURATION),
            "mechanic.encounters.channel" to mapOf("receiver" to Type.ENTITY),
            "condition.encounters.intact" to mapOf("damage" to Type.NUMBER),
            "mechanic.encounters.transfer" to mapOf("damage" to Type.NUMBER),
            "mechanic.encounters.reserve" to linkedMapOf("target" to Type.PLAYER, "limit" to Type.NUMBER),
            "mechanic.encounters.link" to linkedMapOf("first" to Type.ENTITY, "second" to Type.ENTITY),
            "mechanic.encounters.consume_visits" to linkedMapOf("target" to Type.PLAYER, "count" to Type.NUMBER),
            "mechanic.arsenal.blink_to_point" to linkedMapOf("target" to Type.PLAYER, "feet" to Type.POSITION, "distance" to Type.NUMBER),
            "mechanic.arsenal.lock_point" to linkedMapOf("target" to Type.PLAYER, "feet" to Type.POSITION, "lateral_offset" to Type.NUMBER),
            "mechanic.arsenal.auto_fire_locked" to linkedMapOf("target" to Type.PLAYER, "duration" to Type.DURATION)
        )
        groupActions.forEach { (name, parameters) -> registry.register(other, name, parameters) { _, _ -> true } }
        val smithPack = java.io.File(requireNotNull(javaClass.getResource("/examples/agent-smith")).toURI())
        val smith = SkillRuntimeService(SkillFileRepository(smithPack.resolve("skills")), projectileService = ProjectileService(),
            summonMob = { error("Compilation must not spawn mobs") })
        smith.externalBindings = registry::bind
        val scripts = assertIs<SkillReloadResult.Success>(smith.reload())
        assertEquals(emptyList(), scripts.diagnostics)
        val burst = requireNotNull(scripts.snapshot.find("matrix:smith_burst"))
        val pursuit = requireNotNull(scripts.snapshot.find("matrix:smith_pursuit"))
        assertEquals(listOf(2, 4), pursuitReloads(pursuit, 10, emptySet()))
        assertEquals(listOf(1, 2, 3, 4, 5), pursuitReloads(pursuit, 1, emptySet()))
        assertEquals(listOf(1, 2, 3, 4, 5), pursuitReloads(pursuit, 1, emptySet()))
        assertEquals(listOf("lock:8.0:0.0@8", "fire@38"), runVolley(burst, spare = false))
        assertEquals(listOf("lock:0.0:0.0@8", "fire@38"), runVolley(burst, spare = true))
        assertEquals(listOf("lock:0.0:2.8@8", "fire@38"), runVolley(burst, spare = true, moved = 0.0))
        assertEquals(listOf("lock:8.0:0.0@8"), runVolley(burst, spare = false, breakAt = 38))
        assertEquals(listOf("lock:8.0:0.0@8"), runVolley(burst, spare = false, leaveAt = 20))
        val definitions = MobConfigRepository(smithPack.resolve("mobs"), fileReader = { file ->
            file.reader().use { org.yaml.snakeyaml.Yaml().load(it) }
        })
        val loaded = assertIs<MobConfigReloadResult.Success>(definitions.reload(smith::validateMobDefinition))
        assertEquals(emptyList(), loaded.diagnostics)
        assertEquals(setOf("matrix:smith", "matrix:smith_host"), loaded.snapshot.definitions.keys.map { it.toString() }.toSet())
        registry.unregister(owner)
        assertIs<SkillReloadResult.Failure>(runtime.reload())
    }

    private fun pursuitReloads(skill: TypedSkill, capacity: Int, rejected: Set<Int>): List<Int> {
        val scheduler = SkillScheduler()
        val actions = RuntimeActionRegistry()
        val victim = RuntimeValue.EntityValue("player", RuntimeValue.EntityKind.PLAYER)
        var magazine = capacity
        var round = 0
        val reloads = mutableListOf<Int>()
        actions.register("targeter.encounters.players") { _, _ -> RuntimeValue.ListValue(listOf(victim)) }
        for (name in listOf("condition.encounters.can_attack", "condition.arsenal.clear_shot", "mechanic.arsenal.aim"))
            actions.register(name) { _, _ -> RuntimeValue.BooleanValue(true) }
        actions.register("condition.distanceBelow") { _, _ -> RuntimeValue.BooleanValue(false) }
        actions.register("mechanic.arsenal.fire") { _, _ ->
            val fired = magazine > 0 && round !in rejected
            if (fired) magazine--
            RuntimeValue.BooleanValue(fired)
        }
        actions.register("condition.arsenal.magazine_empty") { _, _ -> RuntimeValue.BooleanValue(magazine == 0) }
        actions.register("mechanic.arsenal.reload") { _, _ ->
            reloads += round
            magazine = capacity
            RuntimeValue.BooleanValue(true)
        }
        for (name in listOf("increment", "get", "set")) actions.register("state.$name") { ctx, args ->
            val key = (args[0].value as RuntimeValue.TextValue).value
            val old = (ctx.stateValue(key) as? RuntimeValue.NumberValue)?.value ?: 0.0
            when (name) {
                "get" -> RuntimeValue.NumberValue(old)
                "set" -> { ctx.setStateValue(key, args[1].value); RuntimeValue.UnitValue }
                else -> RuntimeValue.NumberValue(old + (args[1].value as RuntimeValue.NumberValue).value).also { ctx.setStateValue(key, it) }
            }
        }
        repeat(5) {
            round++
            assertIs<SkillStartResult.Started>(scheduler.start(skill, "boss", mapOf("phase" to RuntimeValue.TextValue("contact")), actions))
            val tick = round * 50L
            assertEquals(emptyList(), (tick until tick + 50).flatMap(scheduler::tick).filterIsInstance<RuntimeEvent.Failed>())
        }
        return reloads
    }

    private fun runVolley(skill: TypedSkill, spare: Boolean, breakAt: Long = 200, leaveAt: Long = 200, moved: Double = 8.0): List<String> {
        val actions = RuntimeActionRegistry()
        val observed = mutableListOf<String>()
        val start = RuntimeValue.PositionValue(0.0, 64.0, 0.0, "raid")
        val victim = RuntimeValue.EntityValue("player", RuntimeValue.EntityKind.PLAYER, position = start)
        actions.register("targeter.target") { _, _ -> victim.copy(position = start.copy(x = moved)) }
        actions.register("position.within") { _, args ->
            RuntimeValue.BooleanValue(org.ewsk.spectrummobs.script.RuntimeTargeting.distanceSquared(
                args[0].value as RuntimeValue.PositionValue, args[1].value as RuntimeValue.PositionValue
            ) <= 2.25)
        }
        actions.register("condition.encounters.participant") { ctx, _ -> RuntimeValue.BooleanValue(ctx.currentTick < leaveAt) }
        actions.register("condition.encounters.ready") { ctx, _ -> RuntimeValue.BooleanValue(ctx.currentTick < breakAt) }
        actions.register("mechanic.arsenal.lock_point") { ctx, args ->
            val point = args[1].value as RuntimeValue.PositionValue
            val offset = args[2].value as RuntimeValue.NumberValue
            observed += "lock:${point.x}:${offset.value}@${ctx.currentTick}"
            RuntimeValue.BooleanValue(true)
        }
        actions.register("mechanic.arsenal.auto_fire_locked") { ctx, _ ->
            observed += "fire@${ctx.currentTick}"
            RuntimeValue.BooleanValue(true)
        }
        for (name in listOf("aim", "stop_fire", "reload"))
            actions.register("mechanic.arsenal.$name") { _, _ -> RuntimeValue.BooleanValue(true) }
        val scheduler = SkillScheduler()
        assertIs<SkillStartResult.Started>(scheduler.start(skill, "guard", mapOf("target" to victim), actions,
            arguments = mapOf("victim" to victim, "spare" to RuntimeValue.BooleanValue(spare))))
        val outcomes = (0L..120L).flatMap(scheduler::tick)
        assertEquals(emptyList(), outcomes.filterIsInstance<RuntimeEvent.Failed>())
        assertEquals(1, outcomes.filterIsInstance<RuntimeEvent.Completed>().size)
        return observed
    }

    private fun runRifle(snapshot: SkillSnapshot, visible: Boolean, safeRadius: Int = 0, leaveAt: Long = Long.MAX_VALUE): List<String> {
        val actions = RuntimeActionRegistry()
        val events = mutableListOf<String>()
        val position = RuntimeValue.PositionValue(0.0, 64.0, 0.0, "raid")
        val caster = RuntimeValue.EntityValue("agent", position = position)
        val victim = RuntimeValue.EntityValue("player", RuntimeValue.EntityKind.PLAYER, position = position)
        var hasSight = visible
        actions.register("targeter.players.nearestCombat") { _, _ -> victim }
        actions.register("targeter.players.combatSource") { _, _ -> RuntimeValue.NullValue }
        actions.register("targeter.memory.entity") { _, _ -> RuntimeValue.NullValue }
        actions.register("condition.memory.matches") { _, _ -> RuntimeValue.BooleanValue(false) }
        actions.register("targeter.self") { _, _ -> caster }
        actions.register("condition.isCombatPlayer") { ctx, _ -> RuntimeValue.BooleanValue(ctx.currentTick < leaveAt) }
        actions.register("condition.distanceBelow") { _, _ -> RuntimeValue.BooleanValue(true) }
        actions.register("condition.arsenal.clear_shot") { _, _ -> RuntimeValue.BooleanValue(hasSight) }
        actions.register("mechanic.arsenal.blink_to_shot") { ctx, args ->
            val radius = (args[1].value as RuntimeValue.NumberValue).value.toInt()
            events += "blink$radius@${ctx.currentTick}"
            hasSight = radius == safeRadius
            RuntimeValue.BooleanValue(hasSight)
        }
        actions.register("mechanic.arsenal.auto_fire") { ctx, _ ->
            events += "fire@${ctx.currentTick}"
            RuntimeValue.BooleanValue(true)
        }
        actions.register("mechanic.arsenal.blink_to_nearby_shot") { ctx, args ->
            val radius = (args[1].value as RuntimeValue.NumberValue).value.toInt()
            events += "near$radius@${ctx.currentTick}"
            hasSight = radius == safeRadius
            RuntimeValue.BooleanValue(hasSight)
        }
        for (name in listOf("actionbar.show", "sound.play", "particles.circle")) {
            actions.register("mechanic.$name") { _, _ -> RuntimeValue.UnitValue }
        }
        for (name in listOf("aim", "infinite_reserve", "reload")) {
            actions.register("mechanic.arsenal.$name") { _, _ -> RuntimeValue.BooleanValue(true) }
        }
        val scheduler = SkillScheduler()
        val id = "matrix:contain_intruder"
        assertIs<SkillStartResult.Started>(scheduler.start(requireNotNull(snapshot.find(id)), "agent", mapOf("caster" to caster), actions,
            ruleFunctions = snapshot.rulesBySkill.getValue(requireNotNull(ResourceId.parse(id)))))
        val outcomes = (0L..85L).flatMap { scheduler.tick(it) }
        assertEquals(emptyList(), outcomes.filterIsInstance<RuntimeEvent.Failed>())
        assertEquals(1, outcomes.filterIsInstance<RuntimeEvent.Completed>().size)
        return events
    }

    @Test
    fun platformBindsEveryDeclaredApiAndCompilesExtensionsDuringReload() {
        val directory = Files.createTempDirectory("spectrum-api-bindings-").toFile()
        try {
            val skillFile = directory.resolve("extension.sms")
            skillFile.writeText("skill extension { mechanic.test.mark() }\n")
            val runtime = SkillRuntimeService(
                SkillFileRepository(directory),
                projectileService = ProjectileService(),
                summonMob = { org.ewsk.spectrummobs.mob.MobSpawnResult.Failed("Summoning disabled", org.ewsk.spectrummobs.core.OperationCode.CAPACITY) },
                extendApi = {
                    register("mechanic.test.mark", emptyList(), ScriptType.Unit) { _, _ -> RuntimeValue.UnitValue }
                }
            )
            assertEquals(ScriptApiRegistry.default().names + "mechanic.test.mark", runtime.scriptApi.actions.names)
            val result = assertIs<SkillReloadResult.Success>(runtime.reload())
            assertEquals(1, result.snapshot.skills.size)
            assertEquals(emptyList(), result.diagnostics)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun mobValidationRejectsMissingSkillsAndKeepsValidDefinitions() {
        val skills = Files.createTempDirectory("spectrum-validation-skills-").toFile()
        val mobs = Files.createTempDirectory("spectrum-validation-mobs-").toFile()
        try {
            skills.resolve("spectrum/valid.sms").apply {
                parentFile.mkdirs()
                writeText("skill valid { wait 1t }")
            }
            val runtime = SkillRuntimeService(
                SkillFileRepository(skills),
                projectileService = ProjectileService(),
                summonMob = { org.ewsk.spectrummobs.mob.MobSpawnResult.Failed("Summoning disabled", org.ewsk.spectrummobs.core.OperationCode.CAPACITY) }
            )
            assertIs<SkillReloadResult.Success>(runtime.reload())
            mobs.resolve("valid.yml").writeText("valid")
            mobs.resolve("invalid.yml").writeText("invalid")
            val repository = MobConfigRepository(mobs, fileReader = { file ->
                if (file.name == "valid.yml") {
                    mapOf("schema-version" to 1, "id" to "spectrum:valid_mob", "type" to "ZOMBIE", "events" to mapOf("spawn" to listOf("spectrum:valid")))
                } else {
                    mapOf("schema-version" to 1, "id" to "spectrum:invalid_mob", "type" to "ZOMBIE", "events" to mapOf("spawn" to listOf("spectrum:missing")))
                }
            })
            val result = assertIs<MobConfigReloadResult.Success>(repository.reload(runtime::validateMobDefinition))
            assertEquals(setOf("spectrum:valid_mob"), result.snapshot.definitions.keys.map { it.toString() }.toSet())
            assertEquals(1, result.diagnostics.count { it.path.startsWith("events.spawn") })
        } finally {
            skills.deleteRecursively()
            mobs.deleteRecursively()
        }
    }

    @Test
    fun bundledRuleContractsValidateForMobFields() {
        val skills = java.io.File(requireNotNull(javaClass.getResource("/examples/magma-lord/skills")).toURI())
        val mobs = Files.createTempDirectory("spectrum-rule-contract-mobs-").toFile()
        try {
            val runtime = SkillRuntimeService(
                SkillFileRepository(skills),
                projectileService = ProjectileService(),
                summonMob = { org.ewsk.spectrummobs.mob.MobSpawnResult.Failed("Summoning disabled", org.ewsk.spectrummobs.core.OperationCode.CAPACITY) }
            )
            val reload = assertIs<SkillReloadResult.Success>(runtime.reload())
            assertEquals(emptyList(), reload.diagnostics)
            mobs.resolve("boss.yml").writeText("boss")
            val repository = MobConfigRepository(mobs, fileReader = {
                mapOf(
                    "schema-version" to 1,
                    "id" to "spectrum:boss",
                    "type" to "WITHER_SKELETON",
                    "behavior" to mapOf("skill" to "spectrum:magma_lord_behavior", "period" to "10t"),
                    "target-rules" to mapOf("threat" to "spectrum:combat.select_threat"),
                    "damage-rules" to mapOf("incoming" to "spectrum:combat.incoming", "outgoing" to "spectrum:combat.outgoing"),
                    "drops" to listOf(mapOf("material" to "MAGMA_CREAM", "amount" to 1, "chance" to 1.0, "rule" to "spectrum:combat.drop_multiplier"))
                )
            })
            val result = assertIs<MobConfigReloadResult.Success>(repository.reload(runtime::validateMobDefinition))
            assertEquals(emptyList(), result.diagnostics)
        } finally {
            mobs.deleteRecursively()
        }
    }

}
