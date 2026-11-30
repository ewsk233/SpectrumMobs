package org.ewsk.spectrummobs.spawner

import org.bukkit.Location
import org.bukkit.Bukkit
import org.bukkit.World
import org.bukkit.block.Block
import org.bukkit.entity.Entity
import org.bukkit.entity.LivingEntity
import org.ewsk.spectrummobs.api.MobPlacement
import java.util.function.Predicate
import org.ewsk.spectrummobs.core.SpawnPoint
import org.ewsk.spectrummobs.core.SpawnRegion
import kotlin.math.floor

internal fun Location.point() = SpawnPoint(x, y, z)
internal fun Entity.memberChunk() = location.let { MemberChunk(world.uid, it.blockX shr 4, it.blockZ shr 4) }

internal object SpawnerGround : MobPlacement {
    private val hazards = setOf("LAVA", "FIRE", "SOUL_FIRE", "MAGMA_BLOCK", "CACTUS", "SWEET_BERRY_BUSH",
        "WITHER_ROSE", "CAMPFIRE", "SOUL_CAMPFIRE", "POWDER_SNOW", "POINTED_DRIPSTONE")
    private fun safeSpace(block: Block) = block.isPassable && !block.isLiquid && block.type.name !in hazards &&
        (block.blockData as? org.bukkit.block.data.Waterlogged)?.isWaterlogged != true
    private fun support(block: Block) = block.type.isSolid && block.type.name !in hazards && try {
        block.blockData.isFaceSturdy(org.bukkit.block.BlockFace.UP, org.bukkit.block.BlockSupport.FULL)
    } catch (_: LinkageError) { block.type.isOccluding }
    private fun minY(world: World) = try { world.minHeight } catch (_: NoSuchMethodError) { 0 }
    private val offsets = intArrayOf(0, -1, 1, -2, 2, -3, 3, -4, 4)

    fun find(world: World, x: Double, y: Double, z: Double, region: SpawnRegion?): SpawnPoint? {
        val bx = floor(x).toInt()
        val bz = floor(z).toInt()
        if (!world.isChunkLoaded(bx shr 4, bz shr 4) || !world.worldBorder.isInside(Location(world, x, y, z))) return null
        for (offset in offsets) {
            val by = floor(y).toInt() + offset
            if (by <= minY(world) || by >= world.maxHeight) continue
            val point = SpawnPoint(x, by.toDouble(), z)
            if (region?.contains(point) == false) continue
            if (safeSpace(world.getBlockAt(bx, by, bz)) && support(world.getBlockAt(bx, by - 1, bz))) return point
        }
        return null
    }

    /** 实体加入世界前按实际碰撞箱检查整个身体和脚底，包括跨区块的大型生物。 */
    fun fits(entity: Entity): Boolean = fitsAt(entity, entity.location)

    fun fitsAt(entity: Entity, location: Location): Boolean {
        val world = entity.world
        val box = entity.boundingBox.shift(location.toVector().subtract(entity.location.toVector()))
        val feet = floor(box.minY + 1e-7).toInt()
        val top = floor(box.maxY - 1e-7).toInt()
        if (feet <= minY(world) || top >= world.maxHeight) return false
        if (!world.worldBorder.isInside(Location(world, box.minX, box.minY, box.minZ)) ||
            !world.worldBorder.isInside(Location(world, box.maxX, box.minY, box.maxZ))) return false
        for (x in floor(box.minX).toInt()..floor(box.maxX - 1e-7).toInt()) {
            for (z in floor(box.minZ).toInt()..floor(box.maxZ - 1e-7).toInt()) {
                if (!world.isChunkLoaded(x shr 4, z shr 4) || !support(world.getBlockAt(x, feet - 1, z))) return false
                for (y in feet..top) if (!safeSpace(world.getBlockAt(x, y, z))) return false
            }
        }
        return world.getNearbyEntities(box).none { it is LivingEntity && it != entity }
    }

    fun blink(entity: Entity, target: Entity, distance: Double) = blink(entity, target, distance) { true }

    override fun blink(entity: Entity, target: Entity, distance: Double, accepts: Predicate<Location>): Boolean {
        check(Bukkit.isPrimaryThread()) { "blink requires the server thread" }
        require(distance.isFinite() && distance in 1.0..32.0) { "blink distance must be in 1..32" }
        if (!entity.isValid || entity.isDead || !target.isValid || target.isDead || entity.world != target.world) return false
        val center = target.location
        val start = kotlin.random.Random.nextDouble(2 * Math.PI)
        for (i in 0 until 8) {
            val angle = start + i * Math.PI / 4
            val point = find(entity.world, center.x + Math.cos(angle) * distance, center.y, center.z + Math.sin(angle) * distance, null) ?: continue
            val location = Location(entity.world, point.x, point.y, point.z)
            location.direction = center.toVector().subtract(location.toVector())
            if (!fitsAt(entity, location)) continue
            if (!accepts.test(location.clone())) continue
            return entity.teleport(location)
        }
        return false
    }

    override fun blinkNearby(entity: Entity, target: Entity, radius: Int, accepts: Predicate<Location>): Boolean {
        check(Bukkit.isPrimaryThread()) { "blinkNearby requires the server thread" }
        require(radius in 1..3) { "nearby radius must be in 1..3" }
        if (!entity.isValid || entity.isDead || !target.isValid || target.isDead || entity.world != target.world) return false
        val center = target.location
        val landing = nearbyLanding(center, radius) { feet -> fitsAt(entity, feet) && accepts.test(feet.clone()) }
        return landing != null && entity.teleport(landing)
    }

    internal fun nearbyLanding(center: Location, radius: Int, suitable: (Location) -> Boolean): Location? {
        val columns = buildList {
            for (dx in -radius..radius) for (dz in -radius..radius) {
                if (dx != 0 || dz != 0) add(dx to dz)
            }
        }.shuffled()
        for (dy in intArrayOf(0, -1, 1)) {
            for ((dx, dz) in columns) {
                val feet = Location(center.world, center.blockX + dx + 0.5, (center.blockY + dy).toDouble(), center.blockZ + dz + 0.5)
                feet.direction = center.toVector().subtract(feet.toVector())
                if (suitable(feet)) return feet
            }
        }
        return null
    }
}
