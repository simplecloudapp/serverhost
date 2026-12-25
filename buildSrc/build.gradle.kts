plugins {
    `kotlin-dsl`
}

repositories {
    gradlePluginPortal()
}

// The Kotlin Gradle plugin is loaded here, once for the whole build, because the detekt plugin reacts to it. Projects
// therefore apply Kotlin without a version.
dependencies {
    implementation(plugin(libs.plugins.kotlin.jvm))
    implementation(plugin(libs.plugins.detekt))
    implementation(plugin(libs.plugins.spotless))
}

// The Maven coordinates of a plugin's marker artifact, so the convention plugins can apply it by id.
fun plugin(plugin: Provider<PluginDependency>): Provider<String> =
    plugin.map { "${it.pluginId}:${it.pluginId}.gradle.plugin:${it.version}" }
