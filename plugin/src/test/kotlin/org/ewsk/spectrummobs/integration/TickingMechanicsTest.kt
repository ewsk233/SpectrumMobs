package org.ewsk.spectrummobs.integration

import org.bukkit.entity.LivingEntity
import org.bukkit.plugin.Plugin
import org.ewsk.spectrummobs.api.MobMechanics.Type
import org.ewsk.spectrummobs.api.TickingMobMechanics
import org.ewsk.spectrummobs.script.*
import org.mockito.Mockito
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class TickingMechanicsTest {
    @Test
    fun effectOutlivesScriptAndClosesOnceOnCompletionCancellationOrUnregister() {
        val owner = Mockito.mock(Plugin::class.java)
        Mockito.`when`(owner.isEnabled).thenReturn(true)
        val caster = Mockito.mock(LivingEntity::class.java)
        val registry = ExternalMechanics { true }
        var ticks = 0
        var closes = 0
        registry.registerTicking(owner, "mechanic.test.pulse", mapOf("duration" to Type.DURATION)) { source, args ->
            assertEquals(caster, source)
            val duration = args.getValue("duration") as Long
            object : TickingMobMechanics.Effect {
                var elapsed = 0L
                override fun tick(): Boolean {
                    ticks++
                    return ++elapsed < duration
                }
                override fun close() { closes++ }
            }
        }
        val api = registry.bind(ScriptApiBindings.Builder(ScriptApiRegistry.empty()).build())
        val program = ScriptCompiler(api.signatures).compile("skill pulse { mechanic.test.pulse(2t) }")
        val skill = assertIs<CompilationResult.Success>(program).script.skills.single()
        val scheduler = SkillScheduler()
        fun cast() = assertIs<SkillStartResult.Started>(scheduler.start(skill, "mob",
            mapOf("caster" to RuntimeValue.EntityValue("mob", origin = caster)), api.actions)).execution.id.also {
            scheduler.tick()
            assertEquals(1, scheduler.effects.count(it))
        }
        val completed = cast()
        repeat(3) { registry.tick() }
        assertEquals(0, scheduler.effects.count(completed))
        assertEquals(2, ticks)
        assertEquals(1, closes)
        assertTrue(scheduler.cancel(cast()))
        registry.tick()
        assertEquals(2, closes)
        val disabled = cast()
        registry.unregister(owner)
        registry.tick()
        assertEquals(0, scheduler.effects.count(disabled))
        assertEquals(2, ticks)
        assertEquals(3, closes)
    }
}
