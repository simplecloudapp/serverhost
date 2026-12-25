import java.util.jar.JarFile
import java.util.zip.ZipInputStream

plugins {
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ktor)
    alias(libs.plugins.shadow)
    alias(libs.plugins.openapi.generator)
    application
}

val runtimeMainClass = "app.simplecloud.serverhost.runtime.launcher.LauncherKt"

application {
    mainClass.set(runtimeMainClass)
}

ktor {
    openApi {
        enabled = true
        codeInferenceEnabled = true
        onlyCommented = false
    }
}

dependencies {
    implementation(project(":serverhost-shared"))
    implementation(project(":serverhost-workflows"))
    implementation(project(":serverhost-configurator"))
    implementation(libs.clikt)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.ktor.server.core)
    implementation(libs.ktor.server.netty)
    implementation(libs.ktor.server.partial.content)
    implementation(libs.ktor.server.content.negotiation)
    implementation(libs.ktor.server.cors)
    implementation(libs.ktor.server.routing.openapi)
    implementation(libs.ktor.server.swagger)
    implementation(libs.ktor.serialization.kotlinx.json)
    implementation(libs.jnats)
    implementation(libs.okhttp)
    implementation(libs.bundles.logging)
    implementation(libs.controller.proto)
    implementation(libs.commons.io)
    implementation(libs.commons.compress)
    implementation(libs.xz)
    implementation(libs.gson)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.night.config.toml)
}

// Add this to integrate generated sources
sourceSets {
    main {
        kotlin {
            srcDir("$buildDir/generated/src/main/kotlin")
        }
    }
}

openApiGenerate {
    generatorName.set("kotlin")
    // A selected controller checkout can supply its generated schema without
    // contacting the deployed controller during preview builds.
    val controllerOpenApiSpec = providers.gradleProperty("controllerOpenApiSpec")
    when {
        controllerOpenApiSpec.isPresent ->
            inputSpec.set(rootProject.file(controllerOpenApiSpec.get()).absolutePath)

        else -> remoteInputSpec.set("https://controller.simplecloud.app/swagger/doc.json")
    }

    // Generate directly to a source directory structure
    outputDir.set("$buildDir/generated")

    // Prevent all the extra project files
//    generateSupportingFiles.set(false)
    generateApiDocumentation.set(false)
    generateModelDocumentation.set(false)
    generateApiTests.set(false)
    generateModelTests.set(false)

    apiPackage.set("app.simplecloud.controller.web.apis")
    modelPackage.set("app.simplecloud.controller.web.models")
    packageName.set("app.simplecloud.controller.web")

    configOptions.set(
        mapOf(
            "library" to "jvm-okhttp4",
            "serializationLibrary" to "gson",
            // Enum entries such as "name" must not collide with Kotlin's Enum properties.
            "enumPropertyNaming" to "UPPERCASE",
            "disallowAdditionalPropertiesIfNotPresent" to "false",
        ),
    )
}

// The build cache knows only the spec's URL, not its content, so a cached client would miss controller API changes.
tasks.openApiGenerate {
    outputs.doNotCacheIf("the spec may be fetched from the controller") { true }
}

// Make sure generation happens before compilation
tasks.compileKotlin {
    dependsOn("openApiGenerate")
}

// The platforms the start wrapper is built for when make is missing; the same as PLATFORMS in its Makefile.
val targetPlatforms = listOf(
    "linux-amd64",
    "linux-arm64",
    "darwin-amd64",
    "darwin-arm64",
)

// The platform the build runs on, named like targetPlatforms, as the Makefile names it from uname.
fun currentGoPlatform(): String {
    val osName = System.getProperty("os.name").lowercase()
    val os = when {
        osName.startsWith("mac") -> "darwin"
        else -> osName
    }
    val javaArch = System.getProperty("os.arch")
    val arch = when (javaArch) {
        "x86_64" -> "amd64"
        "aarch64" -> "arm64"
        else -> javaArch
    }
    return "$os-$arch"
}

// Function to check if Make is installed
fun isMakeInstalled(): Boolean {
    return try {
        val process = ProcessBuilder("make", "--version").start()
        val exitCode = process.waitFor()
        exitCode == 0
    } catch (e: Exception) {
        false
    }
}

// Function to check if Go is installed
fun isGoInstalled(): Boolean {
    return try {
        val process = ProcessBuilder("go", "version").start()
        val exitCode = process.waitFor()
        exitCode == 0
    } catch (e: Exception) {
        false
    }
}

