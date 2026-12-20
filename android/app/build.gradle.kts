import java.net.URI

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "dev.lodestar.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "dev.lodestar.app"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"
        buildConfigField("String", "BACKEND_BASE_URL", "\"https://api.lodestar.invalid\"")
    }

    buildTypes {
        debug {
            val rawUrl = (project.findProperty("backendBaseUrl") as String?)
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: "http://10.0.2.2:8080"
            require(rawUrl.none { it.isISOControl() }) {
                "Invalid -PbackendBaseUrl: must not contain control characters"
            }
            val parsedUri = runCatching { URI(rawUrl) }.getOrElse { err ->
                throw GradleException("Invalid -PbackendBaseUrl '$rawUrl': ${err.message}")
            }
            require(parsedUri.scheme == "http" || parsedUri.scheme == "https") {
                "Invalid -PbackendBaseUrl '$rawUrl': scheme must be http or https"
            }
            require(!parsedUri.host.isNullOrBlank()) {
                "Invalid -PbackendBaseUrl '$rawUrl': host must not be blank"
            }
            val normalizedUrl = rawUrl.trimEnd('/')
            val escapedUrl = normalizedUrl
                .replace("\\", "\\\\")
                .replace("\"", "\\\"")
            buildConfigField("String", "BACKEND_BASE_URL", "\"$escapedUrl\"")
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation(project(":shared"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.kotlinx.coroutines.android)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui.tooling.preview)

    testImplementation(libs.kotlin.test.junit)
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}
