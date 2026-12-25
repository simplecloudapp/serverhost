plugins {
    // The version comes from buildSrc, which puts the Kotlin Gradle plugin on the build classpath.
    kotlin("jvm")
}

allprojects {

    group = "app.simplecloud"
    version = "0.0.1-beta.105"

    repositories {
        mavenCentral()
        maven {
            name = "buf"
            url = uri("https://buf.build/gen/maven")
        }
    }

}

subprojects {
    apply(plugin = "kotlin")

    // Every Kotlin module is linted (buildSrc/src/main/kotlin/serverhost.lint.gradle.kts); modules can't opt out.
    pluginManager.withPlugin("org.jetbrains.kotlin.jvm") {
        apply(plugin = "serverhost.lint")
    }

    dependencies {
        testImplementation(rootProject.libs.kotlin.test)
        implementation(rootProject.libs.kotlinx.coroutines.core)
    }

    tasks.test {
        useJUnitPlatform()
        // Test classes run in several JVMs at once. Most of their time is spent waiting on timeouts and retries,
        // so this cuts the runtime tests from about a minute to the slowest class.
        maxParallelForks = Runtime.getRuntime().availableProcessors().coerceAtMost(4)
    }
    kotlin {
        jvmToolchain(21)
    }

}
