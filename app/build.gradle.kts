plugins{id("com.android.application");id("org.jetbrains.kotlin.android");id("org.jetbrains.kotlin.plugin.compose")}
android{
 namespace="com.afrotap.app";compileSdk=36
 base{archivesName.set("AfroTap-v1.0.3")}
 defaultConfig{applicationId="com.afrotap.app";minSdk=24;targetSdk=36;ndk{abiFilters.addAll(listOf("arm64-v8a","armeabi-v7a","x86_64"))};versionCode=79;versionName="1.0.3"}
 // Public 1.0 signing: no keystore or password in the repo.
 // GitHub Actions decodes the release keystore from secrets into
 // the runner and passes its path/passwords through the
 // environment. Local release builds without those variables are
 // unsigned; debug builds use Android's standard debug key.
 val releaseStore=System.getenv("AFROTAP_KEYSTORE")
 signingConfigs{
  if(!releaseStore.isNullOrBlank()) create("release"){
   storeFile=file(releaseStore)
   storePassword=System.getenv("AFROTAP_KEYSTORE_PASSWORD")
   keyAlias=System.getenv("AFROTAP_KEY_ALIAS") ?: "afrotap"
   keyPassword=System.getenv("AFROTAP_KEY_PASSWORD")
  }
 }
 buildTypes{
  getByName("debug"){}
  getByName("release"){
   isMinifyEnabled=true;isShrinkResources=true
   if(!releaseStore.isNullOrBlank()) signingConfig=signingConfigs.getByName("release")
   proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"),"proguard-rules.pro")
  }
 }
 buildFeatures{compose=true}
 packaging{jniLibs{useLegacyPackaging=true};resources{excludes+="/META-INF/{AL2.0,LGPL2.1}"}}
 compileOptions{sourceCompatibility=JavaVersion.VERSION_21;targetCompatibility=JavaVersion.VERSION_21}
}
dependencies{
 implementation(platform("androidx.compose:compose-bom:2025.09.00"))
 implementation("androidx.compose.ui:ui");implementation("androidx.compose.foundation:foundation");implementation("androidx.compose.material3:material3")
 implementation("androidx.activity:activity-compose:1.11.0");implementation("androidx.core:core-ktx:1.17.0")
 implementation("com.microsoft.onnxruntime:onnxruntime-android:1.22.0")
 implementation("androidx.credentials:credentials:1.3.0")
 implementation("androidx.credentials:credentials-play-services-auth:1.3.0")
 implementation("com.google.android.libraries.identity.googleid:googleid:1.1.1")
 testImplementation("junit:junit:4.13.2")
}
