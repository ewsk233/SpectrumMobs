package org.ewsk.spectrummobs.mob

import org.bukkit.Bukkit
import org.bukkit.entity.Entity
import org.bukkit.entity.Mob
import org.bukkit.util.Vector
import org.ewsk.spectrummobs.config.MobConfigRepository
import org.ewsk.spectrummobs.core.MobDefinition
import java.util.UUID

/** 通用实体移动控制器注册表。控制器只处理运动，不包含 Boss 名称或技能逻辑。 */
fun interface MobMovementController {
    fun tick(entity: Entity, definition: MobDefinition, target: Entity?, currentTick: Long)
}

class MobMovementService(
    private val repository: MobConfigRepository,
    private val targetResolver: (Entity) -> Entity?
) {
    private data class Controller(val action: MobMovementController, val replacesVanillaAi: Boolean)
    private val controllers = linkedMapOf<String, Controller>()
    private val active = linkedSetOf<UUID>()
    private val previousAware = linkedMapOf<UUID, Boolean>()

    init {
        registerController("hover", replacesVanillaAi = true, controller = MobMovementController { entity, definition, target, _ ->
            val movement = definition.movement?.hover ?: return@MobMovementController
            val mob = entity as? Mob ?: return@MobMovementController
            if (target == null || !target.isValid || target.isDead || target.world != mob.world) {
                mob.velocity = Vector()
                return@MobMovementController
            }
            val current = entity.location
            val targetLocation = target.location
            var horizontal = current.toVector().subtract(targetLocation.toVector()).setY(0.0)
            if (horizontal.lengthSquared() < 1.0e-6) horizontal = Vector(1.0, 0.0, 0.0)
            val desired = targetLocation.clone().add(horizontal.normalize().multiply(movement.targetDistance))
            desired.y = targetLocation.y + movement.hoverHeight
            val delta = desired.toVector().subtract(current.toVector())
            val distance = delta.length()
            val velocity = if (distance < 1.0e-6) Vector() else delta.normalize().multiply(movement.speed.coerceAtMost(distance))
            mob.velocity = velocity
        })
    }

    fun registerController(id: String, controller: MobMovementController) = registerController(id, false, controller)

    fun registerController(id: String, replacesVanillaAi: Boolean, controller: MobMovementController) {
        require(id.matches(Regex("[a-z0-9_.-]+"))) { "Invalid movement controller ID: $id" }
        controllers[id] = Controller(controller, replacesVanillaAi)
    }

    fun register(entity: Entity) {
        val definition = MobIdentity.definitionId(entity)?.let(repository.current()::find)
        val controller = definition?.movement?.let { controllers[it.controller] } ?: return unregister(entity)
        active.add(entity.uniqueId)
        updateAwareness(entity, controller.replacesVanillaAi)
    }

    private fun updateAwareness(entity: Entity, replace: Boolean) {
        val mob = entity as? Mob ?: return
        if (replace && entity.uniqueId !in previousAware) {
            previousAware[entity.uniqueId] = mob.isAware
            mob.isAware = false
        } else if (!replace) {
            previousAware.remove(entity.uniqueId)?.let { mob.isAware = it }
        }
    }

    fun registerLoaded() {
        Bukkit.getWorlds().flatMap { it.entities }.filter(MobIdentity::isManaged).forEach(::register)
    }

    fun unregister(entity: Entity) {
        active.remove(entity.uniqueId)
        updateAwareness(entity, false)
    }

    fun unregisterByWorld(worldId: UUID) {
        active.toList().mapNotNull(Bukkit::getEntity).filter { it.world.uid == worldId }.forEach(::unregister)
    }

    fun tick(currentTick: Long) {
        active.toList().forEach { id ->
            val entity = Bukkit.getEntity(id)
            if (entity == null || !entity.isValid || entity.isDead) {
                active.remove(id)
                previousAware.remove(id)
                return@forEach
            }
            val definition = MobIdentity.definitionId(entity)?.let(repository.current()::find)
            val movement = definition?.movement
            val controller = movement?.let { controllers[it.controller] }
            if (definition == null || movement == null || controller == null) {
                unregister(entity)
                return@forEach
            }
            updateAwareness(entity, controller.replacesVanillaAi)
            if (currentTick % movement.updatePeriodTicks != 0L) return@forEach
            controller.action.tick(entity, definition, targetResolver(entity), currentTick)
        }
    }

    fun clear() {
        active.toList().mapNotNull(Bukkit::getEntity).forEach(::unregister)
        active.clear()
        previousAware.clear()
    }
}
