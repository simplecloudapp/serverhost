plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "0.8.0"
}
rootProject.name = "serverhost"

dependencyResolutionManagement {
    versionCatalogs {
        create("libs")
    }
}

include(
    "serverhost-shared",
    "serverhost-controller-client",
    "serverhost-workflows",
    "serverhost-runtime",
    "serverhost-configurator",
    "serverhost-detekt-rules",
)
