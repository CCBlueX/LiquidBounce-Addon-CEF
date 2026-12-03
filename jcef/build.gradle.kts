plugins {
    java
}

val commit = providers.exec {
    commandLine("git", "-C", rootProject.file("java-cef").path, "rev-parse", "HEAD")
}.standardOutput.asText.map(String::trim)

group = "net.ccbluex"
version = commit.get()

// JCEF's Java side comes from the java-cef submodule, the natives of the same commit are downloaded at runtime.
sourceSets.main {
    java {
        srcDir(rootProject.file("java-cef/java"))
        exclude("**/tests/**")
    }
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(libs.versions.jdk.get().toInt())
    }
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.release = libs.versions.jdk.get().toInt()
}

val generateCommit = tasks.register("generateCommit") {
    val output = layout.buildDirectory.file("generated/jcef.commit")
    inputs.property("commit", commit)
    outputs.file(output)
    doLast {
        output.get().asFile.writeText(commit.get())
    }
}

tasks.processResources {
    val modVersion = commit.map { "0.0.0+$it" }
    inputs.property("version", modVersion)
    filesMatching("fabric.mod.json") {
        expand("version" to modVersion.get())
    }
    from(generateCommit)
}

tasks.jar {
    from(rootProject.file("java-cef/LICENSE.txt")) {
        rename { "LICENSE_jcef.txt" }
    }
    manifest {
        attributes("ModLoader-Resident" to "true")
    }
}
