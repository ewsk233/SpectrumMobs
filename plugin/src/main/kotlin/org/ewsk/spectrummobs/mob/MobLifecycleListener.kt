package org.ewsk.spectrummobs.mob

import org.bukkit.Bukkit
import org.bukkit.entity.Entity
import org.bukkit.event.entity.EntityChangeBlockEvent
import org.bukkit.event.entity.EntityDeathEvent
import org.bukkit.event.entity.EntityEvent
import org.bukkit.event.player.PlayerChangedWorldEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.event.world.ChunkLoadEvent
import org.bukkit.event.world.ChunkUnloadEvent
import org.bukkit.event.world.EntitiesLoadEvent
import org.bukkit.event.world.EntitiesUnloadEvent
import org.bukkit.event.world.WorldUnloadEvent
import org.ewsk.spectrummobs.SpectrumMobs
import taboolib.common.platform.event.OptionalEvent
import taboolib.common.platform.event.SubscribeEvent
import taboolib.common.platform.event.EventPriority
import java.util.UUID

object MobLifecycleListener {
    private val separateEntityEvents = runCatching { Class.forName("org.bukkit.event.world.EntitiesLoadEvent") }.isSuccess

    @SubscribeEvent(bind = "org.bukkit.event.world.EntitiesLoadEvent")
    fun onEntitiesLoad(event: OptionalEvent) = loaded(event.get<EntitiesLoadEvent>().entities)

    @SubscribeEvent(bind = "org.bukkit.event.world.EntitiesUnloadEvent", priority = EventPriority.MONITOR)
    fun onEntitiesUnload(event: OptionalEvent) = unloading(event.get<EntitiesUnloadEvent>().entities)

    /** 仅由碰撞结算的 placeOnHit 写入方块，禁止原版下落实体自行放置。 */
    @SubscribeEvent(ignoreCancelled = true)
    fun onProjectileBlockChange(event: EntityChangeBlockEvent) {
        if (SpectrumMobs.projectiles.isActive(event.entity.uniqueId)) event.isCancelled = true
    }

    @SubscribeEvent
    fun onChunkLoad(event: ChunkLoadEvent) {
        if (!separateEntityEvents) loaded(event.chunk.entities.asList())
    }

    private fun loaded(entities: List<Entity>) {
        SpectrumMobs.spawnersIfReady()?.let { service -> entities.forEach(service::loaded) }
        entities.forEach(SpectrumMobs.skillRuntime.summons::cleanupOrphan)
        entities
            .filter { it.isValid && !MobIdentity.isSummonCleanup(it) && MobIdentity.isManaged(it) }
            .forEach {
                SpectrumMobs.mobMovement.register(it)
                SpectrumMobs.mobIntervals.register(it, SpectrumMobs.currentRuntimeTick())
                SpectrumMobs.mobBossBars.register(it, SpectrumMobs.currentRuntimeTick())
            }
    }

