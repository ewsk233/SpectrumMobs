package org.ewsk.spectrummobs.spawner

import org.bukkit.*
import org.bukkit.block.Block
import org.bukkit.entity.Entity
import org.bukkit.persistence.PersistentDataContainer
import org.bukkit.persistence.PersistentDataType
import org.ewsk.spectrummobs.config.*
import org.ewsk.spectrummobs.core.*
import org.ewsk.spectrummobs.mob.MobService
import org.ewsk.spectrummobs.mob.MobSpawnResult
import org.bukkit.entity.Zombie
import org.mockito.Mockito.*
import org.yaml.snakeyaml.Yaml
import java.io.File
import java.nio.file.Files
import java.util.UUID
import kotlin.random.Random
import kotlin.test.*

class SpawnerTest {
    private fun sample(name: String) = checkNotNull(javaClass.getResource("/examples/spawner-samples/spawners/$name.yml")).readText()
    private fun parse(raw: String) = SpawnerDefinitionParser.parse(Yaml().load(raw))
    private val fixed get() = parse(sample("forge_boss"))
    private val around get() = parse(sample("wilderness"))
    private val snapshot get() = fixed.mob.let { MobConfigSnapshot(mapOf(it to MobDefinition(it, "ZOMBIE"))) }
    private fun repo(dir: File) = SpawnerRepository(dir) { Yaml().load(it.readText()) }
    private fun temp(block: (File) -> Unit) {
        val dir = Files.createTempDirectory("spawner-test").toFile()
        try { block(dir) } finally { dir.deleteRecursively() }
    }

    @Test fun examplesAndPartialReloadValidateReferencesTimingAndRegionPaths() = temp { dir ->
        val files = listOf("forge_boss", "mine", "wilderness").associateWith { dir.resolve("$it.yml").apply { writeText(sample(it)) } }
        val repo = repo(dir)
        assertTrue(repo.reload(snapshot).diagnostics.isEmpty())
        assertEquals(3, repo.rules.size)
        files.getValue("mine").writeText(sample("mine").replace("y: 48", "y: -41"))
        files.getValue("forge_boss").writeText(sample("forge_boss").replace("respawn-delay:", "interval:"))
        val partial = repo.reload(snapshot)
        assertTrue(partial.applied)
        assertEquals(setOf("scope.region.max", "schedule.interval"), partial.diagnostics.map { it.path }.toSet())
        assertEquals(setOf(around.id), repo.rules.keys)
        val invalid = repo.reload(MobConfigSnapshot.empty())
        assertFalse(invalid.applied)
        assertTrue(invalid.diagnostics.any { it.source == "spawners/wilderness.yml" && it.path == "mob" })
        assertEquals(setOf(around.id), repo.rules.keys)
        files.values.forEach(File::delete)
        assertTrue(repo.reload(snapshot).applied)
        assertTrue(repo.rules.isEmpty())
    }

    private class Terrain : SpawnEnvironment {
        val spawned = mutableListOf<SpawnPoint>()
        var choose: (Double, Double, Double) -> SpawnPoint? = ::SpawnPoint
        var attempts = 0
        override fun ground(x: Double, y: Double, z: Double, region: SpawnRegion?): SpawnPoint? {
            attempts++
            return choose(x, y, z)
        }
        override fun nearCount(at: SpawnPoint, radius: Double) = spawned.count { it.distanceSquared(at) <= radius * radius }
        override fun spawn(at: SpawnPoint): SpawnStatus? { spawned += at; return null }
    }
    private fun player(n: Int, x: Double) = Anchor(UUID(0, n.toLong()), SpawnPoint(x, 12.0, 0.0))
    @Test fun sharedBudgetFairRotationNearbyCapAndNoCatchUp() {
        val terrain = Terrain()
        val cycle = SpawnerCycle(Random(1))
        val players = listOf(player(1, 0.0), player(2, 200.0), player(3, 400.0))
        val rule = around.copy(nearby = NearbyLimit(90.0, 1))
        cycle.run(rule, 20, players, 0, 0, terrain)
        assertEquals(2, terrain.spawned.size)
        assertTrue(terrain.spawned[0].x < 45 && terrain.spawned[1].x > 150)
        cycle.run(rule, 40, players, 2, 0, terrain)
        assertEquals(2, terrain.spawned.size)
        cycle.run(rule, 20000, players, 2, 0, terrain)
        assertEquals(3, terrain.spawned.size)
        assertTrue(terrain.spawned.last().x > 350)
        cycle.run(rule, 20300, players, 3, 0, terrain)
        assertEquals("nearby-full", cycle.status.key)
        cycle.run(rule, 20600, players, rule.maxAlive, 0, terrain)
        assertEquals("full", cycle.status.key)
    }

