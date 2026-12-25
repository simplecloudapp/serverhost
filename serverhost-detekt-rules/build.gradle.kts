dependencies {
    compileOnly(libs.detekt.api)
    testImplementation(libs.detekt.api)
    testImplementation(libs.detekt.test)
    testImplementation(libs.detekt.core)
    // detekt's own rule sets, for DetektRunTest.
    testRuntimeOnly(libs.detekt.rules)
    testImplementation(libs.assertj.core)
}

// DetektRunTest and StyleGuideConfigTest check the shared detekt configuration.
tasks.test {
    val detektConfig = rootProject.file("config/detekt/detekt.yml")
    inputs.file(detektConfig)
    systemProperty("detektConfig", detektConfig.path)
    // detekt-test then compiles every snippet the rule tests lint and fails on compilation errors.
    systemProperty("compile-test-snippets", "true")
}
