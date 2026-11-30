package org.ewsk.spectrummobs.skill

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.ewsk.spectrummobs.config.MobConfigReloadResult
import org.ewsk.spectrummobs.config.MobConfigRepository
import org.ewsk.spectrummobs.runtime.ProjectileService
import org.ewsk.spectrummobs.runtime.SkillRuntimeService
import org.yaml.snakeyaml.Yaml
import java.io.File

class SkillFileRepositoryTest {
    @Test
    fun parameterizedSkillsAndImportedRulesCompileAsOneSnapshot() {
        val directory = Files.createTempDirectory("spectrum-parameterized-snapshot-").toFile()
        try {
            val combat = directory.resolve("spectrum/combat.sms")
            combat.parentFile.mkdirs()
            combat.writeText("""
                fn double(value: Number): Number {
                    return value * 2
                }
            """.trimIndent())
            val skill = directory.resolve("spectrum/attack.sms")
            skill.writeText("""
                import "spectrum:combat" as combat
                skill attack(radius: Number = 5, damage: Number = 12) {
                    requires radius > 0
                    let amount = combat.double(damage)
                    wait 1t
                }
            """.trimIndent())
            val result = assertIs<SkillReloadResult.Success>(SkillFileRepository(directory).reload())
            val compiled = result.snapshot.skills.getValue(org.ewsk.spectrummobs.core.ResourceId.parse("spectrum:attack")!!)
            assertEquals(listOf("radius", "damage"), compiled.parameters.map { it.name })
            assertEquals(setOf("combat.double"), result.snapshot.rulesBySkill.values.single().keys)
            assertTrue(result.snapshot.rules.containsKey("spectrum:combat.double"))
            assertEquals(emptyList(), result.diagnostics)
        } finally { directory.deleteRecursively() }
    }

    @Test
    fun missingRuleImportDoesNotInvalidateUnrelatedSkillFiles() {
        val directory = Files.createTempDirectory("spectrum-rule-partial-").toFile()
        try {
            directory.resolve("spectrum/valid.sms").apply {
                parentFile.mkdirs()
                writeText("skill valid(radius: Number = 5) { wait 1t }")
            }
            directory.resolve("spectrum/broken.sms").writeText("import \"spectrum:missing\" as missing\nskill broken { requires missing.ok(caster) }")
            val result = assertIs<SkillReloadResult.Success>(SkillFileRepository(directory).reload())
            assertEquals(setOf("spectrum:valid"), result.snapshot.skills.keys.map { it.toString() }.toSet())
            assertTrue(result.diagnostics.any { it.message.contains("Imported rule module") })
        } finally { directory.deleteRecursively() }
    }

