package org.ewsk.spectrummobs.runtime

import org.bukkit.Bukkit
import org.bukkit.entity.Entity
import org.bukkit.entity.Player
import java.util.TreeMap
import java.util.UUID

/** 每个施法者记住一个同世界实体，只持有 UUID。到期时间和目标反查索引都随续期更新。 */
internal class TargetMemory(private val entityById: (UUID) -> Entity? = Bukkit::getEntity) {
    private data class Entry(val target: UUID, val world: UUID, val until: Long)
    private val owners = mutableMapOf<UUID, Entry>()
    private val byExpiry = TreeMap<Long, MutableSet<UUID>>()
    private val byTarget = mutableMapOf<UUID, MutableSet<UUID>>()

    fun remember(owner: Entity, target: Entity?, duration: Long, now: Long): Boolean {
        require(duration > 0) { "Target memory duration must be positive" }
        if (target == null || !isAvailable(owner) || !isAvailable(target) || owner.world.uid != target.world.uid) return false
        val id = owner.uniqueId
        val until = now + duration.coerceAtMost(Long.MAX_VALUE - now)
        val entry = Entry(target.uniqueId, owner.world.uid, until)
        val previous = owners.put(id, entry)
        if (previous?.until != until) {
            if (previous != null) removeFrom(byExpiry, previous.until, id)
            byExpiry.getOrPut(until) { mutableSetOf() }.add(id)
        }
        if (previous?.target != entry.target) {
            if (previous != null) removeFrom(byTarget, previous.target, id)
            byTarget.getOrPut(entry.target) { mutableSetOf() }.add(id)
        }
        return true
    }

    fun get(owner: Entity, now: Long): Entity? {
        val entry = owners[owner.uniqueId] ?: return null
        if (now < entry.until && isAvailable(owner) && entry.world == owner.world.uid) {
            val target = entityById(entry.target)
            if (target != null && isAvailable(target) && entry.world == target.world.uid) return target
        }
        forgetOwner(owner.uniqueId)
        return null
    }

    fun expire(now: Long) {
        while (byExpiry.isNotEmpty() && byExpiry.firstKey() <= now) {
            byExpiry.pollFirstEntry().value.forEach(::forgetOwner)
        }
    }

    fun forgetEntity(entity: Entity) {
        if (owners.isEmpty()) return
        val id = entity.uniqueId
        forgetOwner(id)
        byTarget.remove(id)?.forEach(::forgetOwner)
    }

    fun forgetWorld(world: UUID) {
        owners.filterValues { it.world == world }.keys.forEach(::forgetOwner)
    }

    fun clear() {
        owners.clear()
        byExpiry.clear()
        byTarget.clear()
    }

    fun forgetOwner(id: UUID) {
        val entry = owners.remove(id) ?: return
        removeFrom(byExpiry, entry.until, id)
        removeFrom(byTarget, entry.target, id)
    }

    private fun <K> removeFrom(index: MutableMap<K, MutableSet<UUID>>, key: K, id: UUID) {
        val bucket = index[key] ?: return
        bucket.remove(id)
        if (bucket.isEmpty()) index.remove(key)
    }
}

internal fun isAvailable(entity: Entity) = entity.isValid && !entity.isDead && (entity !is Player || entity.isOnline)
