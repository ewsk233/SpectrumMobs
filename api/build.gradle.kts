plugins { `java-library` }

repositories { maven("https://repo.tabooproject.org/repository/releases/") }
dependencies { compileOnly("ink.ptms.core:v12004:12004:mapped") }

tasks.jar {
    archiveBaseName.set("SpectrumMobs")
    archiveClassifier.set("api")
}
