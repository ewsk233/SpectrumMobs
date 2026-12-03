import io.izzel.taboolib.gradle.Basic
import io.izzel.taboolib.gradle.Bukkit
import io.izzel.taboolib.gradle.BukkitHook
import io.izzel.taboolib.gradle.BukkitUtil
import io.izzel.taboolib.gradle.CommandHelper
import io.izzel.taboolib.gradle.I18n
import io.izzel.taboolib.gradle.Metrics
import io.izzel.taboolib.gradle.MinecraftChat
import org.gradle.jvm.tasks.Jar

plugins {
    java
    kotlin("jvm")
    id("io.izzel.taboolib")
}
taboolib {
    env {
        install(Basic)
        install(BukkitHook)
        install(BukkitUtil)
        install(CommandHelper)
        install(I18n)
        install(MinecraftChat)
        install(Bukkit)
        install(Metrics)
    }
    description {
        name = "SpectrumMobs"
        contributors {
            name("ewsk")
        }
    }
    version {
        taboolib = "6.3.0-0e96352"
    }
}

dependencies {
    compileOnly(kotlin("stdlib"))
    compileOnly("ink.ptms.core:v12004:12004:mapped")
    compileOnly("ink.ptms.core:v12004:12004:universal")
    testImplementation("ink.ptms.core:v12004:12004:mapped")
    testImplementation("ink.ptms.core:v12004:12004:universal")
    testRuntimeOnly("com.google.guava:guava:32.1.2-jre")
    testRuntimeOnly("org.joml:joml:1.10.5")
    testRuntimeOnly("net.md-5:bungeecord-chat:1.20-R0.2")
    testImplementation("org.mockito:mockito-core:4.11.0")
    testImplementation("org.yaml:snakeyaml:2.2")
    implementation(project(":core"))
    implementation(project(":api"))
    implementation(project(":script"))
}

base {
    archivesName.set("SpectrumMobs")
}

tasks.named<Jar>("jar") {
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    dependsOn(":core:classes", ":script:classes")
    from(project(":core").layout.buildDirectory.dir("classes/kotlin/main"))
    from(project(":api").tasks.named("compileJava"))
    from(project(":script").layout.buildDirectory.dir("classes/kotlin/main"))
}

// 示例仅进入独立安装包与测试资源，不能进入插件的默认 mobs/skills 目录。
val examplesDir = rootProject.file("examples")
tasks.processTestResources {
    from(examplesDir) { into("examples") }
}
for (pack in listOf("manuscript", "magma-lord", "skill-samples", "spawner-samples", "matrix-agent", "agent-smith")) {
    val zip = tasks.register<Zip>("zip" + pack.split("-").joinToString("") { it.replaceFirstChar(Char::uppercase) }) {
        from(examplesDir.resolve(pack))
        archiveFileName.set("$pack.zip")
        destinationDirectory.set(layout.buildDirectory.dir("distributions"))
    }
    tasks.assemble { dependsOn(zip) }
}
