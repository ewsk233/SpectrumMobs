package org.ewsk.spectrummobs.mob

import org.bukkit.ChatColor
import org.bukkit.Bukkit
import org.bukkit.Location
import org.bukkit.World
import org.bukkit.Material
import org.bukkit.attribute.Attribute
import org.bukkit.entity.Entity
import org.bukkit.entity.EntityType
import org.bukkit.entity.LivingEntity
import org.bukkit.inventory.EntityEquipment
import org.ewsk.spectrummobs.config.MobConfigRepository
import org.ewsk.spectrummobs.core.EquipmentDefinition
import org.ewsk.spectrummobs.core.MobDefinition
import org.ewsk.spectrummobs.core.MobPhase
import org.ewsk.spectrummobs.core.OperationCode
import org.ewsk.spectrummobs.integration.MobIntegrationRegistry
import org.ewsk.spectrummobs.integration.MobSpawnContext
import org.ewsk.spectrummobs.i18n.SpectrumMobsI18n
import java.util.UUID

sealed interface MobSpawnResult {
    data class Spawned(
        val entity: Entity,
        val definition: MobDefinition,
        val instanceId: UUID
    ) : MobSpawnResult

    data class Failed(val reason: String, val code: OperationCode = OperationCode.SPAWN_FAILED) : MobSpawnResult
}

sealed interface MobKillResult {
    data class Killed(
        val entity: Entity,
        val definitionId: String
    ) : MobKillResult

    data class Failed(val reason: String) : MobKillResult
}

