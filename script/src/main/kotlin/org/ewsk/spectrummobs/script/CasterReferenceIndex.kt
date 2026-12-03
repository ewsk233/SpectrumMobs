package org.ewsk.spectrummobs.script

import java.util.Collections
import java.util.TreeMap

/** 同一实体使用最早存活作用域的引用，保留平台遍历施法者时的顺序。 */
internal class CasterReferenceIndex {
    private val ownersByEntity = mutableMapOf<String, LinkedHashMap<Long, RuntimeValue.EntityValue>>()
    private val representatives = TreeMap<Long, RuntimeValue.EntityValue>()
    private var cached: List<RuntimeValue.EntityValue>? = null

    fun add(order: Long, value: RuntimeValue) {
        val entity = value as? RuntimeValue.EntityValue ?: return
        val owners = ownersByEntity.getOrPut(entity.id) { linkedMapOf() }
        if (owners.isEmpty()) {
            representatives[order] = entity
            cached = null
        }
        owners[order] = entity
    }

    fun remove(order: Long, value: RuntimeValue) {
        val entity = value as? RuntimeValue.EntityValue ?: return
        val owners = ownersByEntity.getValue(entity.id)
        owners.remove(order)
        if (representatives.remove(order) == null) return
        val next = owners.entries.firstOrNull()
        if (next == null) ownersByEntity.remove(entity.id) else representatives[next.key] = next.value
        cached = null
    }

    fun snapshot(): List<RuntimeValue.EntityValue> =
        cached ?: Collections.unmodifiableList(ArrayList(representatives.values)).also { cached = it }
}
