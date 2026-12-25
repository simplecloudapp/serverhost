// The controller's REST client, generated from its OpenAPI spec. It is a module of its own so that a change to the
// runtime doesn't compile it again: it is larger than the runtime's own code and changes only with the controller's API.

plugins {
    alias(libs.plugins.openapi.generator)
}

dependencies {
    // The generated classes expose OkHttp and Gson types.
    api(libs.okhttp)
    api(libs.gson)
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
