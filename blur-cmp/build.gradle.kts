import com.vanniktech.maven.publish.KotlinMultiplatform
import com.vanniktech.maven.publish.SonatypeHost
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.compose.multiplatform)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.android.library)
    alias(libs.plugins.maven.publish)
}

group = "io.github.ezoushen"
version = findProperty("VERSION_NAME")?.toString() ?: "0.1.0"

kotlin {
    compilerOptions {
        freeCompilerArgs.add("-Xexpect-actual-classes")
    }

    androidTarget {
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_11)
        }
        publishLibraryVariants("release")
    }

    listOf(
        iosArm64(),
        iosSimulatorArm64(),
    ).forEach { target ->
        target.binaries.framework {
            baseName = "BlurCmp"
            isStatic = true
        }
    }

    sourceSets {
        commonMain.dependencies {
            implementation(libs.cmp.runtime)
            implementation(libs.cmp.foundation)
            implementation(libs.cmp.ui)
        }

        commonTest.dependencies {
            implementation(kotlin("test"))
        }

        androidMain.dependencies {
            implementation(libs.androidx.core.ktx)
            implementation(libs.androidx.appcompat)
            implementation(libs.androidx.annotation)
            implementation(libs.androidx.activity.compose)
        }

        androidUnitTest.dependencies {
            implementation(kotlin("test"))
        }

        androidInstrumentedTest.dependencies {
            implementation(kotlin("test"))
            implementation(libs.androidx.test.core)
            implementation(libs.androidx.test.runner)
            implementation(libs.androidx.test.ext.junit)
            implementation(libs.androidx.compose.ui.test.junit4.android)
            implementation(libs.androidx.compose.ui.test.manifest)
        }

        iosMain.dependencies {
            // iOS blur views bundled as Swift sources
            implementation(libs.jetbrains.lifecycle.viewmodel.compose)
        }

        iosTest.dependencies {
            implementation(kotlin("test"))
        }
    }
}

android {
    namespace = "io.github.ezoushen.blur.cmp"
    compileSdk = 35

    defaultConfig {
        minSdk = 24
    }

    buildFeatures {
        buildConfig = true
    }

    defaultConfig {
        // Enable blur performance profiling overlay and logcat timing.
        // Set to true for quick profiling sessions, false for production.
        // Can also be set via: ./gradlew assembleDebug -Pblur.perf.enabled=true
        val perfEnabled = project.findProperty("blur.perf.enabled")?.toString()?.toBoolean() ?: false
        buildConfigField("boolean", "BLUR_PERF_ENABLED", perfEnabled.toString())
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    testOptions {
        targetSdk = 35
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

publishing {
    repositories {
        maven {
            name = "GitHubPackages"
            url = uri("https://maven.pkg.github.com/ezoushen/blur-cmp")
            credentials {
                username = System.getenv("GITHUB_ACTOR") ?: ""
                password = System.getenv("GITHUB_TOKEN") ?: ""
            }
        }
    }
}

mavenPublishing {
    configure(KotlinMultiplatform(javadocJar = com.vanniktech.maven.publish.JavadocJar.Empty()))
    publishToMavenCentral(SonatypeHost.CENTRAL_PORTAL)
    if (project.findProperty("skipSigning") != "true") {
        signAllPublications()
    }

    pom {
        name.set("blur-cmp")
        description.set("Compose Multiplatform real-time blur overlay for Android and iOS")
        url.set("https://github.com/ezoushen/blur-cmp")
        inceptionYear.set("2026")

        licenses {
            license {
                name.set("Apache License 2.0")
                url.set("https://www.apache.org/licenses/LICENSE-2.0")
            }
        }

        developers {
            developer {
                id.set("ezoushen")
                name.set("ezoushen")
                email.set("ezoushen@gmail.com")
                url.set("https://github.com/ezoushen")
            }
        }

        scm {
            connection.set("scm:git:git://github.com/ezoushen/blur-cmp.git")
            developerConnection.set("scm:git:ssh://github.com/ezoushen/blur-cmp.git")
            url.set("https://github.com/ezoushen/blur-cmp/tree/main")
        }
    }
}
