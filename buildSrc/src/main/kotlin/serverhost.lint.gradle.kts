import dev.detekt.gradle.Detekt
import dev.detekt.gradle.DetektCreateBaselineTask
import dev.detekt.gradle.extensions.FailOnSeverity
import org.jetbrains.kotlin.gradle.dsl.KotlinJvmProjectExtension

// Lint setup of a module: ktlint formatting (Spotless), detekt with the style-guide rules of serverhost-detekt-rules,
// and the check that the detekt baseline holds no style-guide findings. Apply with `id("serverhost.lint")`.

plugins {
    id("dev.detekt")
    id("com.diffplug.spotless")
}

// Read from the root project: the root build applies this plugin before a module has its own catalog extension.
val ktlintVersion = rootProject.the<VersionCatalogsExtension>().named("libs").findVersion("ktlint").get().requiredVersion

dependencies {
    detektPlugins(project(":serverhost-detekt-rules"))
}

val sharedDetektConfig = rootProject.file("config/detekt/detekt.yml")

detekt {
    buildUponDefaultConfig = true
    config.setFrom(sharedDetektConfig)
    baseline = file("detekt-baseline.xml")
    basePath = rootDir
    ignoreFailures = false
    failOnSeverity = FailOnSeverity.Error
}

// detektMain is the lint gate: unlike the plain `detekt` task it has type resolution (needed by ForbiddenMethodCall
// and by the serverhost rules that implement RequiresAnalysisApi) and covers only main sources. Its baseline is
// detekt-baseline-main.xml.
tasks.named<Detekt>("detekt") {
    enabled = false
}

// The detekt plugin also puts the module's own compiled classes on the classpath, so linting would wait for
// compileKotlin. detekt analyzes those sources itself and needs only their dependencies.
val mainCompileClasspath = the<SourceSetContainer>().named("main").map { it.compileClasspath }
tasks.named<Detekt>("detektMain") {
    classpath.setFrom(mainCompileClasspath)
    friendPaths.setFrom()
}

// Only lint our own code, not sources generated into the build directory (e.g. the controller client).
// The directory is read into a local val so the exclude spec doesn't capture the script, which the configuration
// cache can't serialize.
tasks.withType<Detekt>().configureEach {
    val buildDirectory = layout.buildDirectory.get().asFile
    exclude { it.file.startsWith(buildDirectory) }
}
tasks.withType<DetektCreateBaselineTask>().configureEach {
    val buildDirectory = layout.buildDirectory.get().asFile
    exclude { it.file.startsWith(buildDirectory) }
}

// Style-guide findings must be fixed, never baselined. The list of style-guide rules lives in the rules module
// (StyleGuideRules), so the check runs there, on detekt's classpath.
val checkDetektBaseline = tasks.register<JavaExec>("checkDetektBaseline") {
    group = "verification"
    description = "Fails if the detektMain baseline lists findings of style-guide rules"
    // detekt only sets the baseline when the file exists.
    val arguments = tasks.named<Detekt>("detektMain").flatMap { it.baseline }.map { listOf(it.asFile.path) }
        .orElse(emptyList())
    classpath = configurations["detektPlugins"] + configurations["detekt"]
    mainClass = "app.simplecloud.serverhost.detekt.BaselineCheckKt"
    argumentProviders.add(CommandLineArgumentProvider { arguments.get() })
}
// The settings above are the lint gate; a module's build script must not change them. checkDetektSetup reads them
// from detektMain once the build is configured (the provider is evaluated then, also when the configuration cache
// stores the build) and fails if a module disabled or weakened them. The detektMain baseline is
// detekt-baseline-main.xml (set by the detekt plugin only when the file exists). Type resolution needs the main compile
// classpath (set above) and the JDK of the module's toolchain (the detekt plugin's default); the includes/excludes of
// the package boundaries are matched against paths relative to basePath. Java sources aren't linted, so modules have none.
val detektSetupProblems: Provider<List<String>> = providers.provider {
    val task = tasks.named<Detekt>("detektMain").get()
    val mainSourceSet = the<SourceSetContainer>().getByName("main")
    val buildDirectory = layout.buildDirectory.get().asFile
    val mainBaseline = file("detekt-baseline-main.xml")
    val toolchainJdk = the<JavaToolchainService>().launcherFor(the<JavaPluginExtension>().toolchain).get()
        .metadata.installationPath.asFile
    val detektPlugins = configurations.getByName("detektPlugins")
    val pluginDependencies = detektPlugins.allDependencies.map {
        when (it) {
            is ProjectDependency -> it.path
            else -> "${it.group}:${it.name}"
        }
    }
    val unchecked = the<KotlinJvmProjectExtension>().sourceSets.getByName("main").kotlin.files
        .filter { it.extension == "kt" && !it.startsWith(buildDirectory) }
        .minus(task.source.files)
    val javaFiles = mainSourceSet.java.files.filter { it.extension == "java" }
    mapOf(
        "detektMain is disabled" to !task.enabled,
        "ignoreFailures is set" to task.ignoreFailures.get(),
        "failOnSeverity is not Error" to (task.failOnSeverity.get() != FailOnSeverity.Error),
        "buildUponDefaultConfig is off" to !task.buildUponDefaultConfig.get(),
        "the default rule sets are disabled" to task.disableDefaultRuleSets.get(),
        "the config is not exactly $sharedDetektConfig" to (task.config.files != setOf(sharedDetektConfig)),
        "the baseline is not $mainBaseline" to ((task.baseline.asFile.orNull ?: mainBaseline) != mainBaseline),
        "the detekt plugins are not exactly serverhost-detekt-rules: $pluginDependencies" to
            (pluginDependencies != listOf(":serverhost-detekt-rules")),
        "the plugin classpath is not exactly detektPlugins" to (task.pluginClasspath.files != detektPlugins.files),
        "main sources are excluded: $unchecked" to unchecked.isNotEmpty(),
        "the classpath lacks the main compile classpath" to
            !task.classpath.files.containsAll(mainSourceSet.compileClasspath.files),
        "jdkHome is not the toolchain's JDK $toolchainJdk" to (task.jdkHome.asFile.orNull != toolchainJdk),
        "noJdk is set" to task.noJdk.get(),
        "basePath is not $rootDir" to (task.basePath.orNull != rootDir.path),
        "main Java sources aren't linted; write them in Kotlin: $javaFiles" to javaFiles.isNotEmpty(),
    ).filterValues { it }.keys.toList()
}
val checkDetektSetup = tasks.register("checkDetektSetup") {
    group = "verification"
    description = "Fails if the build script changed how detektMain checks the main sources"
    val problems = detektSetupProblems
    doLast {
        check(problems.get().isEmpty()) {
            "detektMain must check the main sources with the shared setup of serverhost.lint:\n" +
                problems.get().joinToString("\n")
        }
    }
}

tasks.named("check") {
    dependsOn("detektMain", checkDetektBaseline, checkDetektSetup)
}

// ktlint can't wrap long string literals by itself; detekt's MaxLineLength (baselined) reports long lines instead.
spotless {
    kotlin {
        target("src/main/kotlin/**/*.kt", "src/test/kotlin/**/*.kt")
        ktlint(ktlintVersion)
        suppressLintsFor { shortCode = "standard:max-line-length" }
    }
    kotlinGradle {
        ktlint(ktlintVersion)
        suppressLintsFor { shortCode = "standard:max-line-length" }
    }
}
