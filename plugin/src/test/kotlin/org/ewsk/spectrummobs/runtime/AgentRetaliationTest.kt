package org.ewsk.spectrummobs.runtime

import org.bukkit.Bukkit
import org.bukkit.GameMode
import org.bukkit.Location
import org.bukkit.NamespacedKey
import org.bukkit.Server
import org.bukkit.World
import org.bukkit.entity.Entity
import org.bukkit.entity.LivingEntity
import org.bukkit.entity.Player
import org.bukkit.entity.Projectile
import org.bukkit.persistence.PersistentDataContainer
import org.bukkit.persistence.PersistentDataType
import org.bukkit.plugin.Plugin
import org.bukkit.projectiles.ProjectileSource
import org.ewsk.spectrummobs.api.MobMechanics.Type
import org.ewsk.spectrummobs.api.TickingMobMechanics
import org.ewsk.spectrummobs.config.MobConfigReloadResult
import org.ewsk.spectrummobs.config.MobConfigRepository
import org.ewsk.spectrummobs.integration.ExternalMechanics
import org.ewsk.spectrummobs.mob.MobIntervalService
import org.ewsk.spectrummobs.mob.MobTriggerRouter
import org.ewsk.spectrummobs.script.RuntimeEvent
import org.ewsk.spectrummobs.skill.SkillFileRepository
import org.ewsk.spectrummobs.skill.SkillReloadResult
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyDouble
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.yaml.snakeyaml.Yaml
import java.io.File
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AgentRetaliationTest {
    private val weapons = mapOf("matrix:agent" to 18, "matrix:rifle_agent" to 16)

    @Test
    fun unprovokedAgentsOnlyAcquirePlayersInsideTheirOwnDetectionRadius() {
        for ((mob, radius) in mapOf("matrix:agent" to 28, "matrix:rifle_agent" to 30)) simulate(mob) {
            near.location.x = radius + 1.0
            advance(24)
            assertTrue(aimed.isEmpty())
            near.location.x = radius.toDouble()
            advance(36)
            assertEquals(listOf(36), aimed)
        }
    }

    @Test
    fun distantShooterPreemptsNearPatrolTargetEvenOnItsFiringTickAndRepeatedHitsPreserveWindup() {
        for ((mob, windup) in weapons) simulate(mob) {
            advance(12 + windup - 1)
            assertEquals(listOf(12), aimed)
            hit(far)
            val start = tick + 2
            advance(start + 3)
            far.location.x += 1.0
            hit(far)
            advance(start + windup)
            assertEquals(listOf(12, start), aimed)
            assertEquals(listOf(Shot(start + windup, far)), shots)
            hit(far)
            if (mob == "matrix:agent") {
                advance(start + 55)
                assertEquals(listOf(18, 48, 55).map { Shot(start + it, far) }, shots)
            } else {
                advance(start + windup + 12)
                assertEquals(listOf(start + windup + 12), burstClosed)
            }
            assertTrue(blinks.isEmpty())
        }
    }

    @Test
    fun blockedShotsUseOnlySuccessfulLandingAndPreserveWindup() {
        for ((mob, windup) in weapons) simulate(mob) {
            blocked += far
            safeRadius = 2
            hit(far)
            advance(10 + windup)
            val distances = if (mob == "matrix:agent") listOf(7, 2) else listOf(10, 5, 2)
            assertEquals(distances.map { Blink(10, far, it) }, blinks)
            assertEquals(listOf(10), aimed)
            assertEquals(listOf(Shot(10 + windup, far)), shots)
        }
    }

    @Test
    fun lastClearLaneAndRenewedHitExtendMemoryThenPatrolReturnsAfterExpiry() = simulate("matrix:rifle_agent") {
        hit(far)
        advance(192)
        assertEquals(far, focus())
        blocked += far
        advance(351)
        assertEquals(far, focus())
        hit(far)
        advance(352)
        assertEquals(far, focus())
        advance(511)
        assertEquals(far, focus())
        advance(512)
        assertNull(focus())
        assertTrue(blinks.isNotEmpty() && blinks.all { it.target == far })
        assertTrue(shots.isNotEmpty() && shots.all { it.tick <= 192 && it.target == far })
        advance(580)
        assertEquals(near, shots.last().target)
    }

    @Test
    fun latestShooterWinsWithinOneTickAndNewDamageClosesRunningBurst() = simulate("matrix:rifle_agent") {
        hit(far)
        advance(18)
        assertEquals(listOf(Shot(18, far)), shots)
        advance(19)
        hit(near)
        hit(far)
        assertEquals(listOf(19), burstClosed)
        advance(37)
        assertEquals(Shot(37, far), shots.last())
        hit(near)
        advance(55)
        assertEquals(Shot(55, near), shots.last())
    }

    @Test
    fun deathAndWorldChangeDuringAimReleaseTheShooterEvenIfTheyReturn() {
        for (changesWorld in listOf(false, true)) simulate("matrix:rifle_agent") {
            hit(far)
            advance(17)
            if (changesWorld) {
                val otherWorld = mock(World::class.java)
                `when`(otherWorld.uid).thenReturn(UUID(0, 2))
                `when`(far.world).thenReturn(otherWorld)
            } else {
                `when`(far.isDead).thenReturn(true)
            }
            advance(18)
            assertNull(focus())
            `when`(far.world).thenReturn(world)
            `when`(far.isDead).thenReturn(false)
            advance(40)
            assertEquals(listOf(Shot(40, near)), shots)
        }
    }

    @Test
    fun onlyPositiveDamageFromAnEligiblePlayerOrTheirProjectileStartsRetaliation() = simulate("matrix:agent") {
        hit(null)
        hit(far, 0.0)
        hit(projectile(owner))
        `when`(near.gameMode).thenReturn(GameMode.CREATIVE)
        hit(near)
        `when`(far.gameMode).thenReturn(GameMode.SPECTATOR)
        hit(projectile(far))
        advance(3)
        assertNull(focus())
        assertTrue(aimed.isEmpty())
        `when`(far.gameMode).thenReturn(GameMode.ADVENTURE)
        val arrow = projectile(far)
        hit(arrow)
        `when`(arrow.isValid).thenReturn(false)
        advance(5)
        assertEquals(far, focus())
        `when`(far.isOnline).thenReturn(false)
        advance(25)
        assertNull(focus())
        assertTrue(shots.isEmpty())
    }

    private fun simulate(mob: String, scenario: Fixture.() -> Unit) {
        val field = Bukkit::class.java.getDeclaredField("server").apply { isAccessible = true }
        val previous = field.get(null)
        val server = mock(Server::class.java)
        field.set(null, server)
        try { Fixture(mob, server).scenario() } finally { field.set(null, previous) }
    }

    private data class Shot(val tick: Int, val target: Player)
    private data class Blink(val tick: Int, val target: Player, val distance: Int)

    private class Fixture(mob: String, private val server: Server) {
        val world = mock(World::class.java)
        val owner = entity(LivingEntity::class.java, 0.0)
        val near = player(10.0)
        val far = player(50.0)
        val blocked = mutableSetOf<Player>()
        val shots = mutableListOf<Shot>()
        val blinks = mutableListOf<Blink>()
        val aimed = mutableListOf<Int>()
        val burstClosed = mutableListOf<Int>()
        var safeRadius = 0
        var tick = 0
        private val registry = ExternalMechanics { true }
        private val runtime: SkillRuntimeService
        private val router: MobTriggerRouter
        private val intervals: MobIntervalService

        init {
            `when`(world.name).thenReturn("map")
            `when`(world.uid).thenReturn(UUID(0, 1))
            `when`(server.getWorld("map")).thenReturn(world)
            `when`(world.getNearbyEntities(any(Location::class.java), anyDouble(), anyDouble(), anyDouble()))
                .thenReturn(listOf(near, far))
            `when`(owner.persistentDataContainer.get(NamespacedKey("spectrummobs", "mob_definition"), PersistentDataType.STRING)).thenReturn(mob)
            val plugin = mock(Plugin::class.java)
            `when`(plugin.isEnabled).thenReturn(true)
            agentArsenalSignatures.forEach { (name, params) -> registry.register(plugin, name, params) { _, args ->
                when (name) {
                    "condition.arsenal.clear_shot" -> args["target"] !in blocked
                    "mechanic.arsenal.blink_to_shot", "mechanic.arsenal.blink_to_nearby_shot" -> {
                        val target = args.getValue("target") as Player
                        val distance = (args.getValue("distance") as Double).toInt()
                        blinks += Blink(tick, target, distance)
                        distance == safeRadius && blocked.remove(target)
                    }
                    "mechanic.arsenal.fire" -> shots.add(Shot(tick, args.getValue("target") as Player))
                    "mechanic.arsenal.aim" -> { if (args["enabled"] == true) aimed += tick; true }
                    else -> true
                }
            } }
            registry.registerTicking(plugin, "mechanic.arsenal.auto_fire", linkedMapOf("target" to Type.PLAYER, "duration" to Type.DURATION)) { _, args ->
                shots += Shot(tick, args.getValue("target") as Player)
                val end = tick + (args.getValue("duration") as Long)
                object : TickingMobMechanics.Effect {
                    override fun tick() = this@Fixture.tick < end
                    override fun close() { burstClosed += this@Fixture.tick }
                }
            }
            val pack = File(requireNotNull(javaClass.getResource("/examples/matrix-agent")).toURI())
            runtime = SkillRuntimeService(SkillFileRepository(pack.resolve("skills")), projectileService = ProjectileService(),
                summonMob = { error("Unexpected summon") })
            runtime.externalBindings = registry::bind
            assertEquals(emptyList(), assertIs<SkillReloadResult.Success>(runtime.reload()).diagnostics)
            val mobs = MobConfigRepository(pack.resolve("mobs"), fileReader = { it.reader().use { reader -> Yaml().load(reader) } })
            val definitions = assertIs<MobConfigReloadResult.Success>(mobs.reload(runtime::validateMobDefinition))
            assertEquals(emptyList(), definitions.diagnostics)
            assertEquals(setOf("matrix:agent", "matrix:rifle_agent"), definitions.snapshot.definitions.keys.map { it.toString() }.toSet())
            router = MobTriggerRouter(mobs, runtime)
            intervals = MobIntervalService(mobs, router)
            intervals.register(owner, 0)
        }

        fun hit(source: Entity?, damage: Double = 1.0) {
            router.trigger("damaged", owner, source, damage)
        }

        fun focus() = runtime.targetMemory.get(owner, tick.toLong())

        fun advance(until: Int) {
            while (tick < until) {
                tick++
                intervals.tick(tick.toLong())
                registry.tick()
                val failures = runtime.tick(tick.toLong()).filterIsInstance<RuntimeEvent.Failed>()
                assertTrue(failures.isEmpty(), failures.toString())
            }
        }

        fun projectile(shooter: ProjectileSource): Projectile = entity(Projectile::class.java, 0.0).also {
            `when`(it.shooter).thenReturn(shooter)
        }

        private fun player(x: Double) = entity(Player::class.java, x).also {
            val spigot = mock(Player.Spigot::class.java)
            `when`(it.spigot()).thenReturn(spigot)
            `when`(it.gameMode).thenReturn(GameMode.SURVIVAL)
            `when`(it.isOnline).thenReturn(true)
            `when`(it.locale).thenReturn("en_us")
        }

        private fun <T : Entity> entity(type: Class<T>, x: Double): T = mock(type).also {
            val id = UUID.randomUUID()
            val data = mock(PersistentDataContainer::class.java)
            `when`(it.uniqueId).thenReturn(id)
            `when`(it.isValid).thenReturn(true)
            `when`(it.location).thenReturn(Location(world, x, 64.0, 0.0))
            `when`(it.world).thenReturn(world)
            `when`(it.persistentDataContainer).thenReturn(data)
            `when`(server.getEntity(id)).thenReturn(it)
        }
    }
}
