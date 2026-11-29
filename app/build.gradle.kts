plugins {
 id("com.android.application")
 id("org.jetbrains.kotlin.android")
}
android {
 namespace="com.alonushka.translator"
 compileSdk=35
 ndkVersion="27.2.12479018"
 defaultConfig {
  applicationId="com.alonushka.translator"
  minSdk=26
  targetSdk=35
  versionCode=2
  versionName="2.0-whisper"
  ndk { abiFilters += listOf("arm64-v8a","armeabi-v7a","x86_64","x86") }
  externalNativeBuild { cmake { cppFlags += "-std=c++17"; arguments += "-DCMAKE_BUILD_TYPE=Release" } }
 }
 externalNativeBuild { cmake { path=file("src/main/cpp/CMakeLists.txt"); version="3.22.1" } }
 buildTypes { debug { externalNativeBuild { cmake { arguments += "-DCMAKE_BUILD_TYPE=Release" } } } }
 compileOptions { sourceCompatibility=JavaVersion.VERSION_17;targetCompatibility=JavaVersion.VERSION_17 }
 kotlinOptions { jvmTarget="17" }
}
dependencies {
 implementation("androidx.core:core-ktx:1.15.0")
 implementation("com.google.mlkit:translate:17.0.3")
 implementation("com.google.mlkit:language-id:17.0.6")
}