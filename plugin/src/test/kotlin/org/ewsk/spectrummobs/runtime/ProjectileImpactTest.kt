package org.ewsk.spectrummobs.runtime

import org.bukkit.*
import org.bukkit.block.Block
import org.bukkit.block.BlockFace
import org.bukkit.block.data.BlockData
import org.bukkit.entity.Entity
import org.bukkit.entity.FallingBlock
import org.bukkit.entity.LivingEntity
import org.bukkit.persistence.PersistentDataContainer
import org.bukkit.util.RayTraceResult
import org.bukkit.util.Vector
import org.ewsk.spectrummobs.script.*
import org.ewsk.spectrummobs.skill.SkillFileRepository
import org.ewsk.spectrummobs.skill.SkillReloadResult
import org.mockito.Mockito.*
import java.nio.file.Files
import java.io.File
import java.util.UUID
import java.util.function.Predicate
import kotlin.test.*

class ProjectileImpactTest {
    private val forward = """mechanic.projectile.forward("STONE", 2, 7, 10t, 0.3, onHit = "spectrum:impact")"""
    private val impact = """skill impact {
        requires event.name == "projectile_hit"
        mechanic.test.record(event.hitType, event.hitPosition)
        wait 30t
    }"""

    @Test
    fun allLaunchModesUseActualCollisionAndRetainLinkedChildAfterParentReturns() {
        val shots = listOf(forward,
            """mechanic.projectile.launch(caster.position, target.position, "STONE", 2, 7, 10t, 0.3, false, "spectrum:impact")""",
            """mechanic.projectile.homing(target, "STONE", 2, 0.4, 7, 10t, 0.3, onHit = "spectrum:impact")""")
        for (shot in shots) for (wall in listOf(false, true)) fixture(shot) { f ->
            val parent = f.fire()
            f.blockHit = wall
            f.tick(2)
            f.tick(3)
            val hit = f.seen.single()
            assertEquals(if (wall) "block" else "entity", hit.kind)
            assertEquals(RuntimeValue.PositionValue(0.0, 64.0, 1.75, "world"), hit.point)
            assertEquals(if (wall) RuntimeValue.NullValue else f.runtime.runtimeEntity(f.interceptor), hit.context.target)
            assertEquals(f.owner.uniqueId.toString(), (hit.context.caster as RuntimeValue.EntityValue).id)
            assertEquals(parent, hit.context.rootExecutionId)
            assertEquals(parent, hit.context.parentExecutionId)
            assertEquals(2, hit.context.skillDepth)
            verify(f.interceptor, times(if (wall) 0 else 1)).damage(7.0, f.owner)
            verify(f.shots.single()).remove()
            assertEquals(2, f.runtime.cancelExecution(parent, "interrupt"))
            assertTrue(f.runtime.activeSkills().isEmpty())
        }
    }

    @Test
    fun cleanupTimeoutMissAndCancelledParentCannotStartImpactSkills() {
        for (end in listOf("timeout", "cancel", "retained", "world", "missing", "caster")) {
            val body = if (end == "retained") "cleanupOnCancel = false\n$forward" else forward
            fixture(body) { f ->
                val parent = f.fire()
                when (end) {
                    "timeout" -> {
                        f.miss = true
                        f.tick(2)
                        verify(f.shots.single()).teleport(Location(f.world, 0.0, 64.0, 2.0))
                        f.miss = false
                    }
                    "cancel", "retained" -> f.runtime.cancelExecution(parent, "interrupt")
                    "world" -> f.runtime.cancelByWorld(f.world.uid.toString(), "world unload")
                    "missing" -> `when`(f.shots.single().isValid).thenReturn(false)
                    "caster" -> `when`(f.owner.isDead).thenReturn(true)
                }
                f.tick(if (end == "timeout") 11 else 3)
                assertTrue(f.seen.isEmpty(), end)
                assertTrue(f.runtime.activeSkills().isEmpty(), end)
                verify(f.shots.single()).remove()
            }
        }
    }

