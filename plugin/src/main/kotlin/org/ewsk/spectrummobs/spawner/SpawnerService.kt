package org.ewsk.spectrummobs.spawner

import org.bukkit.Bukkit
import org.bukkit.GameMode
import org.bukkit.Location
import org.bukkit.World
import org.bukkit.entity.Entity
import org.ewsk.spectrummobs.config.SpawnerRepository
import org.ewsk.spectrummobs.core.*
import org.ewsk.spectrummobs.i18n.SpectrumMobsI18n
import org.ewsk.spectrummobs.mob.*
import java.io.File
import java.util.UUID

/** 所有入口在服务器主线程调用。只遍历规则成员和在线玩家，不扫描世界实体列表来统计配额。 */
internal class SpawnerService(
    private val repository: SpawnerRepository, private val mobs: MobService, private val stateFile: File,
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val worldById: (UUID) -> World? = Bukkit::getWorld,
    private val worldByName: (String) -> World? = Bukkit::getWorld,
    private val findEntity: (UUID) -> Entity? = Bukkit::getEntity,
    private val anchors: () -> Map<UUID, List<Anchor>> = {
        Bukkit.getOnlinePlayers().asSequence().filter {
            !it.isDead && (it.gameMode == GameMode.SURVIVAL || it.gameMode == GameMode.ADVENTURE)
        }.groupBy({ it.world.uid }, { Anchor(it.uniqueId, it.location.point()) })
    }
) {
    private data class Wild(val rule: ResourceId, val entity: Entity, val range: Double, var emptySince: Long? = null)
    private val wild = mutableMapOf<UUID, Wild>()
    private val loadedFixed = mutableMapOf<UUID, Entity>()
    private val cycles = mutableMapOf<ResourceId, SpawnerCycle>()
    private var dirty = false
    private var writeFailed = false
    private val ledger = try { FixedSpawnerLedger.load(stateFile) } catch (e: Exception) {
        SpectrumMobsI18n.log("error-spawner-state", stateFile.name, e.message ?: e.javaClass.simpleName)
        null // 不能把不可读的名册当成空名册，否则会复制未加载的 Boss。
    }

    fun reload(snapshot: MobConfigSnapshot): SpawnerRepository.Reload {
        val old = repository.rules
        return repository.reload(snapshot).also { result ->
            if (result.applied) cycles.keys.removeAll { old[it] != repository.rules[it] }
        }
    }

    fun ids() = repository.rules.keys.map { it.toString() }.sorted()
    data class Info(val rule: SpawnerDefinition, val alive: Int, val waiting: Int, val status: String, val detail: String)
    fun info(id: String): Info? {
        val rule = repository.rules[ResourceId.parse(id)] ?: return null
        val status = if (rule.placement is SpawnPlacement.Fixed && (ledger == null || writeFailed)) SpawnStatus("state-error")
            else cycles[rule.id]?.status ?: SpawnStatus("idle")
        return Info(rule, alive(rule.id), ledger?.waiting(rule.id, nowMs()) ?: 0, status.key, status.detail)
    }

    fun loaded(entity: Entity) {
        if (MobIdentity.spawner(entity) == null) return
        val id = entity.uniqueId
        if (MobIdentity.isWild(entity)) {
            if (id !in wild) reclaim(entity)
        } else if (ledger != null) {
            if (id in ledger.members) track(entity)
            else reclaim(entity) // 已结清的旧区块备份恢复时不能再产生第二个 Boss。
        }
    }

    fun unloading(entity: Entity) {
        if (wild.containsKey(entity.uniqueId)) reclaim(entity)
        else if (loadedFixed.remove(entity.uniqueId) != null) rememberChunk(entity)
    }

    fun removed(entity: Entity) {
        val id = entity.uniqueId
        wild.remove(id)
        loadedFixed.remove(id)
        val member = ledger?.members?.get(id) ?: return
        val current = repository.rules[member.rule]?.placement as? SpawnPlacement.Fixed
        ledger.release(id, nowMs(), current?.respawnMs)
        dirty = true
    }

    private fun track(entity: Entity) {
        loadedFixed[entity.uniqueId] = entity
        rememberChunk(entity)
    }

    private fun rememberChunk(entity: Entity) {
        val member = ledger?.members?.get(entity.uniqueId) ?: return
        val chunk = entity.memberChunk()
        if (member.chunk != chunk) { ledger.members[entity.uniqueId] = member.copy(chunk = chunk); dirty = true }
    }

    private fun reclaim(entity: Entity) {
        wild.remove(entity.uniqueId)
        MobIdentity.markSummonCleanup(entity)
        entity.remove() // 不走扣血/死亡/掉落链。
    }

    private fun alive(id: ResourceId) = (ledger?.members?.values?.count { it.rule == id } ?: 0) + wild.values.count { it.rule == id }

    internal fun register(rule: SpawnerDefinition, entity: Entity) {
        when (val mode = rule.placement) {
            is SpawnPlacement.Around -> wild[entity.uniqueId] = Wild(rule.id, entity, maxOf(64.0, mode.max + 16.0))
            is SpawnPlacement.Fixed -> {
                checkNotNull(ledger).members[entity.uniqueId] = FixedMember(rule.id, entity.memberChunk(), mode.respawnMs)
                loadedFixed[entity.uniqueId] = entity
                dirty = true
            }
        }
    }

    fun tick(tick: Long) {
        if (tick % 20 != 0L || (repository.rules.isEmpty() && wild.isEmpty() && ledger?.members.isNullOrEmpty() && !dirty)) return
        val now = nowMs()
        val players = anchors()
        for (mob in wild.values.toList()) {
            val e = mob.entity
            if (!e.isValid || e.isDead) { wild.remove(e.uniqueId); continue }
            val point = e.location.point()
            if (players[e.world.uid].orEmpty().any { it.point.distanceSquared(point) <= mob.range * mob.range }) mob.emptySince = null
            else if (tick - (mob.emptySince ?: tick.also { mob.emptySince = it }) >= 1200) reclaim(e)
        }
        reconcile(now)
        for (rule in repository.rules.values) {
            if (rule.placement is SpawnPlacement.Fixed && (ledger == null || writeFailed)) continue
            val cycle = cycles.getOrPut(rule.id) { SpawnerCycle() }
            if (!cycle.isDue(tick)) continue
            val world = worldByName(rule.world)
            val previous = cycle.status
            try {
                cycle.run(rule, tick, world?.let { players[it.uid].orEmpty() }, alive(rule.id), ledger?.waiting(rule.id, now) ?: 0,
                    environment(rule, world))
            } catch (e: Exception) {
                cycle.failed(tick, e.message ?: e.javaClass.simpleName)
            }
            if (cycle.status.key == "failed" && previous != cycle.status) {
                SpectrumMobsI18n.log("error-spawner-execution", rule.id, cycle.status.detail)
            }
        }
        if (!writeFailed || tick % 600 == 0L) flush()
    }

    private fun environment(rule: SpawnerDefinition, world: World?) = object : SpawnEnvironment {
        override fun ground(x: Double, y: Double, z: Double, region: SpawnRegion?) =
            world?.let { SpawnerGround.find(it, x, y, z, region) }

        override fun nearCount(at: SpawnPoint, radius: Double): Int {
            val entities = wild.values.asSequence().filter { it.rule == rule.id }.map { it.entity } +
                loadedFixed.asSequence().filter { ledger?.members?.get(it.key)?.rule == rule.id }.map { it.value }
            return entities.count { it.world == world && it.isValid && at.distanceSquared(it.location.point()) <= radius * radius }
        }

        override fun spawn(at: SpawnPoint): SpawnStatus? {
            val around = rule.placement as? SpawnPlacement.Around
            var registered: UUID? = null
            val result = mobs.spawnFromSpawner(rule.mob.toString(), Location(world, at.x, at.y, at.z), rule.id.toString(),
                around != null, SpawnerGround::fits) { entity -> register(rule, entity); registered = entity.uniqueId }
            if (result is MobSpawnResult.Failed) registered?.let { id ->
                wild.remove(id)
                loadedFixed.remove(id)
                if (ledger?.members?.remove(id) != null) dirty = true
            }
            return when (result) {
                is MobSpawnResult.Spawned -> null
                is MobSpawnResult.Failed -> if (result.code == OperationCode.CONDITION_FAILED) SpawnStatus("no-ground")
                    else SpawnStatus("failed", result.reason)
            }
        }
    }

    /** 只在保存的区块及其实体均已加载后确认缺失。实体尚未加载时，名额继续保留。 */
    private fun reconcile(now: Long) {
        val state = ledger ?: return
        state.prune(now)
        for ((id, member) in state.members.toMap()) {
            val live = loadedFixed[id]?.takeIf { it.isValid } ?: findEntity(id)?.takeIf { it.isValid }
            if (live != null) { track(live); continue }
            loadedFixed.remove(id)
            val c = member.chunk
            val world = worldById(c.world) ?: continue
            if (!world.isChunkLoaded(c.x, c.z)) continue
            // 较早的 Bukkit 同步加载实体，没有独立的实体加载标志。
            val ready = try { world.getChunkAt(c.x, c.z).isEntitiesLoaded } catch (_: NoSuchMethodError) { true }
            if (!ready) continue
            state.release(id, now, (repository.rules[member.rule]?.placement as? SpawnPlacement.Fixed)?.respawnMs)
            dirty = true
        }
    }

    private fun flush() {
        if (!dirty || ledger == null) return
        try {
            ledger.save(stateFile)
            dirty = false
            writeFailed = false
        } catch (e: Exception) {
            if (!writeFailed) SpectrumMobsI18n.log("error-spawner-state", stateFile.name, e.message ?: e.javaClass.simpleName)
            writeFailed = true
        }
    }

    fun close() {
        wild.values.toList().forEach { reclaim(it.entity) }
        loadedFixed.values.filter { it.isValid }.forEach(::rememberChunk)
        flush()
    }
}
