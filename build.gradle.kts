plugins {
    alias(libs.plugins.kotlinMultiplatform) apply false
    alias(libs.plugins.kotlinSerialization) apply false
    alias(libs.plugins.composeMultiplatform) apply false
    alias(libs.plugins.composeCompiler) apply false
    alias(libs.plugins.androidApplication) apply false
    alias(libs.plugins.androidLibrary) apply false
    alias(libs.plugins.ktlint) apply false
}

// ktlint on every module. Pre-existing violations are frozen in each module's
// config/ktlint/baseline.xml, so only new/changed code has to be clean.
// Refresh the baseline with `./gradlew ktlintGenerateBaseline`.
subprojects {
    apply(plugin = "org.jlleitschuh.gradle.ktlint")
    configure<org.jlleitschuh.gradle.ktlint.KtlintExtension> {
        baseline.set(file("config/ktlint/baseline.xml"))
        filter {
            exclude { it.file.path.contains("/build/") }
        }
    }
}
