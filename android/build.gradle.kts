import com.android.build.api.dsl.ApplicationExtension
import java.net.URI
import org.jetbrains.kotlin.gradle.dsl.KotlinAndroidProjectExtension

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
}

// Shared configuration & security validation for all Android app modules (:app, :wear).
subprojects {
    plugins.withId("com.android.application") {
        extensions.configure<ApplicationExtension> {
            compileSdk = 35

            defaultConfig {
                minSdk = 26
                targetSdk = 35
                versionCode = 1
                versionName = "0.1.0"
                buildConfigField("String", "BACKEND_BASE_URL", "\"https://lodestar-backend.fly.dev\"")
            }

            val releaseStoreFile = System.getenv("LODESTAR_RELEASE_STORE_FILE")?.trim()?.takeIf { it.isNotEmpty() }
            val releaseStorePassword = System.getenv("LODESTAR_RELEASE_STORE_PASSWORD")?.trim()?.takeIf { it.isNotEmpty() }
            val releaseKeyAlias = System.getenv("LODESTAR_RELEASE_KEY_ALIAS")?.trim()?.takeIf { it.isNotEmpty() }
            val releaseKeyPassword = System.getenv("LODESTAR_RELEASE_KEY_PASSWORD")?.trim()?.takeIf { it.isNotEmpty() }
            val releaseSigningVars = mapOf(
                "LODESTAR_RELEASE_STORE_FILE" to releaseStoreFile,
                "LODESTAR_RELEASE_STORE_PASSWORD" to releaseStorePassword,
                "LODESTAR_RELEASE_KEY_ALIAS" to releaseKeyAlias,
                "LODESTAR_RELEASE_KEY_PASSWORD" to releaseKeyPassword,
            )
            val presentSigningCount = releaseSigningVars.values.count { it != null }
            if (presentSigningCount in 1..3) {
                val missing = releaseSigningVars.filterValues { it == null }.keys.joinToString(", ")
                throw GradleException("Incomplete release signing configuration; missing env vars: $missing")
            }
            val hasReleaseSigning = presentSigningCount == 4

            signingConfigs {
                if (hasReleaseSigning) {
                    create("release") {
                        val keystore = rootProject.file(releaseStoreFile!!)
                        require(keystore.isFile) {
                            "LODESTAR_RELEASE_STORE_FILE does not exist or is not a file"
                        }
                        storeFile = keystore
                        storePassword = releaseStorePassword
                        keyAlias = releaseKeyAlias
                        keyPassword = releaseKeyPassword
                    }
                }
            }

            buildTypes {
                debug {
                    val rawUrl = (project.findProperty("backendBaseUrl") as String?)
                        ?.trim()
                        ?.takeIf { it.isNotEmpty() }
                        ?: "https://lodestar-backend.fly.dev"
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
                release {
                    if (hasReleaseSigning) {
                        signingConfig = signingConfigs.getByName("release")
                    }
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
        }

        plugins.withId("org.jetbrains.kotlin.android") {
            extensions.configure<KotlinAndroidProjectExtension> {
                jvmToolchain(17)
            }
        }
    }
}
