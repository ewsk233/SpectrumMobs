package org.ewsk.spectrummobs.runtime

import org.bukkit.World
import org.bukkit.entity.Entity
import org.bukkit.entity.Player
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TargetMemoryTest {
    private val entities = mutableMapOf<UUID, Entity>()
    private val memory = TargetMemory(entities::get)
    private val world = world()
    private val other = world()

    @Test
    fun individualCastersRememberArbitraryEntitiesRenewAndExpireAtTheExactDeadline() {
        val first = entity()
        val second = entity()
        val target = entity()
        assertTrue(memory.remember(first, target, 10, 5))
        assertTrue(memory.remember(second, target, 8, 7))
        assertTrue(memory.remember(first, target, 20, 10))
        val current = entity(id = target.uniqueId)
        memory.expire(15)
        assertNull(memory.get(second, 15))
        assertEquals(current, memory.get(first, 29))
        memory.expire(30)
        assertNull(memory.get(first, 30))
    }

    @Test
    fun forgettingAnEntityClearsEveryReferenceInEitherRoleAndRetargetingRemovesOldReferences() {
        val a = entity()
        val b = entity()
        val c = entity()
        val d = entity()
        for (owner in listOf(a, b, c)) memory.remember(owner, d, 60, 0)
        memory.remember(a, b, 60, 0)
        memory.remember(d, c, 12, 0)
        memory.forgetEntity(d)
        assertNull(memory.get(d, 3))
        assertNull(memory.get(b, 3))
        assertNull(memory.get(c, 3))
        assertEquals(b, memory.get(a, 3))
        memory.forgetEntity(b)
        assertNull(memory.get(a, 3))
        memory.expire(100)
    }

    @Test
    fun invalidEntitiesCannotOverwriteFocusAndLifecycleChangesNeverResurrectIt() {
        val a = entity()
        val b = entity()
        val foreign = entity(other)
        val player = mock(Player::class.java)
        `when`(player.isValid).thenReturn(true)
        assertTrue(memory.remember(a, b, 6, 0))
        assertFalse(memory.remember(a, null, 6, 0))
        assertFalse(memory.remember(a, player, 6, 0))
        assertFalse(memory.remember(a, foreign, 6, 0))
        assertFailsWith<IllegalArgumentException> { memory.remember(a, b, 0, 0) }
        assertEquals(b, memory.get(a, 1))
        `when`(b.world).thenReturn(other)
        assertNull(memory.get(a, 2))
        `when`(b.world).thenReturn(world)
        assertNull(memory.get(a, 3))
        memory.remember(a, b, 6, 3)
        `when`(b.isDead).thenReturn(true)
        assertNull(memory.get(a, 4))
        `when`(b.isDead).thenReturn(false)
        assertNull(memory.get(a, 5))
        memory.remember(a, b, 6, 5)
        `when`(a.isValid).thenReturn(false)
        assertNull(memory.get(a, 6))
    }

    @Test
    fun worldUnloadsAndShutdownReleaseMemoryEvenWhenEntitiesStayResolvable() {
        val a = entity()
        val b = entity()
        val c = entity(other)
        val d = entity(other)
        memory.remember(a, b, 20, 0)
        memory.remember(c, d, 20, 0)
        memory.forgetWorld(world.uid)
        assertNull(memory.get(a, 1))
        assertEquals(d, memory.get(c, 1))
        memory.clear()
        assertNull(memory.get(c, 1))
    }

    private fun world(): World = mock(World::class.java).also { `when`(it.uid).thenReturn(UUID.randomUUID()) }

    private fun entity(at: World = world, id: UUID = UUID.randomUUID()): Entity = mock(Entity::class.java).also {
        `when`(it.uniqueId).thenReturn(id)
        `when`(it.world).thenReturn(at)
        `when`(it.isValid).thenReturn(true)
        entities[id] = it
    }
}
