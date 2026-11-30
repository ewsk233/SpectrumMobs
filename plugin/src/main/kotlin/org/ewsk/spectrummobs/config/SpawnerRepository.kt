package org.ewsk.spectrummobs.config

import org.ewsk.spectrummobs.core.*
import taboolib.module.configuration.Configuration
import java.io.File

class SpawnerRepository(
    private val directory: File,
    private val read: (File) -> Map<String, Any?> = { Configuration.loadFromFile(it).toPlainMap() }
) {
    var rules: Map<ResourceId, SpawnerDefinition> = emptyMap()
        private set

    data class Reload(val applied: Boolean, val diagnostics: List<ConfigurationDiagnostic>)

    fun reload(mobs: MobConfigSnapshot): Reload {
        val next = linkedMapOf<ResourceId, SpawnerDefinition>()
        val errors = mutableListOf<ConfigurationDiagnostic>()
        if (!directory.isDirectory && !directory.mkdirs()) return Reload(false, listOf(
            ConfigurationDiagnostic("spawners/", "", "Unable to open spawner directory")))
        val files = directory.walkTopDown().onFail { file, error ->
            errors += ConfigurationDiagnostic(file.name, "", "Unable to list directory: ${error.message}")
        }.filter { it.isFile && it.extension.lowercase() in setOf("yml", "yaml") }
            .sortedBy { it.relativeTo(directory).invariantSeparatorsPath }.toList()
        if (errors.isNotEmpty()) return Reload(false, errors)
        for (file in files) {
            val source = "spawners/${file.relativeTo(directory).invariantSeparatorsPath}"
            try {
                val definition = SpawnerDefinitionParser.parse(read(file))
                if (definition.mob !in mobs.definitions) throw SpawnerConfigError("mob", "Unknown mob: ${definition.mob}")
                if (next.putIfAbsent(definition.id, definition) != null) throw SpawnerConfigError("id", "Duplicate spawner ID: ${definition.id}")
            } catch (e: Exception) {
                errors += ConfigurationDiagnostic(source, (e as? SpawnerConfigError)?.path ?: "", e.message ?: e.javaClass.simpleName)
            }
        }
        if (next.isEmpty() && errors.isNotEmpty()) return Reload(false, errors)
        rules = next.toMap()
        return Reload(true, errors)
    }
}
