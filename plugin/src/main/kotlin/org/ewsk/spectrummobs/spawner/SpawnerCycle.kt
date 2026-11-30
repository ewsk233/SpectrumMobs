package org.ewsk.spectrummobs.spawner

import org.ewsk.spectrummobs.core.*
import java.util.UUID
import kotlin.math.*
import kotlin.random.Random

internal data class Anchor(val id: UUID, val point: SpawnPoint)
internal data class SpawnStatus(val key: String, val detail: String = "")

internal interface SpawnEnvironment {
    fun ground(x: Double, y: Double, z: Double, region: SpawnRegion?): SpawnPoint?
    fun nearCount(at: SpawnPoint, radius: Double): Int
    /** null 表示成功，no-ground 表示体型不适合、可换点重试。 */
    fun spawn(at: SpawnPoint): SpawnStatus?
}

/** 每条规则只有一个游标和一次预算；无论在线多少人，每个名额最多试八次。 */
internal class SpawnerCycle(private val random: Random = Random.Default) {
    private var lastPlayer: UUID? = null
    private var nextTick = 0L
    var status = SpawnStatus("idle")
        private set

    fun isDue(tick: Long) = tick >= nextTick

    fun failed(tick: Long, message: String) {
        status = SpawnStatus("failed", message)
        nextTick = maxOf(nextTick, tick + 200)
    }

    fun run(rule: SpawnerDefinition, tick: Long, players: List<Anchor>?, alive: Int, waiting: Int, env: SpawnEnvironment) {
        if (tick < nextTick) return
        val mode = rule.placement
        nextTick = tick + if (mode is SpawnPlacement.Around) mode.intervalTicks else 20
        if (players == null) { status = SpawnStatus("no-world"); return }
        if (alive >= rule.maxAlive) { status = SpawnStatus("full"); return }
        if (alive + waiting >= rule.maxAlive) { status = SpawnStatus("cooldown"); return }
        val eligible = players.filter { rule.region?.contains(it.point) != false &&
            (mode !is SpawnPlacement.Fixed || it.point.distanceSquared(mode.center) <= mode.activationRadius * mode.activationRadius) }
            .sortedBy { it.id }
        if (eligible.isEmpty()) { status = SpawnStatus("no-players"); return }
        var cursor = lastPlayer?.let { last -> eligible.indexOfFirst { it.id > last }.takeIf { it >= 0 } } ?: 0
        val budget = min(rule.amount, rule.maxAlive - alive - waiting)
        var spawned = 0
        var last = SpawnStatus("no-ground")
        for (slot in 0 until budget) {
            var filled = false
            for (attempt in 0 until 8) {
                val anchor = eligible[cursor]
                cursor = (cursor + 1) % eligible.size
                lastPlayer = anchor.id
                val center = if (mode is SpawnPlacement.Fixed) mode.center else anchor.point
                val min = (mode as? SpawnPlacement.Around)?.min ?: 0.0
                val max = (mode as? SpawnPlacement.Around)?.max ?: (mode as SpawnPlacement.Fixed).radius
                val radius = sqrt(min * min + random.nextDouble() * (max * max - min * min))
                val angle = random.nextDouble() * 2 * PI
                val point = env.ground(center.x + cos(angle) * radius, center.y, center.z + sin(angle) * radius, rule.region)
                if (point == null || rule.region?.contains(point) == false) continue
                if (mode is SpawnPlacement.Around && point.distanceSquared(center) > max * max) continue
                if (mode is SpawnPlacement.Around && players.any { point.distanceSquared(it.point) < min * min }) {
                    last = SpawnStatus("too-close"); continue
                }
                val limit = rule.nearby
                if (limit != null && env.nearCount(point, limit.radius) >= limit.count) {
                    last = SpawnStatus("nearby-full", limit.count.toString()); continue
                }
                val failure = env.spawn(point)
                if (failure == null) { spawned++; filled = true; break }
                last = failure
                if (failure.key != "no-ground") { failed(tick, failure.detail); return }
            }
            if (!filled) break
        }
        status = if (spawned > 0) SpawnStatus("spawned", spawned.toString()) else last
    }
}