class MobService(
    private val repository: MobConfigRepository,
    private val onSpawn: (Entity) -> Unit = {}
) {
    private val phaseTracker = MobPhaseTracker()
    private sealed interface SpawnPlan {
        data class Ready(val definition: MobDefinition, val world: World, val type: EntityType) : SpawnPlan
        data class Failed(val result: MobSpawnResult.Failed) : SpawnPlan
    }

    private fun prepareSpawn(id: String, location: Location): SpawnPlan {
        val definition = repository.current().find(id)
            ?: return SpawnPlan.Failed(MobSpawnResult.Failed("Mob definition not found: $id", OperationCode.MISSING_DEFINITION))
        val world = location.world
            ?: return SpawnPlan.Failed(MobSpawnResult.Failed("The location has no world", OperationCode.WORLD_UNAVAILABLE))
        val entityType = resolveEntityType(definition.entityType)
            ?: return SpawnPlan.Failed(MobSpawnResult.Failed("Unknown entity type: ${definition.entityType}", OperationCode.INVALID_ARGUMENT))
        if (!entityType.isSpawnable) {
            return SpawnPlan.Failed(MobSpawnResult.Failed("Entity type ${definition.entityType} cannot be spawned", OperationCode.INVALID_ARGUMENT))
        }
        return SpawnPlan.Ready(definition, world, entityType)
    }

    fun spawn(
        id: String, location: Location, summonOwner: Entity? = null,
        batchId: UUID? = null, executionId: UUID? = null, tag: String? = null
    ): MobSpawnResult = when (val plan = prepareSpawn(id, location)) {
        is SpawnPlan.Failed -> plan.result
        is SpawnPlan.Ready -> spawnPrepared(plan, location, summonOwner, batchId, executionId, tag)
    }

    private class NoRoom : RuntimeException()
    private data class SpawnerOrigin(val rule: String, val wild: Boolean, val fits: (Entity) -> Boolean, val register: (Entity) -> Unit)

    internal fun spawnFromSpawner(id: String, location: Location, rule: String, wild: Boolean,
                                  fits: (Entity) -> Boolean, register: (Entity) -> Unit): MobSpawnResult =
        when (val plan = prepareSpawn(id, location)) {
            is SpawnPlan.Failed -> plan.result
            is SpawnPlan.Ready -> spawnPrepared(plan, location, null, null, null, null, SpawnerOrigin(rule, wild, fits, register))
        }

    private fun spawnPrepared(
        plan: SpawnPlan.Ready, location: Location, summonOwner: Entity?,
        batchId: UUID?, executionId: UUID?, tag: String?, origin: SpawnerOrigin? = null
    ): MobSpawnResult {
        val definition = plan.definition
        val entity = try {
            if (origin == null) plan.world.spawnEntity(location, plan.type) else {
                val type = plan.type.entityClass?.asSubclass(LivingEntity::class.java)
                    ?: return MobSpawnResult.Failed("Spawner requires a living entity type: ${plan.type}")
                val check = java.util.function.Consumer<LivingEntity> { if (!origin.fits(it)) throw NoRoom() }
                spawnChecked(plan.world, location, type, check)
            }
        } catch (_: NoRoom) {
            return MobSpawnResult.Failed("No safe ground for this entity", OperationCode.CONDITION_FAILED)
        } catch (e: Exception) {
            return MobSpawnResult.Failed("Entity spawn failed: ${e.message ?: e.javaClass.simpleName}")
        }
        return try {
            val instanceId = UUID.randomUUID()
            MobIdentity.mark(entity, definition.id.toString(), instanceId)
            origin?.let { MobIdentity.markSpawner(entity, it.rule, it.wild) }
            summonOwner?.let { MobIdentity.markSummonOwner(entity, it.uniqueId) }
            if (batchId != null && executionId != null) MobIdentity.markSummonBatch(entity, batchId, executionId)
            tag?.let(entity::addScoreboardTag)
            // SpectrumMobs 管理的实体不能按原版远距离刷怪规则自动消失。
            entity.isPersistent = origin?.wild != true
            preventNaturalRemoval(entity)
            applyDefinition(entity, definition)
            definition.model?.takeIf { it.provider == "player-skin" }?.let { MannequinSkin.apply(entity, it) }
            phaseTracker.initialize(entity, definition)?.let { applyPhase(entity, definition, it) }
            definition.model?.let { MobIdentity.markModel(entity, it) }
            if (origin != null) {
                check(entity.isValid && !entity.isDead) { "Entity creation was cancelled" }
                origin.register(entity)
            }
            reportIntegrationFailures(
                MobIntegrationRegistry.notifySpawn(MobSpawnContext(entity, definition))
            )
            onSpawn(entity)
            if (!entity.isValid && !entity.isDead) {
                throw IllegalStateException("Entity creation was cancelled or the entity was removed during initialization")
            }
            MobSpawnResult.Spawned(entity, definition, instanceId)
        } catch (error: Exception) {
            MobIdentity.markSummonCleanup(entity)
            entity.remove()
            MobSpawnResult.Failed("Entity initialization failed for ${definition.id}: ${error.message ?: error.javaClass.simpleName}")
        }
    }

    /** 旧版 Bukkit 的生成前回调使用同名的 Bukkit Consumer。两条路径都在实体进入世界前校验。 */
    @Suppress("DEPRECATION")
    private fun spawnChecked(world: World, location: Location, type: Class<out LivingEntity>,
                             check: java.util.function.Consumer<LivingEntity>): Entity {
        return try {
            world.spawn(location, type, check)
        } catch (_: NoSuchMethodError) {
            val legacy = org.bukkit.util.Consumer<LivingEntity> { check.accept(it) }
            val method = World::class.java.getMethod("spawn", Location::class.java, Class::class.java, org.bukkit.util.Consumer::class.java)
            try { method.invoke(world, location, type, legacy) as Entity }
            catch (e: java.lang.reflect.InvocationTargetException) { throw e.targetException }
        }
    }

    fun summon(
        owner: Entity, id: String, location: Location,
        batchId: UUID? = null, executionId: UUID? = null, tag: String? = null
    ): MobSpawnResult {
        // 先校验配置，再检查容量，避免容量拒绝掩盖缺失定义等真正错误。
        val plan = when (val prepared = prepareSpawn(id, location)) {
            is SpawnPlan.Failed -> return prepared.result
            is SpawnPlan.Ready -> prepared
        }
        if (!owner.isValid || owner.isDead) {
            return MobSpawnResult.Failed("Summon owner is not available: ${owner.uniqueId}", OperationCode.PARENT_INACTIVE)
        }
        val ownerDefinition = findDefinition(owner)
        val maxActive = ownerDefinition?.summons?.maxActive ?: 16
        val active = summonedBy(owner.uniqueId).count { it.isValid }
        if (active >= maxActive) {
            return MobSpawnResult.Failed("Summon limit reached for ${MobIdentity.definitionId(owner) ?: owner.uniqueId}: $maxActive", OperationCode.CAPACITY)
        }
        return spawnPrepared(plan, location, owner, batchId, executionId, tag)
    }

    fun summonedBy(ownerId: UUID): List<Entity> = Bukkit.getWorlds()
        .flatMap { it.entities }
        .filter { it.isValid && !it.isDead && !MobIdentity.isSummonCleanup(it) && MobIdentity.summonOwner(it) == ownerId }

    fun cleanupSummons(owner: Entity, force: Boolean = false): Int {
        if (!force && MobIdentity.lifecycleOwner(owner) != null) return 0
        val cleanup = findDefinition(owner)?.summons?.cleanupOnDeath ?: true
        if (!cleanup) return 0
        val summons = summonedBy(owner.uniqueId)
        summons.forEach { MobIdentity.markSummonCleanup(it) }
        summons.forEach { cleanupSummons(it, force = true); it.remove() }
        return summons.size
    }

    fun cleanupSummonsInWorld(worldId: UUID): Int {
        val owners = Bukkit.getWorld(worldId)?.entities.orEmpty()
            .filter(MobIdentity::isManaged)
        return owners.sumOf(::cleanupSummons)
    }

    fun findDefinition(entity: Entity): MobDefinition? =
        MobIdentity.definitionId(entity)?.let(repository.current()::find)

    fun kill(id: String, uuid: String): MobKillResult {
        val definition = repository.current().find(id)
            ?: return MobKillResult.Failed("Mob definition not found: $id")
        val entityId = runCatching { UUID.fromString(uuid) }.getOrNull()
            ?: return MobKillResult.Failed("Invalid entity UUID: $uuid")
        val entity = Bukkit.getEntity(entityId)
            ?: return MobKillResult.Failed("Entity not found or not loaded: $uuid")
        val actualDefinition = MobIdentity.definitionId(entity)
        if (!actualDefinition.equals(definition.id.toString(), ignoreCase = true)) {
            return MobKillResult.Failed("Entity $uuid is not a managed mob of type ${definition.id}")
        }
        cleanupSummons(entity, force = true)
        entity.remove()
        return MobKillResult.Killed(entity, definition.id.toString())
    }

    fun killAll(): List<MobKillResult.Killed> = Bukkit.getWorlds()
        .flatMap { it.entities }
        .filter(MobIdentity::isManaged)
        .mapNotNull { entity ->
            val definitionId = MobIdentity.definitionId(entity) ?: return@mapNotNull null
            cleanupSummons(entity, force = true)
            entity.remove()
            MobKillResult.Killed(entity, definitionId)
        }

    fun updatePhase(entity: Entity, projectedHealth: Double): MobPhaseTransition? {
        val definition = findDefinition(entity) ?: return null
        val transition = phaseTracker.observe(entity, definition, projectedHealth) ?: return null
        applyPhase(entity, definition, transition.current)
        return transition
    }

    private fun applyDefinition(entity: Entity, definition: MobDefinition) {
        val living = entity as? LivingEntity ?: return
        val display = definition.display
        living.customName = ChatColor.translateAlternateColorCodes('&', display.name)
        living.isCustomNameVisible = display.nameVisible

        setAttribute(living, Attribute.GENERIC_MAX_HEALTH, definition.attributes.maxHealth)?.let {
            living.health = definition.attributes.maxHealth.coerceIn(0.0, it)
        }
        definition.attributes.attackDamage?.let { setAttribute(living, Attribute.GENERIC_ATTACK_DAMAGE, it) }
        definition.attributes.movementSpeed?.let { setAttribute(living, Attribute.GENERIC_MOVEMENT_SPEED, it) }
        definition.attributes.followRange?.let { setAttribute(living, Attribute.GENERIC_FOLLOW_RANGE, it) }
        definition.attributes.knockbackResistance?.let {
            setAttribute(living, Attribute.GENERIC_KNOCKBACK_RESISTANCE, it)
        }
        applyEquipment(living.equipment, definition.equipment)
    }

    fun applyPhase(entity: Entity, definition: MobDefinition, phase: MobPhase) {
        val living = entity as? LivingEntity ?: return
        val name = phase.displayName ?: definition.display.name
        living.customName = ChatColor.translateAlternateColorCodes('&', name)
        living.isCustomNameVisible = definition.display.nameVisible
        definition.attributes.attackDamage?.let { setAttribute(living, Attribute.GENERIC_ATTACK_DAMAGE, it) }
        definition.attributes.movementSpeed?.let { setAttribute(living, Attribute.GENERIC_MOVEMENT_SPEED, it) }
        definition.attributes.knockbackResistance?.let {
            setAttribute(living, Attribute.GENERIC_KNOCKBACK_RESISTANCE, it)
        }
        phase.attributes.attackDamage?.let { setAttribute(living, Attribute.GENERIC_ATTACK_DAMAGE, it) }
        phase.attributes.movementSpeed?.let { setAttribute(living, Attribute.GENERIC_MOVEMENT_SPEED, it) }
        phase.attributes.knockbackResistance?.let {
            setAttribute(living, Attribute.GENERIC_KNOCKBACK_RESISTANCE, it)
        }
    }

    private fun setAttribute(
        entity: LivingEntity,
        attribute: Attribute,
        value: Double
    ): Double? {
        val instance = entity.getAttribute(attribute) ?: return null
        instance.baseValue = value
        return instance.value
    }

    private fun applyEquipment(equipment: EntityEquipment?, definitions: Map<String, EquipmentDefinition>) {
        if (equipment == null) return
        // Native mannequins have equipment but Paper only exposes drop chances for Mob.
        val supportsDropChance = equipment.holder is org.bukkit.entity.Mob
        definitions.forEach { (slot, definition) ->
            val material = Material.matchMaterial(definition.material) ?: return@forEach
            val item = org.bukkit.inventory.ItemStack(material)
            when (slot.lowercase()) {
                "main-hand", "mainhand" -> {
                    equipment.setItemInMainHand(item)
                    if (supportsDropChance) equipment.setItemInMainHandDropChance(definition.dropChance.toFloat())
                }
                "off-hand", "offhand" -> {
                    equipment.setItemInOffHand(item)
                    if (supportsDropChance) equipment.setItemInOffHandDropChance(definition.dropChance.toFloat())
                }
                "head", "helmet" -> {
                    equipment.helmet = item
                    if (supportsDropChance) equipment.helmetDropChance = definition.dropChance.toFloat()
                }
                "chest", "chestplate" -> {
                    equipment.chestplate = item
                    if (supportsDropChance) equipment.chestplateDropChance = definition.dropChance.toFloat()
                }
                "legs", "leggings" -> {
                    equipment.leggings = item
                    if (supportsDropChance) equipment.leggingsDropChance = definition.dropChance.toFloat()
                }
                "feet", "boots" -> {
                    equipment.boots = item
                    if (supportsDropChance) equipment.bootsDropChance = definition.dropChance.toFloat()
                }
            }
        }
    }

    private fun resolveEntityType(raw: String): EntityType? {
        val normalized = raw.trim()
            .substringAfter(':')
            .replace('-', '_')
            .replace('.', '_')
            .uppercase()
        return runCatching { EntityType.valueOf(normalized) }.getOrNull()
    }

    private fun preventNaturalRemoval(entity: Entity) {
        // v12004 的映射没有把 getRemoveWhenFarAway 暴露成 Kotlin 属性，使用 Bukkit 接口方法反射兼容 mapped/universal 两套类。
        runCatching {
            entity.javaClass.getMethod("setRemoveWhenFarAway", Boolean::class.javaPrimitiveType)
                .invoke(entity, false)
        }
    }

    private fun reportIntegrationFailures(failures: List<org.ewsk.spectrummobs.integration.MobIntegrationFailure>) {
        failures.forEach { failure ->
            SpectrumMobsI18n.log(
                "error-integration-failed",
                failure.integrationId,
                failure.error.message ?: failure.error.javaClass.simpleName
            )
        }
    }
}
