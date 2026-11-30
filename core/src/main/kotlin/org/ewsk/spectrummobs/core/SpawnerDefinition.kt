package org.ewsk.spectrummobs.core

import kotlin.math.floor

data class SpawnPoint(val x: Double, val y: Double, val z: Double) {
    fun distanceSquared(p: SpawnPoint): Double =
        (x - p.x) * (x - p.x) + (y - p.y) * (y - p.y) + (z - p.z) * (z - p.z)
}

/** 边界取方块坐标，两端都包含。 */
data class SpawnRegion(val min: SpawnPoint, val max: SpawnPoint) {
    fun contains(p: SpawnPoint) = floor(p.x) in min.x..max.x &&
        floor(p.y) in min.y..max.y && floor(p.z) in min.z..max.z
}

sealed interface SpawnPlacement {
    data class Fixed(val center: SpawnPoint, val radius: Double, val activationRadius: Double, val respawnMs: Long) : SpawnPlacement
    data class Around(val min: Double, val max: Double, val intervalTicks: Long) : SpawnPlacement
}

data class NearbyLimit(val radius: Double, val count: Int)
data class SpawnerDefinition(
    val id: ResourceId, val mob: ResourceId, val world: String, val region: SpawnRegion?,
    val placement: SpawnPlacement, val amount: Int, val maxAlive: Int, val nearby: NearbyLimit?
)

/** 首个错误携带完整字段路径；调用方按文件隔离。 */
class SpawnerConfigError(val path: String, reason: String) : IllegalArgumentException(reason)

object SpawnerDefinitionParser {
    fun parse(values: Map<String, Any?>): SpawnerDefinition {
        val root = Fields(values, "")
        root.keys("schema-version", "id", "mode", "mob", "scope", "placement", "schedule", "limits")
        root.int("schema-version", 1..1)
        val id = root.id("id")
        val mob = root.id("mob")
        val scope = root.section("scope").apply { keys("world", "region") }
        val world = scope.text("world")
        val region = scope.optional("region")?.run {
            keys("type", "min", "max")
            if (text("type") != "cuboid") fail("type", "Expected cuboid")
            val min = point("min", true)
            val max = point("max", true)
            if (min.x > max.x || min.y > max.y || min.z > max.z) fail("max", "Maximum must not be below minimum")
            SpawnRegion(min, max)
        }
        val place = root.section("placement")
        val schedule = root.section("schedule")
        val limits = root.section("limits").apply { keys("max-alive", "nearby") }
        val maxAlive = limits.int("max-alive", 1..10000)
        val nearby = limits.optional("nearby")?.run {
            keys("radius", "max-alive")
            NearbyLimit(number("radius", 1.0..1024.0), int("max-alive", 1..10000))
        }
        if (place.text("terrain") != "ground") place.fail("terrain", "Expected ground")
        val placement = when (root.text("mode")) {
            "fixed" -> {
                place.keys("center", "radius", "activation-radius", "terrain")
                schedule.keys("respawn-delay", "amount")
                val center = place.point("center")
                if (region?.contains(center) == false) place.fail("center", "Center must be inside the region")
                SpawnPlacement.Fixed(center, place.number("radius", 0.0..1024.0),
                    place.number("activation-radius", 1.0..1024.0), schedule.ticks("respawn-delay") * 50)
            }
            "around-players" -> {
                place.keys("min-distance", "max-distance", "terrain")
                schedule.keys("interval", "amount")
                val min = place.number("min-distance", 0.0..1024.0)
                val max = place.number("max-distance", 1.0..1024.0)
                if (max <= min) place.fail("max-distance", "Must exceed min-distance")
                SpawnPlacement.Around(min, max, schedule.ticks("interval"))
            }
            else -> root.fail("mode", "Expected fixed or around-players")
        }
        return SpawnerDefinition(id, mob, world, region, placement, schedule.int("amount", 1..64), maxAlive, nearby)
    }

    private class Fields(private val map: Map<*, *>, private val prefix: String) {
        private fun path(k: String) = if (prefix.isEmpty()) k else "$prefix.$k"
        fun fail(k: String, reason: String): Nothing = throw SpawnerConfigError(path(k), reason)
        fun keys(vararg allowed: String) {
            map.keys.firstOrNull { it !in allowed }?.let { fail(it.toString(), "Unknown field") }
        }
        fun text(k: String) = (map[k] as? String)?.trim()?.takeIf(String::isNotEmpty) ?: fail(k, "Expected a non-empty string")
        fun id(k: String) = ResourceId.parse(text(k)) ?: fail(k, "Expected a namespaced resource ID")
        fun number(k: String, range: ClosedFloatingPointRange<Double>) =
            (map[k] as? Number)?.toDouble()?.takeIf { it.isFinite() && it in range } ?: fail(k, "Expected a number in $range")
        fun int(k: String, range: IntRange): Int {
            val value = number(k, range.first.toDouble()..range.last.toDouble())
            if (value != floor(value)) fail(k, "Expected an integer")
            return value.toInt()
        }
        fun ticks(k: String): Long {
            val m = Regex("([0-9]{1,9})([tsm])").matchEntire(text(k)) ?: fail(k, "Expected a duration such as 20t, 15s or 5m")
            val ticks = m.groupValues[1].toLong() * when (m.groupValues[2]) { "m" -> 1200; "s" -> 20; else -> 1 }
            if (ticks !in 20L..(20L * 86400 * 365)) fail(k, "Duration must be between one second and one year")
            return ticks
        }
        fun optional(k: String) = if (map.containsKey(k)) section(k) else null
        fun section(k: String) = Fields(map[k] as? Map<*, *> ?: fail(k, "Expected a mapping"), path(k))
        fun point(k: String, blocks: Boolean = false) = section(k).run {
            keys("x", "y", "z")
            fun coord(axis: String): Double = if (blocks) int(axis, -30000000..30000000).toDouble()
                else number(axis, -30000000.0..30000000.0)
            SpawnPoint(coord("x"), coord("y"), coord("z"))
        }
    }
}