    @Test fun protectsPlayersAcrossRegionEdgeAndRejectsOutOfRegionOrMissingGround() {
        val p = listOf(player(1, 25.0), player(2, 53.0))
        val rule = around.copy(region = SpawnRegion(SpawnPoint(0.0, 11.0, -3.0), SpawnPoint(50.0, 13.0, 3.0)))
        for ((candidate, reason) in listOf(SpawnPoint(50.0, 12.0, 0.0) to "too-close",
            SpawnPoint(-2.0, 12.0, 0.0) to "no-ground", null to "no-ground")) {
            val terrain = Terrain().also { it.choose = { _, _, _ -> candidate } }
            val cycle = SpawnerCycle(Random(1))
            cycle.run(rule, 20, p, 0, 0, terrain)
            assertEquals(reason, cycle.status.key)
            assertEquals(8, terrain.attempts)
            assertTrue(terrain.spawned.isEmpty())
            cycle.run(rule, 400, p.drop(1), 0, 0, terrain)
            assertEquals("no-players", cycle.status.key)
        }
    }

    @Test fun fixedSlotDelaysAreIndependentDurableAndIdempotent() = temp { dir ->
        val file = dir.resolve("state")
        val ledger = FixedSpawnerLedger()
        val ids = List(3) { UUID.randomUUID() }
        val member = FixedMember(fixed.id, MemberChunk(UUID.randomUUID(), -2, 5), 300000)
        ids.forEach { ledger.members[it] = member }
        ledger.release(ids[0], 1200)
        ledger.release(ids[0], 1300)
        ledger.release(ids[1], 2200)
        ledger.save(file)
        val restored = FixedSpawnerLedger.load(file)
        assertEquals(mapOf(ids[2] to member), restored.members)
        assertEquals(2, restored.waiting(fixed.id, 301199))
        assertEquals(1, restored.waiting(fixed.id, 301200))
        assertEquals(0, restored.waiting(fixed.id, 302200))
        file.writeBytes(file.readBytes().dropLast(2).toByteArray())
        assertFails { FixedSpawnerLedger.load(file) }
    }

    private fun entity(world: World): Entity {
        val e = mock(Entity::class.java)
        val pdc = mock(PersistentDataContainer::class.java)
        `when`(e.uniqueId).thenReturn(UUID.randomUUID())
        `when`(e.world).thenReturn(world)
        `when`(e.location).thenReturn(Location(world, -2.0, 16.0, 48.0))
        `when`(e.isValid).thenReturn(true)
        `when`(e.persistentDataContainer).thenReturn(pdc)
        return e
    }

    @Test fun unloadedBossKeepsSlotAcrossRestartUntilEntitiesAreLoadedOrDeathIsConfirmed() = temp { dir ->
        val rules = dir.resolve("spawners").apply { mkdir() }
        rules.resolve("fixed.yml").writeText(sample("forge_boss"))
        val world = mock(World::class.java)
        `when`(world.uid).thenReturn(UUID.randomUUID())
        val chunk = mock(Chunk::class.java)
        `when`(world.getChunkAt(-1, 3)).thenReturn(chunk)
        val e = entity(world)
        val state = dir.resolve("state")
        var now = 1000L
        fun restart() = SpawnerService(repo(rules), MobService(MobConfigRepository(dir)), state,
            { now }, { world }, { world }, { null }, { emptyMap() }).also { it.reload(snapshot) }
        val before = restart()
        before.register(fixed, e)
        before.unloading(e)
        before.close()
        verify(e, never()).remove()
        val after = restart()
        fun info() = checkNotNull(after.info(fixed.id.toString()))
        after.tick(20)
        assertEquals("full", info().status)
        verify(world, never()).getChunkAt(-1, 3)
        `when`(world.isChunkLoaded(-1, 3)).thenReturn(true)
        after.tick(40)
        assertEquals(1, info().alive)
        `when`(chunk.isEntitiesLoaded).thenReturn(true)
        after.tick(60)
        assertEquals(0, info().alive)
        assertEquals("cooldown", info().status)
        after.removed(e)
        after.close()
        val again = restart()
        assertEquals(1, again.info(fixed.id.toString())!!.waiting)
        now += 300000
        again.tick(20)
        assertEquals("no-players", again.info(fixed.id.toString())!!.status)
    }

