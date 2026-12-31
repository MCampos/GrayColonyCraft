plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.shadow)
}

group = "graycolonycraft"

kotlin {
    jvmToolchain(25)
}

dependencies {
    // The server provides these at run time; they never go into the jar.
    compileOnly(libs.paper.api)
    compileOnly(libs.sqlite.jdbc)
    // Not in the tests: they show that the plugin runs without Citizens. What it needs itself comes from Paper.
    compileOnly(libs.citizens.api) { isTransitive = false }

    testImplementation(libs.paper.api)
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.launcher)
    testImplementation(libs.mockbukkit)
    testImplementation(libs.sqlite.jdbc)
}

tasks.processResources {
    val pluginVersion = project.version.toString()
    inputs.property("version", pluginVersion)
    filesMatching("plugin.yml") {
        expand("version" to pluginVersion)
    }
}

// The build makes one jar: the one with the relocated Kotlin runtime.
tasks.jar {
    enabled = false
}

tasks.shadowJar {
    archiveClassifier = ""
    dependencies {
        // Compile-time annotations only.
        exclude(dependency("org.jetbrains:annotations"))
    }
    // A private copy, so another plugin's Kotlin version can never be picked up here, nor ours there.
    relocate("kotlin", "graycolonycraft.libs.kotlin")
    // Shadow rewrites these files, and it must see each of them.
    filesMatching("META-INF/*.kotlin_module") {
        duplicatesStrategy = DuplicatesStrategy.INCLUDE
    }
}

tasks.assemble {
    dependsOn(tasks.shadowJar)
}

tasks.test {
    useJUnitPlatform()
    // All tests run in one process. LumberjackTest fills the 512 MB that Gradle gives it, and a whole build broke off there.
    maxHeapSize = "1g"
    // PluginJarTest looks inside the finished jar.
    val pluginJar = tasks.shadowJar.flatMap { it.archiveFile }
    inputs.file(pluginJar).withPropertyName("pluginJar").withPathSensitivity(PathSensitivity.NONE)
    jvmArgumentProviders.add(CommandLineArgumentProvider { listOf("-Dplugin.jar=${pluginJar.get().asFile}") })
    testLogging {
        events("passed", "skipped", "failed")
    }
}