    @Test
    fun cyclicRuleModulesAreRejectedWithoutBlockingUnrelatedSkills() {
        val directory = Files.createTempDirectory("spectrum-rule-cycle-").toFile()
        try {
            directory.resolve("spectrum/a.sms").apply { parentFile.mkdirs(); writeText("import \"spectrum:b\" as b\nfn a(): Boolean { return b.b() }") }
            directory.resolve("spectrum/b.sms").writeText("import \"spectrum:a\" as a\nfn b(): Boolean { return a.a() }")
            directory.resolve("spectrum/valid.sms").writeText("skill valid { wait 1t }")
            val result = assertIs<SkillReloadResult.Success>(SkillFileRepository(directory).reload())
            assertEquals(setOf("spectrum:valid"), result.snapshot.skills.keys.map { it.toString() }.toSet())
            assertTrue(result.diagnostics.any { it.message.contains("Circular rule module import") })
        } finally { directory.deleteRecursively() }
    }
    @Test
    fun starterAndEachOptionalPackLoadIndependentlyWithAllReferences() {
        for ((prefix, mobIds) in mapOf(
            "" to setOf("ember_guardian"),
            "/examples/manuscript" to setOf("manuscript_silence", "manuscript_pillar", "manuscript_fragment", "manuscript_core"),
            "/examples/magma-lord" to setOf("magma_lord", "magma_minion"),
            "/examples/skill-samples" to emptySet()
        )) {
            val directory = File(assertNotNull(javaClass.getResource("$prefix/skills")).toURI())
            val runtime = SkillRuntimeService(SkillFileRepository(directory), projectileService = ProjectileService(),
                summonMob = { error("Loading definitions must not spawn entities") })
            val skills = assertIs<SkillReloadResult.Success>(runtime.reload())
            assertEquals(emptyList(), skills.diagnostics, prefix)
            val files = directory.walkTopDown().filter { it.isFile && it.extension == "sms" }.toList()
            assertEquals(files.count { Regex("(?m)^\\s*skill\\s+").containsMatchIn(it.readText()) }, skills.snapshot.skills.size)
            val skillIds = skills.snapshot.skills.keys.map { it.toString() }.toSet()
            if (prefix.isEmpty()) assertEquals(setOf("spectrum:flame_nova", "spectrum:boss_warning"), skillIds)
            if (mobIds.isNotEmpty()) {
                val mobs = File(assertNotNull(javaClass.getResource("$prefix/mobs")).toURI())
                val repo = MobConfigRepository(mobs, fileReader = { file -> file.reader().use { Yaml().load(it) } })
                val result = assertIs<MobConfigReloadResult.Success>(repo.reload(runtime::validateMobDefinition))
                assertEquals(emptyList(), result.diagnostics, prefix)
                assertEquals(mobIds.map { "spectrum:$it" }.toSet(), result.snapshot.definitions.keys.map { it.toString() }.toSet())
            }
            // 这些示例用字面量调用子技能和召唤物；重构示例包不能留下悬空的运行时引用。
            val literalCall = Regex("""mechanic\.(skills\.cast|mob\.summon)\(\s*(?:id\s*=\s*)?"([^"]+)"""")
            val impactBinding = Regex("""\bonHit\s*=\s*"([^"]+)"""")
            files.forEach { file ->
                val source = file.readText()
                for ((call, id) in literalCall.findAll(source).map { it.destructured }) {
                    assertTrue(if (call == "skills.cast") id in skillIds else mobIds.any { id == "spectrum:$it" }, "${file.name}: $id")
                }
                impactBinding.findAll(source).forEach { assertTrue(it.groupValues[1] in skillIds, "${file.name}: ${it.value}") }
            }
        }
    }

    @Test
    fun invalidReloadKeepsPreviousSkillSnapshot() {
        val directory = Files.createTempDirectory("spectrum-skills-").toFile()
        try {
            val file = directory.resolve("spectrum/test.sms")
            file.parentFile.mkdirs()
            file.writeText("skill test { wait 1t }\n")

            val repository = SkillFileRepository(directory)
            val first = assertIs<SkillReloadResult.Success>(repository.reload())
            assertEquals(1, first.snapshot.skills.size)
            assertEquals("spectrum:test", first.snapshot.skills.keys.single().toString())

            file.writeText("skill broken { wait 5 }\n")
            assertIs<SkillReloadResult.Failure>(repository.reload())
            assertEquals(first.snapshot, repository.current())
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun invalidSkillDoesNotBlockOtherSkills() {
        val directory = Files.createTempDirectory("spectrum-partial-skills-").toFile()
        try {
            val valid = directory.resolve("spectrum/valid.sms")
            valid.parentFile.mkdirs()
            valid.writeText("skill valid { wait 1t }\n")
            val invalid = directory.resolve("spectrum/invalid.sms")
            invalid.writeText("skill invalid { wait 5 }\n")

            val result = assertIs<SkillReloadResult.Success>(SkillFileRepository(directory).reload())
            assertEquals(setOf("spectrum:valid"), result.snapshot.skills.keys.map { it.toString() }.toSet())
            assertEquals(1, result.diagnostics.size)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun bundledFeedbackSkillCompiles() {
        val resource = assertNotNull(javaClass.getResource("/skills/spectrum/boss_warning.sms"))
        val directory = Files.createTempDirectory("spectrum-bundled-skills-").toFile()
        try {
            val file = directory.resolve("spectrum/boss_warning.sms")
            file.parentFile.mkdirs()
            resource.openStream().use { input -> file.outputStream().use { output -> input.copyTo(output) } }
            val result = assertIs<SkillReloadResult.Success>(SkillFileRepository(directory).reload())
            assertEquals("spectrum:boss_warning", result.snapshot.skills.keys.single().toString())
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun bundledBlueFlameRingSkillCompiles() {
        val resource = assertNotNull(javaClass.getResource("/examples/skill-samples/skills/spectrum/blue_flame_ring.sms"))
        val directory = Files.createTempDirectory("spectrum-blue-ring-skills-").toFile()
        try {
            val file = directory.resolve("spectrum/blue_flame_ring.sms")
            file.parentFile.mkdirs()
            resource.openStream().use { input -> file.outputStream().use { output -> input.copyTo(output) } }
            val result = assertIs<SkillReloadResult.Success>(SkillFileRepository(directory).reload())
            assertEquals("spectrum:blue_flame_ring", result.snapshot.skills.keys.single().toString())
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun bundledMagmaBossSkillsCompileTogether() {
        val names = listOf(
            "magma_lord_intro",
            "magma_lord_bolt",
            "magma_lord_wave",
            "magma_lord_summon",
            "magma_lord_rebuke",
            "magma_lord_phase_heated",
            "magma_lord_phase_overheated",
            "magma_minion_bolt",
            "magma_minion_pulse"
        )
        val directory = Files.createTempDirectory("spectrum-magma-boss-skills-").toFile()
        try {
            names.forEach { name ->
                val file = directory.resolve("spectrum/$name.sms")
                file.parentFile.mkdirs()
                assertNotNull(javaClass.getResourceAsStream("/examples/magma-lord/skills/spectrum/$name.sms")).use { input ->
                    input.copyTo(file.outputStream())
                }
            }
            val result = assertIs<SkillReloadResult.Success>(SkillFileRepository(directory).reload())
            assertEquals(names.size, result.snapshot.skills.size, result.diagnostics.joinToString())
            assertEquals(emptyList(), result.diagnostics)
        } finally {
            directory.deleteRecursively()
        }
    }
}