    @Test
    fun damageCanCancelParentDuringImpactAndReloadCannotRetargetAnInFlightShot() {
        fixture(forward) { f ->
            val parent = f.fire()
            doAnswer { f.runtime.cancelExecution(parent, "phase transition"); null }.`when`(f.interceptor).damage(7.0, f.owner)
            f.tick(2)
            assertTrue(f.seen.isEmpty())
            assertTrue(f.runtime.activeSkills().isEmpty())
        }
        fixture(forward) { f ->
            f.fire()
            f.dir.resolve("impact.sms").writeText("""skill impact { mechanic.test.record("new", event.hitPosition) }""")
            assertIs<SkillReloadResult.Success>(f.runtime.reload())
            f.tick(2)
            assertEquals("entity", f.seen.single().kind)
        }
    }

    @Test
    fun blockPlacementAndImpactSkillAreIndependentAndZeroDamageDoesNotRaiseAttack() {
        for (place in listOf(false, true)) fixture(forward.replace("onHit =", "placeOnHit = $place, onHit =")) { f ->
            f.blockHit = true
            f.fire()
            f.tick(2)
            assertEquals("block", f.seen.single().kind)
            verify(f.landing, times(if (place) 1 else 0)).setBlockData(any(BlockData::class.java))
        }
        fixture(forward.replace("2, 7,", "2, 0,")) { f ->
            f.fire()
            f.tick(2)
            assertEquals("entity", f.seen.single().kind)
            verify(f.interceptor, never()).damage(anyDouble(), eq(f.owner))
        }
    }

    @Test
    fun invalidBindingsFailBeforeLaunchAndDeferredDepthErrorsRemainVisible() {
        for (child in listOf(null, "skill impact(required: Number) { wait 1t }")) fixture(forward, child) { f ->
            f.cast()
            assertContains(f.runtime.tick(1).filterIsInstance<RuntimeEvent.Failed>().single().message, "onHit")
            assertTrue(f.shots.isEmpty())
        }
        fixture(forward, impact, RuntimeLimits(maxCallDepth = 1)) { f ->
            f.fire()
            f.runtime.tick(2)
            assertContains(f.errors.single().message!!, "depth_limit")
            assertTrue(f.runtime.activeSkills().isEmpty())
        }
        fixture(forward, "skill impact { requires false; wait 1t }") { f ->
            f.fire()
            f.tick(2)
            assertTrue(f.runtime.activeSkills().isEmpty())
        }
    }

    private fun fixture(body: String, child: String? = impact, limits: RuntimeLimits = RuntimeLimits(), test: (Fixture) -> Unit) {
        val dir = Files.createTempDirectory("spectrum-projectile-impact").toFile()
        val field = Bukkit::class.java.getDeclaredField("server").apply { isAccessible = true }
        val old = field.get(null)
        val server = mock(Server::class.java)
        field.set(null, server)
        try {
            dir.resolve("shot.sms").writeText("skill shot {\n$body\n}")
            child?.let { dir.resolve("impact.sms").writeText(it) }
            test(Fixture(dir, server, limits))
        } finally { field.set(null, old); dir.deleteRecursively() }
    }