// The Go version that builds the start wrapper, such as "go1.24.3", or "none" where Go is missing.
fun goVersion(): String {
    return try {
        val process = ProcessBuilder("go", "env", "GOVERSION").start()
        val output = process.inputStream.bufferedReader().readText().trim()
        if (process.waitFor() == 0) output else "none"
    } catch (e: Exception) {
        "none"
    }
}

// Task to compile the Go wrapper for different platforms
tasks.register("compileStartWrapper") {
    group = "build"
    description = "Compiles the start wrapper for different platforms"

    // The binaries change only with the wrapper's sources, the Go version and the platforms, so Gradle reuses them
    // (and CI loads them from the build cache) instead of building four binaries on every build.
    // The host platform is an input because a native macOS build uses cgo.
    inputs.files(
        fileTree("${rootProject.projectDir}/serverhost-start-wrapper") {
            exclude("server/**", ".idea/**")
        },
    ).withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.property("targetPlatforms", targetPlatforms)
    inputs.property("hostPlatform", currentGoPlatform())
    inputs.property("goVersion", provider { goVersion() })
    outputs.dir("$buildDir/start-wrapper")
    // Without Go the task writes only a note, which a later build with Go must not load from the cache.
    outputs.cacheIf("Go is installed") { isGoInstalled() }

    doLast {
        // Create directory for compiled binaries
        val outputDir = file("$buildDir/start-wrapper")
        outputDir.mkdirs()
        // A note from an earlier build without Go would otherwise stay now that the output is kept.
        file("$outputDir/COMPILATION_SKIPPED.txt").delete()

        // A missing or broken Go only skips the binaries, as before; a failure with a working Go fails the task,
        // so that a JAR without them never lands in the build cache.
        if (!isGoInstalled()) {
            logger.warn("==================================================")
            logger.warn("WARNING: Go is not installed or not in the PATH.")
            logger.warn("The start wrapper binaries will not be compiled.")
            logger.warn("Please install Go from https://golang.org/dl/")
            logger.warn("==================================================")

            // Create an empty file to indicate that compilation was skipped
            file("$outputDir/COMPILATION_SKIPPED.txt").writeText(
                "Go compilation was skipped because Go is not installed.\n" +
                    "Please install Go from https://golang.org/dl/",
            )

            return@doLast
        }

        // Check if Make is installed
        if (!isMakeInstalled()) {
            logger.warn("==================================================")
            logger.warn("WARNING: Make is not installed or not in the PATH.")
            logger.warn("Falling back to direct Go compilation.")
            logger.warn("==================================================")

            // Compile for each target platform using direct Go commands
            targetPlatforms.forEach { platform ->
                val (os, arch) = platform.split("-")
                val outputFile = "$outputDir/start-wrapper-$platform"
                // As in the Makefile: cgo only for a native macOS build, for accurate memory reporting.
                val nativeMacBuild = os == "darwin" && platform == currentGoPlatform()
                val cgoEnabled = when {
                    nativeMacBuild -> "1"
                    else -> "0"
                }

                exec {
                    workingDir = file("${rootProject.projectDir}/serverhost-start-wrapper")
                    environment("GOOS", os)
                    environment("GOARCH", arch)
                    environment("CGO_ENABLED", cgoEnabled)
                    commandLine("go", "build", "-o", outputFile, "./cmd/wrapper")
                }

                // Code sign macOS binaries
                if (os == "darwin") {
                    try {
                        exec {
                            commandLine("codesign", "-s", "-", "-f", outputFile)
                        }
                        logger.info("Code signed $outputFile")
                    } catch (e: Exception) {
                        logger.warn(
                            "Warning: codesign failed for $outputFile, binary may not run on macOS: ${e.message}",
                        )
                    }
                }
            }

            // Create a single zip file with all binaries
            logger.info("Creating single zip file with all binaries...")
            ant.withGroovyBuilder {
                "zip"("destfile" to "$outputDir/start-wrapper-all.zip") {
                    "fileset"("dir" to outputDir) {
                        "include"("name" to "start-wrapper-*")
                        "exclude"("name" to "*.zip")
                        "exclude"("name" to "*.txt")
                    }
                }
            }
            logger.info("Created $outputDir/start-wrapper-all.zip")
        } else {
            // Use Makefile to compile the start wrapper
            exec {
                workingDir = file("${rootProject.projectDir}/serverhost-start-wrapper")
                commandLine("make", "OUTPUT_DIR=${outputDir.absolutePath}")
            }
        }
    }
}

