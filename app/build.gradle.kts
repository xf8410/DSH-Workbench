import java.security.KeyStore
import java.security.MessageDigest
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
    alias(libs.plugins.room)
}

val appVersion = Properties().apply {
    rootProject.file("version.properties").inputStream().use { load(it) }
}

val thirdPartyOut: String = providers.gradleProperty("dsh.thirdPartyOut").orElse("../toolchains/out/third-party").get()

fun shizukuPin(name: String): String =
    Regex("^$name=(\\S+)$", RegexOption.MULTILINE).find(rootProject.file("tools/fetch-shizuku.sh").readText())?.groupValues?.get(1)
        ?: error("tools/fetch-shizuku.sh: missing $name pin")

// ── 固定签名（签名固定 / signature pinning）────────────────────────────────────
// Release 包永远用同一张证书：本地、CI、fork 构建出来的 APK 证书一致，覆盖安装永不卸载。
// 口令来源优先级：-Pdsh.signing.<k> › 环境变量 DSH_SIGNING_<K> › 仓库默认（仅够让 fork 直接跑）。
// 证书指纹在这里算一次，写进 BuildConfig.SIGNING_CERT_SHA256：App 运行时可自检"我是不是被换了签名"。
val signingProp = { k: String -> providers.gradleProperty("dsh.signing.$k").orNull }
fun signingEnv(k: String): String? =
    System.getenv("DSH_SIGNING_" + k.replace(Regex("([a-z])([A-Z])"), "$1_$2").uppercase()).orEmpty().ifBlank { null }
val repoKeystore = rootProject.file("signing/release.keystore")
val keystoreFile: File? = signingProp("storeFile")?.let { file(it) } ?: repoKeystore.takeIf { it.isFile }
val storePass: String = signingProp("storePassword") ?: signingEnv("storePassword") ?: "hualuo-override-install-2026"
val keyAliasName: String = signingProp("keyAlias") ?: signingEnv("keyAlias") ?: "hualuo"
val keyPass: String = signingProp("keyPassword") ?: signingEnv("keyPassword") ?: storePass
val signingCertSha256: String = runCatching<String> {
    val store = keystoreFile ?: error("signing/release.keystore is missing")
    val type = if (store.name.endsWith(".p12")) "PKCS12" else "JKS"
    val ks = KeyStore.getInstance(type)
    store.inputStream().use { ks.load(it, storePass.toCharArray()) }
    val cert = ks.getCertificate(keyAliasName) ?: error("keystore has no alias $keyAliasName")
    MessageDigest.getInstance("SHA-256").digest(cert.encoded).joinToString(":") { b -> "%02X".format(b) }
}.getOrElse { "unset" }

android {
    namespace = "io.github.jackwener.dsh"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        // 与手机上已装的 0.4.1（旧签名，无法覆盖）并存：换包名安装，旧 App 和数据原样保留。
        // 默认包名 .wb（与手机上旧签名 0.4.1 的 .dsh 并存）。
        // 双开包用 -Pdsh.applicationId=io.github.jackwener.dsh.dual 构建，其余完全一致：
        // 换名只为让两个实例并存，签名仍是 signing/release.keystore。
        applicationId = providers.gradleProperty("dsh.applicationId").getOrElse("io.github.jackwener.dsh.wb")
        minSdk = 29
        targetSdk = 36
        versionCode = appVersion.getProperty("versionCode").toInt()
        versionName = appVersion.getProperty("versionName")
        ndk { abiFilters += "arm64-v8a" }
        // Bundled official Shizuku APK (in-app install/update); pinned in tools/fetch-shizuku.sh.
        buildConfigField("String", "SHIZUKU_VERSION", "\"${shizukuPin("VERSION")}\"")
        buildConfigField("long", "SHIZUKU_VERSION_CODE", "${shizukuPin("VERSION_CODE")}L")
        // 固定签名的证书指纹与技术别名（构建时从 keystore 现算，用于运行时自检，见 core/platform/SigningCheck.kt）。
        buildConfigField("String", "SIGNING_CERT_SHA256", "\"$signingCertSha256\"")
        buildConfigField("String", "SIGNING_KEY_ALIAS", "\"$keyAliasName\"")
    }

    signingConfigs {
        if (keystoreFile != null) create("release") {
            storeFile = keystoreFile
            storePassword = storePass
            keyAlias = keyAliasName
            keyPassword = keyPass
            // minSdk 29 makes AGP drop v1 (JAR) signing, but some vendor installers, file managers and app stores
            // only look for META-INF signature files and reject the APK as unsigned. Ship v1+v2+v3.
            enableV1Signing = true
            enableV2Signing = true
            enableV3Signing = true
        }
    }
    buildTypes {
        release {
            // R8 stays off until a minified build has been verified on a device.
            isMinifyEnabled = false
            isShrinkResources = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }
    testOptions {
        unitTests.isIncludeAndroidResources = true
        // Robolectric reaches into java.io.FileDescriptor on JDK 17+.
        unitTests.all { it.jvmArgs("--add-exports=java.base/jdk.internal.access=ALL-UNNAMED", "--add-opens=java.base/java.io=ALL-UNNAMED") }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
        aidl = true
        buildConfig = true
    }
    packaging {
        jniLibs {
            useLegacyPackaging = true
            // require-builtin is replaced by --expose-internals (js/patches/02); never ship the old addon.
            excludes += "**/libdsh_require_builtin.so"
        }
    }
    // Native engine (libnode, JNI wrapper, addons, rg) and the dsh engine bundle are built outside Gradle:
    // native/build.sh and js/build-engine.sh. Point these at their output directories.
    sourceSets["main"].jniLibs.directories += providers.gradleProperty("dsh.nativeOut").orElse("../toolchains/out/jniLibs").get()
    sourceSets["main"].assets.directories += providers.gradleProperty("dsh.engineOut").orElse("../toolchains/out/engine").get()
    // assets/shizuku/{shizuku.apk,LICENSE}, written by tools/fetch-shizuku.sh (task fetchShizuku below).
    sourceSets["main"].assets.directories += "$thirdPartyOut/assets"
}

