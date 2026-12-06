plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
}

val externalBuildRoot = System.getenv("FOXIFY_BUILD_ROOT")
if (!externalBuildRoot.isNullOrBlank()) {
    subprojects {
        layout.buildDirectory.set(file("$externalBuildRoot/${project.name}"))
    }
}

