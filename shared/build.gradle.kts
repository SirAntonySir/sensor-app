plugins {
    alias(libs.plugins.kotlinMultiplatform)
    alias(libs.plugins.androidLibrary)
    alias(libs.plugins.kotlinSerialization)
    alias(libs.plugins.composeMultiplatform)
    alias(libs.plugins.composeCompiler)
}

kotlin {
    androidTarget {
        compilations.all {
            kotlinOptions {
                jvmTarget = "21"
            }
        }
    }
    listOf(
        iosX64(),
        iosArm64(),
        iosSimulatorArm64()
    ).forEach {
        it.binaries.framework {
            baseName = "shared"
            isStatic = true
        }
    }

    // Build-time-only target: hosts the icon baker (renders the static *Icon
    // composables to PNG via Compose Desktop). Ships nothing to Android/iOS.
    jvm("desktop") {
        compilations.all {
            kotlinOptions {
                jvmTarget = "21"
            }
        }
    }

    sourceSets {
        commonMain.dependencies {
            implementation(libs.kotlinx.coroutines.core)
            implementation(libs.kotlinx.serialization.json)
            implementation(libs.supabase.postgrest)
            implementation(libs.supabase.auth)
            implementation(libs.ktor.client.core)
            implementation(libs.koin.core)
            implementation(compose.runtime)
            implementation(compose.foundation)
            implementation(compose.material3)
            implementation(compose.ui)
            implementation(compose.components.resources)
        }
        commonTest.dependencies {
            implementation(libs.kotlin.test)
            implementation(libs.kotlinx.coroutines.test)
        }
        androidMain.dependencies {
            implementation(libs.kotlinx.coroutines.android)
            implementation(libs.ktor.client.cio)
            implementation(libs.koin.android)
        }
        iosMain.dependencies {
            implementation(libs.ktor.client.darwin)
        }
        val desktopMain by getting
        desktopMain.dependencies {
            implementation(compose.desktop.currentOs)
        }
    }
}

// Renders each ExerciseIcons entry to a 512x512 PNG and writes it into the
// Android drawable dir and the iOS asset catalog. Regenerate after changing
// animation art: `./gradlew :shared:bakeExerciseIcons`.
tasks.register<JavaExec>("bakeExerciseIcons") {
    group = "icons"
    description = "Render exercise animation subjects to committed PNG icon assets."
    val desktopMain = kotlin.targets.getByName("desktop").compilations.getByName("main")
    dependsOn(desktopMain.compileTaskProvider)
    classpath = desktopMain.output.allOutputs + desktopMain.runtimeDependencyFiles
    mainClass.set("com.cloudhaus.sensorapp.tools.BakeIconsKt")
    args(
        "${rootProject.projectDir}/androidApp/src/androidMain/res/drawable-nodpi",
        "${rootProject.projectDir}/iosApp/iosApp/Assets.xcassets",
    )
}

compose.resources {
    publicResClass = true
    packageOfResClass = "com.cloudhaus.sensorapp.resources"
    generateResClass = always
}

android {
    namespace = "com.cloudhaus.sensorapp.shared"
    compileSdk = 36
    defaultConfig {
        minSdk = 26
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
}