// Downloads + verifies (sha256 and signing cert) the pinned Shizuku release; a no-op once it is there.
// -Pdsh.fetchShizuku=false skips it: the app then falls back to Play Store / GitHub for installing Shizuku.
val fetchShizuku = tasks.register<Exec>("fetchShizuku") {
    val script = rootProject.file("tools/fetch-shizuku.sh")
    val out = file(thirdPartyOut)
    inputs.file(script)
    outputs.dir(out.resolve("assets/shizuku"))
    // Git archives and API-created commits may not preserve the executable bit.
    commandLine("bash", script.absolutePath, out.absolutePath)
}
if (providers.gradleProperty("dsh.fetchShizuku").orElse("true").get().toBoolean()) {
    tasks.named("preBuild") { dependsOn(fetchShizuku) }
}

kotlin { jvmToolchain(21) }

room { schemaDirectory("$projectDir/schemas") }

dependencies {
    implementation(project(":engine"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.core.splashscreen)
    // 用浏览器登录 (#49): the sign-in flow in a Custom Tab when Google refuses the in-app WebView.
    implementation(libs.androidx.browser)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.service)
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.androidx.navigation.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.compose.ui.tooling.preview)
    debugImplementation(libs.compose.ui.tooling)
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    implementation(libs.hilt.viewmodel.compose)
    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)
    implementation(libs.datastore.preferences)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.shizuku.api)
    implementation(libs.shizuku.provider)
    implementation(libs.coil.compose)
    implementation(libs.markdown.m3)
    // Manual SSH workspaces (user-created, one connection): verified host key before any password.
    implementation(libs.jsch)
    testImplementation(libs.junit)
    // Back-stack tests: the real nav graph on a TestNavHostController (Robolectric for the Android framework bits).
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.navigation.testing)
    // Room migration tests on the JVM: the real SQLite engine runs the migration SQL against the exported schemas.
    testImplementation(libs.sqlite.jdbc)
    // Geofences on devices with Play services (background-FGS-start exempt); LocationManager otherwise.
    implementation(libs.play.services.location)
    // PDF text for file_read (Apache-2.0, ~3 MB). BouncyCastle is only needed for encrypted PDFs, which
    // file_read reports as unreadable instead (saves ~8 MB).
    implementation(libs.pdfbox.android) { exclude(group = "org.bouncycastle") }
    // Offline text recognition (Chinese + Latin, bundled model) for custom-drawn screens without readable nodes.
    implementation(libs.mlkit.text.chinese)
}

/** 打印固定签名的身份：CI 用它断言 APK 的证书与仓库 keystore 完全一致（签名没漂移）。 */
tasks.register("printSigningCert") {
    group = "verification"
    description = "Print the release keystore certificate SHA-256 and alias."
    // 只捕获 String：脚本对象引用会让 configuration cache 无法存储（Gradle 9 直接失败）。
    val storePath: String = keystoreFile?.absolutePath ?: "none"
    val alias: String = keyAliasName
    val fingerprint: String = signingCertSha256
    doLast {
        println("signing.keystore=$storePath")
        println("signing.alias=$alias")
        println("signing.certSha256=$fingerprint")
    }
}