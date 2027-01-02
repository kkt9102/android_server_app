import java.security.KeyStore
import java.security.MessageDigest

plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }

val isolated = providers.gradleProperty("isolatedPhoneTest").orNull == "true"
val continuity = providers.gradleProperty("continuity").orNull == "true"
check(!(isolated && continuity))
val signingFile = providers.gradleProperty("phoneServerKeystore").orNull?.let { file(it) }
    ?: File(System.getProperty("user.home"), "Library/Application Support/PhoneServer/Signing/github-v013.keystore")
val certificatePin = rootProject.file("gradle/github-signing.sha256").readText().trim()

android {
    namespace = "dev.phoneserver.app"
    compileSdk = 36
    defaultConfig {
        applicationId = "dev.phoneserver.app"
        if (continuity) applicationIdSuffix = ".continuity"
        if (isolated) applicationIdSuffix = ".isolated"
        manifestPlaceholders["appLabel"] = if (isolated) "Re:Phone 테스트" else if (continuity) "Re:Phone 24" else "Re:Phone"
        minSdk = 29
        targetSdk = 36
        versionCode = 10
        versionName = "0.1.9"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk { abiFilters += "arm64-v8a" }
        externalNativeBuild { cmake { arguments += "-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON" } }
    }
    ndkVersion = "27.1.12297006"
    externalNativeBuild { cmake { path = file("src/main/cpp/CMakeLists.txt"); version = "3.22.1" } }
    packaging {
        jniLibs { useLegacyPackaging = true }
        resources.merges.add("META-INF/LICENSE.md")
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    // Keep the original preview certificate without using the regenerable SDK path.
    val github = signingConfigs.create("github") {
        initWith(signingConfigs.getByName("debug"))
        storeFile = signingFile
    }
    buildTypes {
        debug {
            if (continuity) signingConfig = github
            else if (!isolated) applicationIdSuffix = ".dev"
        }
        release {
            isMinifyEnabled = false
            signingConfig = github
        }
    }
    lint { abortOnError = true }
}

kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

val verifyGithubSigner = tasks.register("verifyGithubSigner") {
    val signing = android.signingConfigs.getByName("github")
    doLast {
        check(!isolated) { "테스트 패키지는 배포할 수 없습니다." }
        check(signingFile.isFile) { "고정 서명키가 없습니다. 기존 키를 복원하세요. 새 키를 만들지 마세요." }
        val fingerprint = runCatching {
            val store = KeyStore.getInstance(signingFile, signing.storePassword!!.toCharArray())
            check(store.isKeyEntry(signing.keyAlias))
            val certificate = store.getCertificate(signing.keyAlias)
            MessageDigest.getInstance("SHA-256").digest(certificate.encoded).joinToString("") { "%02x".format(it) }
        }.getOrNull()
        check(fingerprint == certificatePin) { "v0.1.3 공개 인증서와 일치하지 않습니다. 서명을 중단합니다." }
    }
}

tasks.matching { it.name == "preReleaseBuild" || (continuity && it.name == "preDebugBuild") }
    .configureEach { dependsOn(verifyGithubSigner) }

dependencies {
    implementation("androidx.activity:activity-ktx:1.10.1")
    implementation("org.apache.commons:commons-compress:1.28.0")
    implementation("commons-codec:commons-codec:1.19.0")
    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("com.hierynomus:sshj:0.40.0")
    androidTestImplementation("org.bouncycastle:bcprov-jdk18on:1.87")
    androidTestImplementation("org.bouncycastle:bcpkix-jdk18on:1.87")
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

// Compare the release classpath to the artifacts checked against the upstream repositories.
val verifyRuntimeIntegrity = tasks.register("verifyRuntimeIntegrity") {
    val runtime = configurations.named("releaseRuntimeClasspath")
    val pins = rootProject.file("gradle/runtime-sha256.json")
    val firmware = rootProject.file("gradle/firmware-sha256.json")
    val nativeManifest = file("src/main/assets/runtime-manifest.json")
    val main = file("src/main")
    doLast {
        fun digest(file: File): String {
            val sha = MessageDigest.getInstance("SHA-256")
            file.inputStream().buffered().use { input ->
                val buffer = ByteArray(65536)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    sha.update(buffer, 0, count)
                }
            }
            return sha.digest().joinToString("") { "%02x".format(it) }
        }
        val json = groovy.json.JsonSlurper()
        val expected = json.parse(pins) as Map<*, *>
        val actual = runtime.get().resolvedConfiguration.resolvedArtifacts.associate {
            val id = it.moduleVersion.id
            "${id.group}:${id.name}:${id.version}:${it.file.name}" to digest(it.file)
        }
        check(actual == expected) { "배포 의존성 목록 또는 SHA-256이 달라졌습니다. 원본을 확인하세요." }
        for ((path, hash) in json.parse(firmware) as Map<*, *>) {
            check(digest(main.resolve(path.toString())) == hash) { "펌웨어 검증 실패: $path" }
        }
        for (row in json.parse(nativeManifest) as List<*>) {
            val lib = row as Map<*, *>
            val path = "jniLibs/arm64-v8a/${lib["file"]}"
            check(digest(main.resolve(path)) == lib["sha256"]) { "네이티브 모듈 검증 실패: $path" }
        }
    }
}
tasks.matching { it.name == "preReleaseBuild" }.configureEach { dependsOn(verifyRuntimeIntegrity) }
