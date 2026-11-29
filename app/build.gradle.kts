plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp")
}
val compactModels = providers.gradleProperty("compactModels").orNull == "true"
if (compactModels) {
    layout.buildDirectory.set(layout.projectDirectory.dir("build/compact"))
}

android {
    namespace = "cn.suishen.workshop"
    compileSdk = 36
    defaultConfig {
        applicationId = "cn.suishen.workshop"
        minSdk = 28
        targetSdk = 35
        versionCode = 3
        versionName = "1.2.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
    }
    buildFeatures { compose = true; buildConfig = true }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
    androidResources { noCompress += listOf("task", "tflite", "onnx", "webm", "zip") }
    packaging { resources.excludes += setOf("META-INF/LICENSE.md", "META-INF/LICENSE-notice.md", "META-INF/DEPENDENCIES") }
    testOptions { unitTests.isReturnDefaultValues = true }
}
ksp { arg("room.schemaLocation", "$projectDir/schemas") }
if (compactModels) {
    val compactDirectory = layout.buildDirectory.dir("compact-assets")
    val prepareCompactAssets = tasks.register<Sync>("prepareCompactAssets") {
        from("src/main/assets") { exclude("models/**") }
        from("src/main/assets/models") {
            include("clip/text_projection_512x768_f32le.bin", "clip/vocab.txt", "asr/tokens.txt", "tts/*.txt", "tts/*.fst", "lang-id/*")
            into("models")
        }
        into(compactDirectory)
    }
    android.sourceSets.getByName("main").assets.setSrcDirs(listOf(compactDirectory.get().asFile))
    tasks.named("preBuild").configure { dependsOn(prepareCompactAssets) }
} else {
    val modelAssets = layout.projectDirectory.dir("offline-models")
    val prepareRehearsalModels = tasks.register<Exec>("prepareRehearsalModels") {
        val script = rootProject.file("scripts/prepare_rehearsal_models.py")
        inputs.files(script, file("src/main/assets/model-lock.json"))
        inputs.dir("src/main/assets/models/tts")
        outputs.dir(modelAssets)
        if (System.getProperty("os.name").startsWith("Windows")) commandLine("py", "-3", script)
        else commandLine("python3", script)
    }
    android.sourceSets.getByName("main").assets.srcDir(modelAssets)
    tasks.named("preBuild").configure { dependsOn(prepareRehearsalModels) }
}
dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    debugImplementation("androidx.compose.ui:ui-tooling")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.room:room-runtime:2.6.1")
    implementation("androidx.room:room-ktx:2.6.1")
    ksp("androidx.room:room-compiler:2.6.1")
    implementation("androidx.work:work-runtime-ktx:2.10.0")
    implementation("androidx.camera:camera-camera2:1.4.2")
    implementation("androidx.camera:camera-lifecycle:1.4.2")
    implementation("androidx.camera:camera-video:1.4.2")
    implementation("androidx.camera:camera-view:1.4.2")
    implementation("androidx.media3:media3-exoplayer:1.5.1")
    implementation("androidx.media3:media3-ui:1.5.1")
    implementation("com.google.mediapipe:tasks-vision:0.10.32")
    implementation("com.google.ai.edge.litert:litert:1.4.2")
    implementation("com.google.mediapipe:tasks-text:0.10.32")
    implementation("com.google.mediapipe:tasks-genai:0.10.32")
    implementation(files("libs/sherpa-onnx-2.0.3.aar"))
    implementation(files("libs/onnxruntime-android-1.28.0-sherpa-1.28.2.aar"))
    implementation("com.tom-roush:pdfbox-android:2.0.27.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.7.0")
    androidTestImplementation(platform("androidx.compose:compose-bom:2024.12.01"))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