// Task to include the zipped binaries in the resources
tasks.register<Copy>("includeStartWrapperInResources") {
    group = "build"
    description = "Includes the zipped start wrapper binaries in the resources"

    dependsOn("compileStartWrapper")

    // Create the destination directory if it doesn't exist
    doFirst {
        val resourceDir = file("$projectDir/src/main/resources/start-wrapper")
        if (!resourceDir.exists()) {
            resourceDir.mkdirs()
        }

        // Check if compilation was skipped
        val compilationSkippedFile = file("$buildDir/start-wrapper/COMPILATION_SKIPPED.txt")
        if (compilationSkippedFile.exists()) {
            logger.warn("==================================================")
            logger.warn("WARNING: Go compilation was skipped.")
            logger.warn("The start wrapper binaries will not be included in the JAR.")
            logger.warn("Some functionality may not work without these binaries.")
            logger.warn("==================================================")

            // Create a placeholder file in the resources directory
            file("$projectDir/src/main/resources/start-wrapper/README.txt").writeText(
                "The start wrapper binaries are missing because Go was not installed during the build process.\n" +
                    "Please install Go from https://golang.org/dl/ and rebuild the project.",
            )
        }
    }

    // Clean the resources directory first
    doFirst {
        val resourceDir = file("$projectDir/src/main/resources/start-wrapper")
        resourceDir.listFiles()?.forEach { it.delete() }
    }

    // Only include the combined zip file if it exists
    from("$buildDir/start-wrapper") {
        include("start-wrapper-all.zip")
    }
    into("$projectDir/src/main/resources/start-wrapper")

    // Don't fail if there are no files to copy
    duplicatesStrategy = DuplicatesStrategy.INCLUDE
    includeEmptyDirs = false
}

// Make the jar task depend on includeStartWrapperInResources
tasks.jar {
    dependsOn("includeStartWrapperInResources")
}

// Make the processResources task depend on includeStartWrapperInResources
tasks.processResources {
    dependsOn("includeStartWrapperInResources")
}

tasks.withType<Jar>().configureEach {
    manifest {
        attributes(
            "Implementation-Title" to project.name,
            "Implementation-Version" to project.version.toString(),
        )
    }
}

// If you run/ship the shadow JAR, ensure it carries the same manifest
tasks.named<com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar>("shadowJar") {
    archiveFileName.set("${project.name}-${project.version}-all.jar")
    manifest.inheritFrom(tasks.named<Jar>("jar").get().manifest)
}

tasks.register("validateShadowJar") {
    group = "verification"
    description = "Validates that the published runtime shadow JAR is readable and contains required runtime files"

    val shadowJar = tasks.named<com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar>("shadowJar")
    dependsOn(shadowJar)

    inputs.file(shadowJar.flatMap { it.archiveFile })

    doLast {
        val jarFile = shadowJar.get().archiveFile.get().asFile
        if (!jarFile.isFile) {
            throw GradleException("Shadow JAR was not created: ${jarFile.absolutePath}")
        }
        if (jarFile.length() == 0L) {
            throw GradleException("Shadow JAR is empty: ${jarFile.absolutePath}")
        }

        JarFile(jarFile, true).use { jar ->
            val manifest = jar.manifest
                ?: throw GradleException("Shadow JAR is missing META-INF/MANIFEST.MF")

            val mainClass = manifest.mainAttributes.getValue("Main-Class")
                ?: throw GradleException("Shadow JAR manifest is missing Main-Class")
            if (mainClass != runtimeMainClass) {
                throw GradleException("Shadow JAR Main-Class is '$mainClass', expected '$runtimeMainClass'")
            }

            val implementationVersion = manifest.mainAttributes.getValue("Implementation-Version")
                ?: throw GradleException("Shadow JAR manifest is missing Implementation-Version")
            if (implementationVersion != project.version.toString()) {
                throw GradleException(
                    "Shadow JAR Implementation-Version is '$implementationVersion', expected '${project.version}'",
                )
            }

            val launcherClass = runtimeMainClass.replace('.', '/') + ".class"
            if (jar.getEntry(launcherClass) == null) {
                throw GradleException("Shadow JAR is missing launcher class: $launcherClass")
            }

            val startWrapperEntry = jar.getEntry("start-wrapper/start-wrapper-all.zip")
                ?: throw GradleException("Shadow JAR is missing start-wrapper/start-wrapper-all.zip")

            jar.getInputStream(startWrapperEntry).use { input ->
                ZipInputStream(input).use { zip ->
                    var fileCount = 0
                    var entry = zip.nextEntry
                    while (entry != null) {
                        if (!entry.isDirectory) {
                            fileCount++
                        }
                        entry = zip.nextEntry
                    }
                    if (fileCount == 0) {
                        throw GradleException("start-wrapper/start-wrapper-all.zip does not contain any files")
                    }
                }
            }
        }

        logger.lifecycle("Validated shadow JAR: ${jarFile.absolutePath}")
    }
}
