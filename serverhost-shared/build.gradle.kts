dependencies {
    api(libs.bundles.logging)
    api(libs.bundles.configurate)
    // GuardedHttpClient takes and returns OkHttp requests and responses.
    api(libs.okhttp)
    implementation(libs.commons.compress)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.okhttp.tls)
}