    private data class Seen(val context: RuntimeContext, val kind: String, val point: RuntimeValue)
    private class Fixture(val dir: File, server: Server, limits: RuntimeLimits) {
        val world: World = mock(World::class.java)
        private fun living(z: Double): LivingEntity {
            val entity = mock(LivingEntity::class.java)
            `when`(entity.uniqueId).thenReturn(UUID.randomUUID())
            `when`(entity.world).thenReturn(world)
            `when`(entity.isValid).thenReturn(true)
            `when`(entity.health).thenReturn(20.0)
            val at = Location(world, 0.0, 64.0, z)
            `when`(entity.location).thenReturn(at)
            `when`(entity.eyeLocation).thenReturn(at)
            val pdc = mock(PersistentDataContainer::class.java)
            `when`(entity.persistentDataContainer).thenReturn(pdc)
            return entity
        }
        val owner = living(0.0)
        val interceptor = living(2.5)
        val aimed = living(8.0)
        val seen = mutableListOf<Seen>()
        val errors = mutableListOf<Exception>()
        val shots = mutableListOf<FallingBlock>()
        val landing: Block = mock(Block::class.java)
        var blockHit = false
        var miss = false
        val runtime: SkillRuntimeService
        init {
            `when`(world.uid).thenReturn(UUID(0, 1))
            `when`(world.name).thenReturn("world")
            `when`(server.getWorld("world")).thenReturn(world)
            for (entity in listOf(owner, aimed, interceptor)) `when`(server.getEntity(entity.uniqueId)).thenReturn(entity)
            val data = mock(BlockData::class.java)
            `when`(data.clone()).thenReturn(data)
            `when`(server.createBlockData(Material.STONE)).thenReturn(data)
            `when`(world.spawnFallingBlock(any(Location::class.java), any(BlockData::class.java))).thenAnswer { call ->
                val shot = mock(FallingBlock::class.java)
                val id = UUID.randomUUID()
                val pdc = mock(PersistentDataContainer::class.java)
                var pos: Location = call.getArgument(0)
                `when`(shot.uniqueId).thenReturn(id)
                `when`(shot.world).thenReturn(world)
                `when`(shot.location).thenAnswer { pos.clone() }
                `when`(shot.teleport(any(Location::class.java))).thenAnswer { pos = it.getArgument(0); true }
                `when`(shot.persistentDataContainer).thenReturn(pdc)
                `when`(shot.isValid).thenReturn(true)
                `when`(shot.blockData).thenReturn(data)
                `when`(server.getEntity(id)).thenReturn(shot)
                shots.add(shot)
                shot
            }
            val block = mock(Block::class.java)
            `when`(block.getRelative(BlockFace.NORTH)).thenReturn(landing)
            `when`(landing.type).thenReturn(Material.AIR)
            `when`(world.rayTrace(any(Location::class.java), any(Vector::class.java), eq(2.0),
                eq(FluidCollisionMode.NEVER), eq(true), eq(0.3), any())).thenAnswer {
                val filter = it.getArgument<Predicate<Entity>>(6)
                assertFalse(filter.test(owner))
                assertTrue(filter.test(interceptor))
                val point = Vector(0.0, 64.0, 1.75)
                when {
                    miss -> null
                    blockHit -> RayTraceResult(point, block, BlockFace.NORTH)
                    else -> RayTraceResult(point, interceptor)
                }
            }
            runtime = SkillRuntimeService(SkillFileRepository(dir), limits = limits,
                projectileService = ProjectileService { _, _, error -> errors += error }, summonMob = { error("not used") },
                extendApi = { register("mechanic.test.record", listOf(FunctionParameter("kind", ScriptType.Text),
                    FunctionParameter("point", ScriptType.Position)), ScriptType.Unit) { ctx, args ->
                    seen += Seen(ctx, (args[0].value as RuntimeValue.TextValue).value, args[1].value)
                    RuntimeValue.UnitValue
                } })
            assertTrue(assertIs<SkillReloadResult.Success>(runtime.reload()).diagnostics.isEmpty())
        }
        fun cast() = assertIs<SkillCastResult.Started>(runtime.cast("spectrum:shot", owner, mapOf("target" to runtime.runtimeEntity(aimed))))
        fun fire(): UUID = UUID.fromString(cast().executionId).also { tick(1); assertEquals(1, shots.size) }
        fun tick(t: Long) {
            val events = runtime.tick(t)
            assertTrue(events.none { it is RuntimeEvent.Failed }, events.toString())
            assertTrue(errors.isEmpty(), errors.toString())
        }
    }
}
