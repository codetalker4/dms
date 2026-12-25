import java.util.Properties
import java.net.URI
import com.android.build.api.variant.BuildConfigField

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
    id("com.google.dagger.hilt.android")
    id("org.jetbrains.kotlin.kapt")
}

val localProperties = Properties()
val localPropertiesFile = rootProject.file("local.properties")
if (localPropertiesFile.exists()) localPropertiesFile.inputStream().use { localProperties.load(it) }

fun checkedApiUrl(value: String, release: Boolean): String {
    val uri = runCatching { URI(value) }.getOrNull()
    require(uri != null && uri.host != null && uri.userInfo == null && uri.query == null &&
        uri.fragment == null && (uri.port == -1 || uri.port in 1..65535) &&
        (uri.scheme == "https" || !release && uri.scheme == "http") && value.endsWith('/') &&
        (!release || !uri.host.endsWith(".invalid"))) {
        "Set a valid API URL ending in / using -Papi.baseUrl (debug) or -PapiBaseUrl (HTTPS release)."
    }
    return uri.toASCIIString()
}

android {
    namespace = "com.distribution.mobile"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.distribution.mobile"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "0.1"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("double", "MAP_CENTER_LATITUDE", providers.gradleProperty("mapCenterLatitude").orElse("20.5937").get().toDouble().also { require(it in -85.0..85.0) }.toString())
        buildConfigField("double", "MAP_CENTER_LONGITUDE", providers.gradleProperty("mapCenterLongitude").orElse("78.9629").get().toDouble().also { require(it in -180.0..180.0) }.toString())
        buildConfigField("String", "MAP_ATTRIBUTION", "\"${providers.gradleProperty("mapAttribution").orElse("© OpenStreetMap contributors").get()}\"")
        buildConfigField("String", "MAP_CONTACT", "\"${providers.gradleProperty("mapContact").orElse("https://srv2279685.hstgr.cloud/").get()}\"")
        buildConfigField("String", "MAP_TILE_URL", "\"${providers.gradleProperty("mapTileUrl").orElse("https://tile.openstreetmap.org/{z}/{x}/{y}.png").get()}\"")
    }
    buildTypes {
        debug {
            val url = providers.gradleProperty("api.baseUrl").orNull
                ?: localProperties.getProperty("api.baseUrl")
                ?: "http://10.0.2.2:5080/"
            buildConfigField("String", "API_BASE_URL", "\"${checkedApiUrl(url, false)}\"")
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    buildFeatures { compose = true; buildConfig = true }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
    packaging { resources { excludes += "/META-INF/{AL2.0,LGPL2.1}" } }
}

androidComponents.onVariants(androidComponents.selector().withBuildType("release")) { variant ->
    val url = providers.gradleProperty("apiBaseUrl").orElse("").map { checkedApiUrl(it, true) }
    variant.buildConfigFields.put("API_BASE_URL", url.map { BuildConfigField("String", "\"$it\"", null) })
}

kapt { correctErrorTypes = true }

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.11.00")
    implementation(composeBom)
    androidTestImplementation(composeBom)
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.navigation:navigation-compose:2.8.4")
    implementation("com.google.dagger:hilt-android:2.52")
    kapt("com.google.dagger:hilt-android-compiler:2.52")
    implementation("androidx.hilt:hilt-navigation-compose:1.2.0")
    implementation("com.squareup.retrofit2:retrofit:2.11.0")
    implementation("com.squareup.retrofit2:converter-kotlinx-serialization:2.11.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("io.coil-kt:coil-compose:2.7.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.9.0")
    implementation("androidx.datastore:datastore-preferences:1.1.1")
    implementation("androidx.work:work-runtime-ktx:2.10.0")
    implementation("com.google.android.gms:play-services-location:21.3.0")
    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.7.0")
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-tooling")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
