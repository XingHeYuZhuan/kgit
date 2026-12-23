plugins {
    alias(libs.plugins.kotlinMultiplatform)
}

group = "io.github.xingheyuzhuan"
version = "1.0.4-ohos"

kotlin {
    ohosArm64()
    ohosX64()

    applyDefaultHierarchyTemplate()

    sourceSets {
        getByName("commonMain") {
            kotlin.srcDirs("../library/src/commonMain/kotlin")
            dependencies {
                implementation(libs.okio)
                implementation(libs.ktor.client.core)
                implementation(libs.ktor.client.curl)
                implementation(libs.kotlinx.coroutines.core)
            }
        }

        getByName("nativeMain") {
            kotlin.srcDirs("../library/src/nativeMain/kotlin")
        }

        getByName("commonTest") {
            kotlin.srcDirs("../library/src/commonTest/kotlin")
            dependencies {
                implementation(libs.kotlin.test)
                implementation(libs.kotlinx.coroutines.test)
                implementation(libs.okio.fakefilesystem)
            }
        }
    }
}
