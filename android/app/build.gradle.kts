import java.io.FileInputStream
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

// release 签名配置从本机 android/keystore.properties 读取；该文件被 git 忽略，绝不提交。
// 示例见 android/keystore.properties.example。
val keystorePropertiesFile = rootProject.file("keystore.properties")
val keystoreProperties = Properties().apply {
    if (keystorePropertiesFile.exists()) {
        FileInputStream(keystorePropertiesFile).use { load(it) }
    }
}
val hasReleaseSigning = listOf("storeFile", "storePassword", "keyAlias", "keyPassword")
    .all { !keystoreProperties.getProperty(it).isNullOrBlank() }
// GitHub Release 变体使用应用内 APK 更新；未来 Play 发行可在构建时传
// -PdshUpdateChannel=store 关闭应用内安装入口（并移除安装来源权限）。
val releaseUpdateChannel = (project.findProperty("dshUpdateChannel") as String?)
    ?.trim()
    ?.lowercase()
    ?.takeIf { it == "github" || it == "store" }
    ?: "github"

android {
    namespace = "com.bbbond.dshapp"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.bbbond.dshapp"
        resourceConfigurations += listOf("en", "zh")
        minSdk = 26
        targetSdk = 36
        versionCode = 25
        versionName = "0.6.18"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = rootProject.file(keystoreProperties.getProperty("storeFile"))
                storePassword = keystoreProperties.getProperty("storePassword")
                keyAlias = keystoreProperties.getProperty("keyAlias")
                keyPassword = keystoreProperties.getProperty("keyPassword")
            }
        }
    }
    buildTypes {
        // 测试会重置连接库和 WebView 数据；使用独立包名，避免覆盖已安装的正式版数据。
        debug {
            applicationIdSuffix = ".debug"
            // debug 包使用测试签名和独立包名，不进入应用内 APK 安装流程。
            buildConfigField("String", "UPDATE_CHANNEL", "\"debug\"")
        }
        release {
            buildConfigField("String", "UPDATE_CHANNEL", "\"$releaseUpdateChannel\"")
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
    compileOptions {
        isCoreLibraryDesugaringEnabled = true
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    testOptions { unitTests.isIncludeAndroidResources = true }

    sourceSets {
        // store 渠道使用不含安装权限/APK 安装组件的清单；GitHub 渠道使用 release 清单。
        getByName("release") {
            manifest.srcFile(
                if (releaseUpdateChannel == "store") {
                    "src/release-store/AndroidManifest.xml"
                } else {
                    "src/release/AndroidManifest.xml"
                }
            )
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }
}

dependencies {
    coreLibraryDesugaring(libs.android.desugar)
    implementation(libs.wireguard.tunnel)
    implementation(libs.zxing.scanner)
    implementation(libs.androidx.webkit)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.window)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.graphics)
    implementation(libs.androidx.ui.tooling.preview)
    implementation(libs.androidx.material3)
    implementation(libs.androidx.material.icons.extended)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.kotlinx.serialization.json)
    testImplementation(libs.junit)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.robolectric) {
        // Resource/policy tests do not render native graphics or require platform .so bundles.
        exclude(group = "org.robolectric", module = "nativeruntime-dist-compat")
    }
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.compose.ui.test.manifest)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.core)
    androidTestImplementation(libs.androidx.test.uiautomator)
    androidTestImplementation(libs.androidx.test.espresso.core)
    debugImplementation(libs.androidx.ui.tooling)
    // createComposeRule 需要 ComponentActivity 存在于被测 App 进程，而不是测试 APK。
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}
