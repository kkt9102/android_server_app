plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }

android {
    namespace = "dev.phoneserver.app"
    compileSdk = 36
    defaultConfig {
        applicationId = "dev.phoneserver.app"
        val isolated = providers.gradleProperty("isolatedPhoneTest").orNull == "true"
        if (isolated) applicationIdSuffix = ".isolated"
        manifestPlaceholders["appLabel"] = if (isolated) "폰서버 테스트" else "폰서버"
        minSdk = 29
        targetSdk = 36
        versionCode = 4
        versionName = "0.1.3"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk { abiFilters += "arm64-v8a" }
        externalNativeBuild { cmake { arguments += "-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON" } }
    }
    ndkVersion = "27.1.12297006"
    externalNativeBuild { cmake { path = file("src/main/cpp/CMakeLists.txt"); version = "3.22.1" } }
    packaging { jniLibs { useLegacyPackaging = true } }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
    buildTypes { release { isMinifyEnabled = false } }
    lint { abortOnError = true }
}

dependencies {
    implementation("androidx.activity:activity-ktx:1.10.1")
    implementation("org.apache.commons:commons-compress:1.27.1")
    implementation("commons-codec:commons-codec:1.17.2")
    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("com.hierynomus:sshj:0.40.0")
    androidTestImplementation("org.bouncycastle:bcprov-jdk18on:1.80")
}

tasks.register("checkRuntime") {
    doLast {
        listOf("libproot.so", "libqemu-system-aarch64.so", "libqemu-img.so").forEach {
            check(file("src/main/jniLibs/arm64-v8a/$it").exists()) { "실행 엔진 없음: python3 scripts/prepare_runtime.py 실행 필요 ($it)" }
        }
    }
}
tasks.named("preBuild") { dependsOn("checkRuntime") }

tasks.register("writeRuntimeDependencyManifest") {
    doLast {
        val artifacts = configurations.getByName("releaseRuntimeClasspath").resolvedConfiguration.resolvedArtifacts
        val rows = artifacts.map { artifact ->
            val id = artifact.moduleVersion.id
            mapOf("group" to id.group, "name" to id.name, "version" to id.version, "artifact" to artifact.file.name)
        }.sortedBy { "${it["group"]}:${it["name"]}" }
        val output = rootProject.file("runtime-cache/maven-artifacts.json")
        output.parentFile.mkdirs()
        output.writeText(groovy.json.JsonOutput.prettyPrint(groovy.json.JsonOutput.toJson(rows)) + "\n")
    }
}
