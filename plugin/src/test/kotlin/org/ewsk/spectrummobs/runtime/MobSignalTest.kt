package org.ewsk.spectrummobs.runtime

import org.bukkit.Location
import org.bukkit.NamespacedKey
import org.bukkit.World
import org.bukkit.entity.Entity
import org.bukkit.persistence.PersistentDataContainer
import org.bukkit.persistence.PersistentDataType
import org.ewsk.spectrummobs.config.MobConfigReloadResult
import org.ewsk.spectrummobs.config.MobConfigRepository
import org.ewsk.spectrummobs.mob.MobTriggerRouter
import org.ewsk.spectrummobs.script.RuntimeEvent
import org.ewsk.spectrummobs.script.RuntimeValue
import org.ewsk.spectrummobs.script.ScriptType
import org.ewsk.spectrummobs.skill.SkillFileRepository
import org.ewsk.spectrummobs.skill.SkillReloadResult
import org.mockito.Mockito.*
import java.nio.file.Files
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class MobSignalTest {
    @Test fun recipientsHandleTheSameSignalUsingTheirOwnDefinitionAndOriginalTarget() {
        val dir = Files.createTempDirectory("mob-signal").toFile()
        try {
            val scripts = dir.resolve("skills/demo").apply { mkdirs() }
            scripts.resolve("alert.sms").writeText("""skill alert { mechanic.skills.signal(target, "alarm", caster) }""")
            scripts.resolve("respond.sms").writeText("skill respond(value: Number) { mechanic.test.record(value) }")
            val observed = mutableListOf<Triple<String, String, Double>>()
            val runtime = SkillRuntimeService(SkillFileRepository(scripts.parentFile), projectileService = ProjectileService(),
                summonMob = { error("Unexpected summon") }, extendApi = {
                    register("mechanic.test.record", listOf(org.ewsk.spectrummobs.script.FunctionParameter("value", ScriptType.Number)), ScriptType.Unit) { ctx, args ->
                        observed += Triple((ctx.caster as RuntimeValue.EntityValue).id, (ctx.target as RuntimeValue.EntityValue).id,
                            (args.single().value as RuntimeValue.NumberValue).value)
                        RuntimeValue.UnitValue
                    }
                })
            assertIs<SkillReloadResult.Success>(runtime.reload())
            val mobs = dir.resolve("mobs").apply { mkdirs() }
            val world = mock(World::class.java)
            `when`(world.name).thenReturn("demo")
            `when`(world.uid).thenReturn(UUID.randomUUID())
            fun entity(id: String): Entity {
                val mob = mock(Entity::class.java)
                `when`(mob.uniqueId).thenReturn(UUID.randomUUID())
                `when`(mob.world).thenReturn(world)
                `when`(mob.location).thenReturn(Location(world, 0.0, 64.0, 0.0))
                `when`(mob.isValid).thenReturn(true)
                val tags = mock(PersistentDataContainer::class.java)
                `when`(mob.persistentDataContainer).thenReturn(tags)
                `when`(tags.get(NamespacedKey("spectrummobs", "mob_definition"), PersistentDataType.STRING)).thenReturn("demo:$id")
                return mob
            }
            val sender = entity("captain")
            val responders = listOf("scout", "healer").map(::entity)
            for ((i, name) in listOf("scout", "healer").withIndex()) mobs.resolve("$name.yml").writeText("""
                schema-version: 1
                id: demo:$name
                type: ZOMBIE
                events:
                  signal_alarm:
                    - skill: demo:respond
                      args: {value: ${i + 1}}
            """.trimIndent())
            val defs = MobConfigRepository(mobs, fileReader = { it.reader().use { reader -> org.yaml.snakeyaml.Yaml().load(reader) } })
            assertEquals(emptyList(), assertIs<MobConfigReloadResult.Success>(defs.reload(runtime::validateMobDefinition)).diagnostics)
            runtime.onSignal = MobTriggerRouter(defs, runtime)::signal
            for (mob in responders) {
                assertIs<SkillCastResult.Started>(runtime.cast("demo:alert", sender, mapOf("target" to runtime.runtimeEntity(mob))))
            }
            val events = (0L..3L).flatMap(runtime::tick)
            assertEquals(emptyList(), events.filterIsInstance<RuntimeEvent.Failed>())
            assertEquals(responders.mapIndexed { i, mob -> Triple(mob.uniqueId.toString(), sender.uniqueId.toString(), i + 1.0) }, observed)
        } finally { dir.deleteRecursively() }
    }
}
