package org.ewsk.spectrummobs.integration

import org.bukkit.Bukkit
import org.bukkit.Location
import org.bukkit.entity.Entity
import org.bukkit.entity.Player
import org.bukkit.entity.LivingEntity
import org.bukkit.plugin.Plugin
import org.ewsk.spectrummobs.api.MobMechanics
import org.ewsk.spectrummobs.api.MobSelectors
import org.ewsk.spectrummobs.api.MobMechanics.Type
import org.ewsk.spectrummobs.api.TickingMobMechanics
import org.ewsk.spectrummobs.script.*
import java.util.UUID

internal class ExternalMechanics(private val onServerThread: () -> Boolean = Bukkit::isPrimaryThread) : TickingMobMechanics, MobSelectors {
    private class Entry(val owner: Plugin, val parameters: Map<String, Type>, val invoke: (RuntimeContext, LivingEntity, Map<String, Any>) -> Boolean) {
        val token = Any()
    }
    private val entries = linkedMapOf<String, Entry>()
    private class Selector(val owner: Plugin, val element: Type, val select: java.util.function.Function<LivingEntity, Collection<Entity>>)
    private val selectors = linkedMapOf<String, Selector>()

    override fun registerSelector(owner: Plugin, name: String, elementType: Type, select: java.util.function.Function<LivingEntity, Collection<Entity>>) {
        check(onServerThread())
        require(name.matches(Regex("targeter\\.[a-z][a-z0-9_]*\\.[a-z][a-z0-9_]*")))
        require(elementType == Type.ENTITY || elementType == Type.PLAYER)
        check(name !in selectors)
        ScriptApiRegistry.default().toBuilder().function(name, emptyList(), ScriptType.ListType(elementType.script()))
        selectors[name] = Selector(owner, elementType, select)
    }
    private class Active(val owner: Plugin, val name: String, val effect: TickingMobMechanics.Effect, val ctx: RuntimeContext, val key: String) {
        fun dispose() = ctx.effects.dispose(ctx.executionId, key)
    }
    private val active = linkedSetOf<Active>()

    override fun register(owner: Plugin, name: String, parameters: Map<String, Type>, handler: MobMechanics.Handler) {
        add(name, Entry(owner, parameters.toMap()) { _, caster, args -> handler.execute(caster, args) })
    }

    override fun registerTicking(owner: Plugin, name: String, parameters: Map<String, Type>, start: TickingMobMechanics.Start) {
        require(name.startsWith("mechanic.")) { "Ticking actions require the mechanic namespace: $name" }
        add(name, Entry(owner, parameters.toMap()) { ctx, caster, args ->
            val entry = entries[name]
            val effect = start.start(caster, args) ?: return@Entry false
            // A synchronous action (such as damage) can unregister the provider inside start().
            if (entries[name] !== entry) {
                effect.close()
                return@Entry false
            }
            val task = Active(owner, name, effect, ctx, "$name:${UUID.randomUUID()}")
            active.add(task)
            ctx.effects.register(ctx.executionId, task.key) {
                active.remove(task)
                effect.close()
            }
            task in active
        })
    }

    private fun add(name: String, entry: Entry) {
        check(onServerThread()) { "Mechanics must be registered on the server thread" }
        require((name.startsWith("mechanic.") || name.startsWith("condition.")) && name == name.lowercase()) {
            "Expected lowercase mechanic or condition namespace: $name"
        }
        val signature = entry.parameters.map { FunctionParameter(it.key, it.value.script()) }
        val registry = ScriptApiRegistry.default().toBuilder()
        entries.forEach { (id, existing) -> registry.function(id, existing.parameters.map { FunctionParameter(it.key, it.value.script()) }, ScriptType.Boolean) }
        registry.function(name, signature, ScriptType.Boolean)
        entries[name] = entry
    }

    override fun unregister(owner: Plugin) {
        check(onServerThread()) { "Mechanics must be unregistered on the server thread" }
        entries.values.removeAll { it.owner === owner }
        selectors.values.removeAll { it.owner === owner }
        active.filter { it.owner === owner }.forEach { it.dispose() }
    }

    fun tick() {
        if (active.isEmpty()) return
        for (task in active.toList()) {
            if (task !in active) continue
            val keep = try {
                task.owner.isEnabled && task.effect.tick()
            } catch (error: Exception) {
                task.owner.logger.log(java.util.logging.Level.WARNING, "${task.name} failed in ${task.ctx.skillId}", error)
                false
            }
            if (!keep) task.dispose()
        }
    }

    fun bind(base: ScriptApiBindings): ScriptApiBindings = base.toBuilder().apply {
        for ((name, selector) in selectors) {
            register(name, emptyList(), ScriptType.ListType(selector.element.script())) { ctx, _ ->
                val mob = ctx.resolveEntity(ctx.caster)?.origin as? LivingEntity
                val values = if (mob == null || selectors[name] !== selector || !selector.owner.isEnabled) emptyList() else
                    selector.select.apply(mob).asSequence()
                        .filter { it.world === mob.world && it.isValid && !it.isDead && (selector.element != Type.PLAYER || it is Player && it.isOnline) }
                        .distinctBy { it.uniqueId }.take(ctx.maxQueryTargets)
                        .mapNotNull { ctx.resolveEntity(RuntimeValue.EntityValue(it.uniqueId.toString(), origin = it)) }.toList()
                RuntimeValue.ListValue(values)
            }
        }
        for ((name, entry) in entries) {
            val token = entry.token
            register(name, entry.parameters.map { FunctionParameter(it.key, it.value.script()) }, ScriptType.Boolean) { ctx, args ->
                val current = entries[name]?.takeIf { it.token === token && it.owner.isEnabled }
                    ?: return@register RuntimeValue.BooleanValue(false)
                val caster = ctx.resolveEntity(ctx.caster)?.origin as? LivingEntity
                    ?: return@register RuntimeValue.BooleanValue(false)
                val values = linkedMapOf<String, Any>()
                current.parameters.keys.forEachIndexed { index, key ->
                    val raw = (args.find { it.name == key } ?: args.getOrNull(index)?.takeIf { it.name == null })?.value
                    values[key] = when (raw) {
                        is RuntimeValue.NumberValue -> raw.value
                        is RuntimeValue.TextValue -> raw.value
                        is RuntimeValue.BooleanValue -> raw.value
                        is RuntimeValue.DurationValue -> raw.ticks
                        is RuntimeValue.PositionValue -> {
                            if (raw.world != caster.world.name || !raw.x.isFinite() || !raw.y.isFinite() || !raw.z.isFinite()) return@register RuntimeValue.BooleanValue(false)
                            Location(caster.world, raw.x, raw.y, raw.z)
                        }
                        is RuntimeValue.ListValue -> raw.values.map { (it as RuntimeValue.TextValue).value }
                        else -> ctx.resolveEntity(raw ?: RuntimeValue.NullValue)?.origin ?: return@register RuntimeValue.BooleanValue(false)
                    }
                }
                RuntimeValue.BooleanValue(current.invoke(ctx, caster, values))
            }
        }
    }.build()

    private fun Type.script() = when (this) {
        Type.PLAYER -> ScriptType.Player
        Type.ENTITY -> ScriptType.Entity
        Type.STRING -> ScriptType.Text
        Type.BOOLEAN -> ScriptType.Boolean
        Type.NUMBER -> ScriptType.Number
        Type.DURATION -> ScriptType.Duration
        Type.STRING_LIST -> ScriptType.ListType(ScriptType.Text)
        Type.POSITION -> ScriptType.Position
    }
}