    @Test fun wildReclamationUsesRemoveAndWorldUnloadOnlyTouchesItsMembers() = temp { dir ->
        val world = mock(World::class.java)
        `when`(world.uid).thenReturn(UUID.randomUUID())
        val e = entity(world)
        val unloaded = entity(world)
        val other = entity(world)
        val rules = dir.resolve("spawners").apply { mkdir() }
        rules.resolve("wild.yml").writeText(sample("wilderness"))
        val service = SpawnerService(repo(rules), MobService(MobConfigRepository(dir)), dir.resolve("state"),
            { 1000 }, { world }, { world }, { null }, { emptyMap() })
        service.reload(snapshot)
        service.register(around, e)
        service.register(around.copy(id = fixed.id), unloaded)
        assertEquals(1, service.info(around.id.toString())!!.alive)
        service.unloading(other)
        verify(other, never()).remove()
        service.unloading(unloaded)
        verify(unloaded).remove()
        service.tick(20)
        service.tick(1200)
        verify(e, never()).remove()
        service.tick(1220)
        verify(e.persistentDataContainer).set(NamespacedKey("spectrummobs", "summon_cleanup"), PersistentDataType.BYTE, 1.toByte())
        verify(e).remove()
        assertEquals(0, service.info(around.id.toString())!!.alive)
    }

    @Test fun undergroundGroundSearchStaysAtPlayerLevelAndNeverLoadsMissingChunk() {
        val world = mock(World::class.java)
        assertNull(SpawnerGround.find(world, -1.0, -20.0, 1.0, null))
        verify(world, never()).getBlockAt(anyInt(), anyInt(), anyInt())
        val border = mock(WorldBorder::class.java)
        `when`(world.worldBorder).thenReturn(border)
        `when`(border.isInside(any(Location::class.java))).thenReturn(true)
        `when`(world.minHeight).thenReturn(-64)
        `when`(world.maxHeight).thenReturn(320)
        `when`(world.isChunkLoaded(-1, 0)).thenReturn(true)
        val air = mock(Block::class.java)
        val stone = mock(Block::class.java)
        `when`(air.isPassable).thenReturn(true)
        `when`(air.type).thenReturn(Material.AIR)
        `when`(stone.type).thenReturn(Material.STONE)
        val data = mock(org.bukkit.block.data.BlockData::class.java)
        `when`(stone.blockData).thenReturn(data)
        `when`(data.isFaceSturdy(org.bukkit.block.BlockFace.UP, org.bukkit.block.BlockSupport.FULL)).thenReturn(true)
        `when`(world.getBlockAt(anyInt(), anyInt(), anyInt())).thenAnswer {
            val y: Int = it.getArgument(1)
            assertTrue(y in -25..-16)
            if (y == -23) stone else air
        }
        assertEquals(SpawnPoint(-1.0, -22.0, 1.0), SpawnerGround.find(world, -1.0, -20.0, 1.0, null))
        verify(world, never()).getHighestBlockAt(anyInt(), anyInt())
    }

