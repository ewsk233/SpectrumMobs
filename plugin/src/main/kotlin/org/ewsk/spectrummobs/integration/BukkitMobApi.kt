package org.ewsk.spectrummobs.integration

import org.bukkit.Bukkit
import org.bukkit.Location
import org.bukkit.entity.Entity
import org.ewsk.spectrummobs.api.SpectrumMobsAPI
import org.ewsk.spectrummobs.SpectrumMobs
import org.ewsk.spectrummobs.config.MobConfigRepository
import org.ewsk.spectrummobs.core.OperationCode
import org.ewsk.spectrummobs.mob.MobIdentity
import org.ewsk.spectrummobs.mob.MobService
import org.ewsk.spectrummobs.mob.MobSpawnResult
import java.util.Optional

internal class BukkitMobApi(private val configs: MobConfigRepository, private val mobs: MobService) : SpectrumMobsAPI {
    override fun interruptSkills(entity: Entity) {
        check(Bukkit.isPrimaryThread())
        SpectrumMobs.skillRuntime.interruptSkills(entity)
    }

    override fun setExternallyManaged(entity: Entity, managed: Boolean) {
        check(Bukkit.isPrimaryThread())
        val wasManaged = MobIdentity.isExternallyManaged(entity)
        MobIdentity.setExternallyManaged(entity, managed)
        if (!managed && wasManaged) {
            SpectrumMobs.skillRuntime.cancelByCaster(entity, "External entity lifecycle ended")
            mobs.cleanupSummons(entity)
        }
    }

    override fun signal(entity: Entity, name: String) {
        check(Bukkit.isPrimaryThread())
        require(name.matches(Regex("[a-z][a-z0-9_]*")))
        if (entity.isValid && !entity.isDead) SpectrumMobs.mobTriggers.trigger("signal_$name", entity, target = entity)
    }

    override fun definitionIds(): Set<String> {
        check(Bukkit.isPrimaryThread())
        return configs.current().definitions.keys.mapTo(sortedSetOf()) { it.toString() }
    }

    override fun definitionId(entity: Entity): Optional<String> {
        check(Bukkit.isPrimaryThread())
        return Optional.ofNullable(MobIdentity.definitionId(entity))
    }

    override fun spawn(definitionId: String, location: Location): Entity {
        check(Bukkit.isPrimaryThread())
        return when (val result = mobs.spawn(definitionId, location)) {
            is MobSpawnResult.Spawned -> result.entity
            is MobSpawnResult.Failed -> {
                if (result.code == OperationCode.MISSING_DEFINITION) throw IllegalArgumentException(result.reason)
                throw IllegalStateException(result.reason)
            }
        }
    }
}