    @SubscribeEvent(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onChunkUnload(event: ChunkUnloadEvent) {
        if (!separateEntityEvents) unloading(event.chunk.entities.asList())
    }

    private fun unloading(entities: List<Entity>) {
        entities.forEach(SpectrumMobs.skillRuntime.targetMemory::forgetEntity)
        SpectrumMobs.spawnersIfReady()?.let { service -> entities.forEach(service::unloading) }
        entities.forEach { SpectrumMobs.projectiles.remove(it.uniqueId) }
        val unloadingEntities = entities.associateBy(Entity::getUniqueId)
        fun resolveOwner(id: UUID): Entity? = unloadingEntities[id] ?: Bukkit.getEntity(id)
        entities.filter(MobIdentity::isManaged).forEach { entity ->
            val retained = MobIdentity.isLifecycleRetained(entity, ::resolveOwner)
            if (!retained) {
                SpectrumMobs.skillRuntime.summons.onRemoved(entity)
                if (MobIdentity.summonBatch(entity) != null) {
                    MobIdentity.markSummonCleanup(entity)
                    entity.remove()
                }
            }
            SpectrumMobs.mobIntervals.unregister(entity)
            SpectrumMobs.mobBossBars.unregister(entity)
            SpectrumMobs.mobMovement.unregister(entity)
            if (SpectrumMobs.skillRuntime.lifecyclePolicy.cancelOnCasterDespawn && !retained) {
                SpectrumMobs.skillRuntime.cancelByCaster(entity, "Caster chunk unloaded")
            }
        }
    }

    @SubscribeEvent
    fun onEntityDeath(event: EntityDeathEvent) {
        SpectrumMobs.skillRuntime.targetMemory.forgetEntity(event.entity)
        SpectrumMobs.spawnersIfReady()?.removed(event.entity)
        SpectrumMobs.skillRuntime.summons.onDeath(event.entity)
        SpectrumMobs.mobService.cleanupSummons(event.entity, force = true)
        SpectrumMobs.mobIntervals.unregister(event.entity)
        SpectrumMobs.mobBossBars.unregister(event.entity)
        SpectrumMobs.mobThreats.unregister(event.entity)
        SpectrumMobs.mobMovement.unregister(event.entity)
        SpectrumMobs.projectiles.removeByOwner(event.entity.uniqueId)
        SpectrumMobs.skillRuntime.clearBossBarsForSource(event.entity.uniqueId)
        if (SpectrumMobs.skillRuntime.lifecyclePolicy.cancelOnCasterDeath) {
            SpectrumMobs.skillRuntime.cancelByCaster(event.entity, "Caster died")
        }
    }

    @SubscribeEvent(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onWorldUnload(event: WorldUnloadEvent) {
        if (event.isCancelled) return
        SpectrumMobs.skillRuntime.targetMemory.forgetWorld(event.world.uid)
        SpectrumMobs.spawnersIfReady()?.let { service -> event.world.entities.forEach(service::unloading) }
        SpectrumMobs.skillRuntime.summons.cleanupWorld(event.world.uid)
        SpectrumMobs.mobService.cleanupSummonsInWorld(event.world.uid)
        SpectrumMobs.mobIntervals.unregisterByWorld(event.world.uid.toString())
        SpectrumMobs.mobBossBars.unregisterByWorld(event.world.uid.toString())
        SpectrumMobs.mobThreats.unregisterByWorld(event.world.uid)
        SpectrumMobs.mobMovement.unregisterByWorld(event.world.uid)
        SpectrumMobs.projectiles.removeByWorld(event.world.uid)
        if (SpectrumMobs.skillRuntime.lifecyclePolicy.cancelOnWorldUnload) {
            SpectrumMobs.skillRuntime.cancelByWorld(event.world.uid.toString(), "World unloaded")
        }
    }

    @SubscribeEvent(bind = "org.bukkit.event.entity.EntityRemoveFromWorldEvent")
    fun onEntityRemoved(event: OptionalEvent) {
        val entity = event.read<org.bukkit.entity.Entity>("entity") ?: return
        val retained = MobIdentity.isLifecycleRetained(entity)
        if (!retained || MobIdentity.isSummonCleanup(entity)) {
            SpectrumMobs.skillRuntime.summons.onRemoved(entity)
            SpectrumMobs.mobService.cleanupSummons(entity, force = MobIdentity.isSummonCleanup(entity))
        }
        SpectrumMobs.mobIntervals.unregister(entity)
        SpectrumMobs.mobBossBars.unregister(entity)
        SpectrumMobs.mobThreats.unregister(entity)
        SpectrumMobs.mobMovement.unregister(entity)
        SpectrumMobs.projectiles.removeByOwner(entity.uniqueId)
        SpectrumMobs.skillRuntime.clearBossBarsForSource(entity.uniqueId)
        if (!SpectrumMobs.skillRuntime.lifecyclePolicy.cancelOnCasterDespawn || retained) return
        SpectrumMobs.skillRuntime.cancelByCaster(entity, "Caster removed from the world")
    }

    @SubscribeEvent(bind = "org.bukkit.event.entity.EntityRemoveEvent", priority = EventPriority.MONITOR)
    fun onRememberedEntityRemoved(event: OptionalEvent) {
        SpectrumMobs.skillRuntime.targetMemory.forgetEntity(event.get<EntityEvent>().entity)
    }

    @SubscribeEvent
    fun onPlayerQuit(event: PlayerQuitEvent) = SpectrumMobs.skillRuntime.targetMemory.forgetEntity(event.player)

    @SubscribeEvent
    fun onPlayerChangedWorld(event: PlayerChangedWorldEvent) = SpectrumMobs.skillRuntime.targetMemory.forgetEntity(event.player)
}
