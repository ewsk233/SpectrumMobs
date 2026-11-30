package org.ewsk.spectrummobs.spawner

import org.ewsk.spectrummobs.core.ResourceId
import java.io.*
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

internal data class MemberChunk(val world: UUID, val x: Int, val z: Int)
internal data class FixedMember(val rule: ResourceId, val chunk: MemberChunk, val delayMs: Long)

/** 未加载的成员仍占名额；每只怪的补位期限独立，使用绝对时间跨重启恢复。 */
internal class FixedSpawnerLedger {
    val members = linkedMapOf<UUID, FixedMember>()
    private val deadlines = linkedMapOf<ResourceId, MutableList<Long>>()

    fun release(id: UUID, now: Long, delay: Long? = null) {
        val member = members.remove(id) ?: return
        deadlines.getOrPut(member.rule) { mutableListOf() }.add(now + (delay ?: member.delayMs))
    }

    fun prune(now: Long) {
        deadlines.values.forEach { times -> times.removeAll { it <= now } }
        deadlines.values.removeAll { it.isEmpty() }
    }

    fun waiting(rule: ResourceId, now: Long) = deadlines[rule].orEmpty().count { it > now }

    fun save(file: File) {
        val temp = Files.createTempFile(file.absoluteFile.parentFile.toPath(), "spawner-", ".tmp")
        try {
            FileOutputStream(temp.toFile()).use { stream ->
                val out = DataOutputStream(BufferedOutputStream(stream))
                out.writeInt(MAGIC)
                out.writeInt(members.size)
                members.forEach { (id, member) ->
                    out.uuid(id); out.writeUTF(member.rule.toString()); out.uuid(member.chunk.world)
                    out.writeInt(member.chunk.x); out.writeInt(member.chunk.z); out.writeLong(member.delayMs)
                }
                out.writeInt(deadlines.values.sumOf { it.size })
                deadlines.forEach { (rule, times) -> times.forEach { out.writeUTF(rule.toString()); out.writeLong(it) } }
                out.writeInt(MAGIC)
                out.flush()
                stream.fd.sync()
            }
            Files.move(temp, file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } finally {
            Files.deleteIfExists(temp)
        }
    }

    companion object {
        private const val MAGIC = 0x534d5301
        private fun DataOutputStream.uuid(id: UUID) { writeLong(id.mostSignificantBits); writeLong(id.leastSignificantBits) }
        private fun DataInputStream.uuid() = UUID(readLong(), readLong())
        private fun DataInputStream.rule() = ResourceId.parse(readUTF()) ?: throw IOException("Invalid spawner ID")
        fun load(file: File): FixedSpawnerLedger = FixedSpawnerLedger().apply {
            if (Files.notExists(file.toPath())) return@apply
            DataInputStream(file.inputStream().buffered()).use { input ->
                require(input.readInt() == MAGIC) { "Invalid spawner state header" }
                repeat(input.readInt().also { require(it >= 0) }) {
                    val id = input.uuid()
                    val entry = FixedMember(input.rule(), MemberChunk(input.uuid(), input.readInt(), input.readInt()), input.readLong())
                    require(entry.delayMs >= 0 && members.put(id, entry) == null) { "Invalid spawner member" }
                }
                repeat(input.readInt().also { require(it >= 0) }) {
                    deadlines.getOrPut(input.rule()) { mutableListOf() }.add(input.readLong().also { require(it >= 0) })
                }
                require(input.readInt() == MAGIC && input.read() == -1) { "Invalid spawner state trailer" }
            }
        }
    }
}