    @Test fun closeBlinkFindsTheOnlyAdjacentFloorCellAndRejectsOccupiedOrSealedRooms() {
        val world = mock(World::class.java)
        val border = mock(WorldBorder::class.java)
        `when`(world.worldBorder).thenReturn(border)
        `when`(border.isInside(any(Location::class.java))).thenReturn(true)
        `when`(world.minHeight).thenReturn(-64)
        `when`(world.maxHeight).thenReturn(320)
        `when`(world.isChunkLoaded(anyInt(), anyInt())).thenReturn(true)
        val stone = mock(Block::class.java)
        val support = mock(org.bukkit.block.data.BlockData::class.java)
        `when`(stone.type).thenReturn(Material.STONE)
        `when`(stone.blockData).thenReturn(support)
        `when`(support.isFaceSturdy(org.bukkit.block.BlockFace.UP, org.bukkit.block.BlockSupport.FULL)).thenReturn(true)
        val air = mock(Block::class.java)
        `when`(air.isPassable).thenReturn(true)
        `when`(air.type).thenReturn(Material.AIR)
        var spareCell = true
        `when`(world.getBlockAt(anyInt(), anyInt(), anyInt())).thenAnswer {
            val x = it.getArgument<Int>(0)
            val y = it.getArgument<Int>(1)
            val z = it.getArgument<Int>(2)
            if (z == -1 && y in 64..65 && (x == -2 || x == -1 && spareCell)) air else stone
        }
        val agent = mock(Zombie::class.java)
        `when`(agent.world).thenReturn(world)
        `when`(agent.location).thenReturn(Location(world, 10.5, 64.0, 5.5))
        `when`(agent.boundingBox).thenAnswer { org.bukkit.util.BoundingBox(10.2, 64.0, 5.2, 10.8, 65.8, 5.8) }
        val target = Location(world, -1.4, 64.0, -0.55)
        fun search() = SpawnerGround.nearbyLanding(target, 2) { SpawnerGround.fitsAt(agent, it) }
        assertEquals(Location(world, -0.5, 64.0, -0.5).toVector(), search()?.toVector())
        val occupant = mock(Zombie::class.java)
        `when`(world.getNearbyEntities(any(org.bukkit.util.BoundingBox::class.java))).thenReturn(listOf(occupant))
        assertNull(search())
        `when`(world.getNearbyEntities(any(org.bukkit.util.BoundingBox::class.java))).thenReturn(emptyList())
        spareCell = false
        assertNull(search())
    }

    @Test fun actualSpawnPathChecksDimensionsBeforeInsertionAndRegistersBeforeSpawnSkill() = temp { dir ->
        dir.resolve("mob.yml").writeText("mob")
        val definitions = MobConfigRepository(dir) { mapOf("schema-version" to 1, "id" to fixed.mob.toString(), "type" to "ZOMBIE") }
        assertIs<MobConfigReloadResult.Success>(definitions.reload())
        val world = mock(World::class.java)
        val candidate = mock(Zombie::class.java)
        val pdc = mock(PersistentDataContainer::class.java)
        `when`(candidate.persistentDataContainer).thenReturn(pdc)
        `when`(candidate.isValid).thenReturn(true)
        val at = Location(world, 0.5, 64.0, 0.5)
        val events = mutableListOf<String>()
        doAnswer {
            it.getArgument<java.util.function.Consumer<Zombie>>(2).accept(candidate)
            events += "insert"
            candidate
        }.`when`(world).spawn(eq(at), eq(Zombie::class.java), any<java.util.function.Consumer<Zombie>>())
        val service = MobService(definitions) { events += "spawn-skill" }
        fun spawn(fits: Boolean) = service.spawnFromSpawner(fixed.mob.toString(), at, fixed.id.toString(), false,
            { events += "check"; fits }) { events += "register" }
        assertEquals(OperationCode.CONDITION_FAILED, assertIs<MobSpawnResult.Failed>(spawn(false)).code)
        assertEquals(listOf("check"), events)
        events.clear()
        assertIs<MobSpawnResult.Spawned>(spawn(true))
        assertEquals(listOf("check", "insert", "register", "spawn-skill"), events)
        verify(pdc).set(NamespacedKey("spectrummobs", "spawner"), PersistentDataType.STRING, fixed.id.toString())
        verify(candidate).isPersistent = true
    }
}
