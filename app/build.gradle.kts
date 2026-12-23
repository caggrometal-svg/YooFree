import java.util.Properties
import java.net.URL

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Config de assinatura: local.properties (local) ou variaveis de ambiente (CI).
// O keystore NUNCA vai pro git.
val signingProps = Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

fun signingValue(name: String): String? =
    System.getenv(name)?.takeIf { it.isNotBlank() } ?: signingProps.getProperty(name)

val releaseStoreFile = signingValue("YOOFREE_STORE_FILE")
val releaseStorePassword = signingValue("YOOFREE_STORE_PASSWORD")
val releaseKeyAlias = signingValue("YOOFREE_KEY_ALIAS")
val releaseKeyPassword = signingValue("YOOFREE_KEY_PASSWORD")
val hasReleaseKey = !releaseStoreFile.isNullOrBlank()

android {
    namespace = "br.yoofree.app"
    compileSdk = 34

    // Sem bloco "Dependency metadata" no APK (so serve ao Google Play e
    // reprovado pelo scanner do F-Droid para builds reprodutiveis).
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    defaultConfig {
        applicationId = "br.yoofree.app"
        minSdk = 24
        targetSdk = 34
        versionCode = 25
        versionName = "1.0.20"
        buildConfigField("String", "VERSION_NAME", "\"1.0.20\"")
        buildConfigField("int", "VERSION_CODE", "25")
    }

    signingConfigs {
        if (hasReleaseKey) {
            create("release") {
                storeFile = file(releaseStoreFile!!)
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            if (hasReleaseKey) signingConfig = signingConfigs.getByName("release")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
}

val personModel = file("src/main/assets/lite-model_efficientdet_lite0_detection_metadata_1.tflite")
val downloadPersonModel by tasks.registering {
    outputs.file(personModel)
    doLast {
        if (!personModel.exists()) {
            personModel.parentFile.mkdirs()
            val modelUrl = URL("https://storage.googleapis.com/download.tensorflow.org/models/tflite/task_library/object_detection/rpi/lite-model_efficientdet_lite0_detection_metadata_1.tflite")
            modelUrl.openStream().use { input -> personModel.outputStream().use { output -> input.copyTo(output) } }
            check(personModel.length() > 1_000_000L) { "Object detector model download is incomplete" }
        }
    }
}
tasks.matching { it.name == "preBuild" }.configureEach {
    dependsOn(downloadPersonModel)
}

dependencies {
    implementation("org.tensorflow:tensorflow-lite-task-vision:0.4.4")
    testImplementation("junit:junit:4.13.2")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.6")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.6")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation(platform("androidx.compose:compose-bom:2024.09.03"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.compose.ui:ui-tooling-preview")
    debugImplementation("androidx.compose.ui:ui-tooling")
}
