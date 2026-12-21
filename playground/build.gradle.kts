plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.multiplatform.compose)
}

kotlin {
    jvm()

    jvmToolchain(17)

    sourceSets {
        commonMain {
            dependencies {
                implementation(project(":messageformat"))
                implementation(project(":markdown"))
                implementation(project(":composer"))
                implementation(libs.compose.runtime)
                implementation(libs.compose.foundation)
                implementation(libs.compose.material3)
                implementation(libs.compose.material.icons.extended)
            }
        }

        commonTest {
            dependencies {
                implementation(libs.kotlin.test)
            }
        }

        jvmMain {
            dependencies {
                implementation(libs.compose.material)
            }
        }
    }
}

compose.desktop {
    application {
        mainClass = "com.beeper.android.messageformat.desktop.MessageRenderPlaygroundMainKt"
    }
}
