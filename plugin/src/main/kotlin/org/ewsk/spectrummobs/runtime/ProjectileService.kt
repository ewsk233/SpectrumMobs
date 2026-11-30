package org.ewsk.spectrummobs.runtime

import org.bukkit.Bukkit
import org.bukkit.FluidCollisionMode
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.World
import org.bukkit.block.BlockFace
import org.bukkit.entity.Entity
import org.bukkit.entity.FallingBlock
import org.bukkit.entity.LivingEntity
import org.bukkit.persistence.PersistentDataType
import org.bukkit.util.Vector
import org.bukkit.util.RayTraceResult
import org.ewsk.spectrummobs.i18n.SpectrumMobsI18n
import org.ewsk.spectrummobs.script.RuntimeValue
import java.util.UUID

data class ProjectileImpact(val position: RuntimeValue.PositionValue, val entity: LivingEntity?)

/**
 * 受控的方块投射物服务。投射物只由显式脚本动作创建，并由 Bukkit 主线程 tick 驱动。
 */
class ProjectileService(
    private val maxActiveProjectiles: Int = 2048,
    private val reportFailure: (UUID, UUID?, Exception) -> Unit = { id, execution, error ->
        SpectrumMobsI18n.log("error-projectile", id, execution ?: "-", error.message ?: error.javaClass.simpleName)
    }
) {
    private data class ActiveProjectile(
        val entityId: UUID,
        val ownerId: UUID?,
        val worldId: UUID,
        val speed: Double,
        val damage: Double,
        val hitRadius: Double,
        val placeOnHit: Boolean,
        val expireAt: Long,
        var direction: Vector,
        val executionId: UUID?,
        val homingTargetId: UUID?,
        val turnRate: Double,
        val onRemoved: (UUID) -> Unit,
        val onHit: ((ProjectileImpact) -> Unit)?
    )

    private val projectiles = linkedMapOf<UUID, ActiveProjectile>()
    private val projectileKey = NamespacedKey("spectrummobs", "projectile")

    init {
        require(maxActiveProjectiles > 0) { "Maximum active projectiles must be greater than 0" }
    }

    fun launch(
        owner: Entity?,
        from: RuntimeValue.PositionValue,
        to: RuntimeValue.PositionValue,
        materialName: String,
        speed: Double,
        damage: Double,
        lifetimeTicks: Long,
        hitRadius: Double,
        placeOnHit: Boolean = false,
        currentTick: Long,
        executionId: UUID? = null,
        homingTargetId: UUID? = null,
        turnRate: Double = 0.0,
        onHit: ((ProjectileImpact) -> Unit)? = null,
        onRemoved: (UUID) -> Unit = {}
    ): UUID {
        require(projectiles.size < maxActiveProjectiles) {
            "Maximum active projectiles reached: $maxActiveProjectiles"
        }
        require(speed.isFinite() && speed > 0.0) { "Projectile speed must be finite and greater than 0" }
        require(damage.isFinite() && damage >= 0.0) { "Projectile damage must be finite and non-negative" }
        require(lifetimeTicks > 0L) { "Projectile lifetime must be greater than 0" }
        require(hitRadius.isFinite() && hitRadius > 0.0) {
            "Projectile hit radius must be finite and greater than 0"
        }
        require(from.world != null && from.world == to.world) {
            "Projectile origin and destination must be in the same world"
        }

        val world = Bukkit.getWorld(from.world!!)
            ?: throw IllegalArgumentException("Projectile world not found: ${from.world}")
        val start = Location(world, from.x, from.y, from.z)
        val destination = Vector(to.x, to.y, to.z)
        val direction = destination.subtract(start.toVector())
        require(direction.lengthSquared() > 1.0e-8) { "Projectile origin and destination must differ" }

        val material = Material.matchMaterial(materialName.trim().uppercase())
            ?: throw IllegalArgumentException("Projectile material not found: $materialName")
        require(material.isBlock) { "Projectile material must be a block: $materialName" }

        val falling = world.spawnFallingBlock(start, material.createBlockData())
        falling.setGravity(false)
        falling.setDropItem(false)
        falling.setHurtEntities(false)
        falling.isPersistent = false
        // 碰撞由下一步的扫线决定，展示实体不使用原版速度先行撞墙或落地。
        falling.velocity = Vector()
        falling.persistentDataContainer.set(projectileKey, PersistentDataType.BYTE, 1)

        val entityId = falling.uniqueId
        projectiles[entityId] = ActiveProjectile(
            entityId = entityId,
            ownerId = owner?.uniqueId,
            worldId = world.uid,
            speed = speed,
            damage = damage,
            hitRadius = hitRadius,
            placeOnHit = placeOnHit,
            expireAt = if (Long.MAX_VALUE - currentTick < lifetimeTicks) Long.MAX_VALUE else currentTick + lifetimeTicks,
            direction = direction.normalize(),
            executionId = executionId,
            homingTargetId = homingTargetId,
            turnRate = turnRate.coerceIn(0.0, 1.0),
            onRemoved = onRemoved,
            onHit = onHit
        )
        return entityId
    }

    fun launchForward(
        owner: Entity,
        materialName: String,
        speed: Double,
        damage: Double,
        lifetimeTicks: Long,
        hitRadius: Double,
        placeOnHit: Boolean = false,
        currentTick: Long,
        executionId: UUID? = null,
        onHit: ((ProjectileImpact) -> Unit)? = null,
        onRemoved: (UUID) -> Unit = {}
    ): UUID {
        val location = (owner as? LivingEntity)?.eyeLocation ?: owner.location
        val direction = location.direction.normalize()
        require(direction.lengthSquared() > 1.0e-8) { "Projectile caster direction is invalid" }
        val destination = location.clone().add(direction)
        return launch(
            owner = owner,
            from = RuntimeValue.PositionValue(
                location.x,
                location.y,
                location.z,
                location.world?.name
            ),
            to = RuntimeValue.PositionValue(
                destination.x,
                destination.y,
                destination.z,
                destination.world?.name
            ),
            materialName = materialName,
            speed = speed,
            damage = damage,
            lifetimeTicks = lifetimeTicks,
            hitRadius = hitRadius,
            placeOnHit = placeOnHit,
            currentTick = currentTick,
            executionId = executionId,
            onHit = onHit,
            onRemoved = onRemoved
        )
    }

    fun launchHoming(
        owner: Entity,
        target: Entity,
        materialName: String,
        speed: Double,
        turnRate: Double,
        damage: Double,
        lifetimeTicks: Long,
        hitRadius: Double,
        placeOnHit: Boolean = false,
        currentTick: Long,
        executionId: UUID? = null,
        onHit: ((ProjectileImpact) -> Unit)? = null,
        onRemoved: (UUID) -> Unit = {}
    ): UUID {
        val from = (owner as? LivingEntity)?.eyeLocation ?: owner.location
        val to = target.location.clone().add(0.0, target.height * 0.5, 0.0)
        return launch(
            owner = owner,
            from = RuntimeValue.PositionValue(from.x, from.y, from.z, from.world?.name),
            to = RuntimeValue.PositionValue(to.x, to.y, to.z, to.world?.name),
            materialName = materialName,
            speed = speed,
            damage = damage,
            lifetimeTicks = lifetimeTicks,
            hitRadius = hitRadius,
            placeOnHit = placeOnHit,
            currentTick = currentTick,
            executionId = executionId,
            homingTargetId = target.uniqueId,
            turnRate = turnRate,
            onHit = onHit,
            onRemoved = onRemoved
        )
    }

    fun tick(currentTick: Long) {
        projectiles.values.toList().forEach { projectile ->
            if (projectiles[projectile.entityId] !== projectile) return@forEach
            try {
                advance(projectile, currentTick)
            } catch (error: Exception) {
                reportFailure(projectile.entityId, projectile.executionId, error)
                remove(projectile.entityId)
            }
        }
    }

    private fun advance(projectile: ActiveProjectile, currentTick: Long) {
        val entity = Bukkit.getEntity(projectile.entityId) as? FallingBlock
        if (currentTick >= projectile.expireAt || entity == null || !entity.isValid || entity.world.uid != projectile.worldId) {
            return remove(projectile.entityId)
        }
        val start = entity.location
        projectile.homingTargetId?.let(Bukkit::getEntity)?.takeIf { it.isValid && !it.isDead && it.world == entity.world }?.let { target ->
            val desired = target.location.clone().add(0.0, target.height * 0.5, 0.0).toVector().subtract(start.toVector())
            if (desired.lengthSquared() > 1.0e-8) {
                val blended = projectile.direction.clone().multiply(1.0 - projectile.turnRate)
                    .add(desired.normalize().multiply(projectile.turnRate))
                if (blended.lengthSquared() > 1.0e-8) projectile.direction = blended.normalize()
            }
        }
        val hit = entity.world.rayTrace(start, projectile.direction, projectile.speed, FluidCollisionMode.NEVER, true, projectile.hitRadius) {
            it is LivingEntity && it.uniqueId != projectile.ownerId && it.isValid && !it.isDead
        }
        if (hit == null) {
            if (!entity.teleport(start.clone().add(projectile.direction.clone().multiply(projectile.speed)))) remove(projectile.entityId)
            return
        }
        // 先消费碰撞，保留执行所有权直到子技能启动。伤害/放置可同步触发阶段切换或取消。
        if (projectiles.remove(projectile.entityId) !== projectile) return
        try {
            val point = hit.hitPosition
            val victim = hit.hitEntity as? LivingEntity
            val impact = ProjectileImpact(RuntimeValue.PositionValue(point.x, point.y, point.z, entity.world.name), victim)
            if (victim != null) {
                if (projectile.damage > 0.0) {
                    val owner = projectile.ownerId?.let(Bukkit::getEntity)
                    if (owner != null) victim.damage(projectile.damage, owner) else victim.damage(projectile.damage)
                }
            } else {
                if (hit.hitBlock == null) return
                if (projectile.placeOnHit) placeBlock(entity, hit)
            }
            projectile.onHit?.invoke(impact)
        } finally {
            dispose(projectile)
        }
    }

    fun removeByOwner(ownerId: UUID) {
        projectiles.values.filter { it.ownerId == ownerId }.map { it.entityId }.forEach(::remove)
    }

    fun removeByWorld(worldId: UUID) {
        projectiles.values.filter { it.worldId == worldId }.map { it.entityId }.forEach(::remove)
    }

    fun cleanupOrphans() {
        Bukkit.getWorlds()
            .flatMap(World::getEntities)
            .filter { it.persistentDataContainer.has(projectileKey, PersistentDataType.BYTE) }
            .forEach(Entity::remove)
    }

    fun clear() {
        projectiles.keys.toList().forEach(::remove)
    }

    fun isActive(entityId: UUID): Boolean = entityId in projectiles

    private fun placeBlock(projectile: FallingBlock, hit: RayTraceResult) {
        val hitBlock = hit.hitBlock ?: return
        val face = hit.hitBlockFace ?: BlockFace.UP
        val target = hitBlock.getRelative(face)
        if (!target.type.isAir && !target.isPassable) return
        target.blockData = projectile.blockData.clone()
    }

    fun remove(entityId: UUID) {
        projectiles.remove(entityId)?.let(::dispose)
    }

    private fun dispose(projectile: ActiveProjectile) {
        try { Bukkit.getEntity(projectile.entityId)?.remove() } finally { projectile.onRemoved(projectile.entityId) }
    }
}
