import com.android.build.api.variant.ApplicationVariant
import java.util.Properties
import javax.inject.Inject

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

val ndkVer = "30.0.16248370"
val abiList = listOf("arm64-v8a", "x86_64")
// foxy-core checkout: `foxy.core=` in gradle.properties / -P, default a sibling `core` folder
val coreRoot = rootProject.layout.projectDirectory.dir(providers.gradleProperty("foxy.core").orNull ?: "../core")

android {
    namespace = "net.foxynet.foxy"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    ndkVersion = ndkVer

    defaultConfig {
        applicationId = "net.foxynet.foxy"
        minSdk = 26
        targetSdk = 36
        // Reproducible versioning: versionName from gradle.properties, versionCode = major*10000 + minor*100 + patch.
        val v = (providers.gradleProperty("foxy.version").orNull ?: "1.0.0").split('.').map { it.toInt() }
        versionCode = v[0] * 10000 + v[1] * 100 + v[2]
        versionName = v.joinToString(".")
        ndk { abiFilters += abiList }
    }

    // Release signing: the upload key from keystore.properties (never committed). Without it the release
    // build is unsigned (Play App Signing holds the app signing key; the publisher keeps the upload key).
    val keystoreProps = rootProject.file("keystore.properties").takeIf { it.exists() }?.let { f -> Properties().apply { f.inputStream().use { load(it) } } }
    signingConfigs {
        if (keystoreProps != null) create("upload") {
            storeFile = rootProject.file(keystoreProps.getProperty("storeFile"))
            storePassword = keystoreProps.getProperty("storePassword")
            keyAlias = keystoreProps.getProperty("keyAlias")
            keyPassword = keystoreProps.getProperty("keyPassword")
        }
    }

    // GitHub APKs: one per ABI plus a universal one; Play gets the AAB (split per ABI by Play).
    splits {
        abi {
            isEnable = providers.gradleProperty("foxy.apks").isPresent // AGP builds no AAB with ABI splits on
            reset()
            include(*abiList.toTypedArray())
            isUniversalApk = true
        }
    }

    // GitHub APKs store the native libs compressed (arm64 about 116 -> 50 MB); the installer unpacks them, which
    // every Android 8+ does. Play's AAB keeps them uncompressed: Play compresses the download itself.
    packaging { jniLibs { useLegacyPackaging = providers.gradleProperty("foxy.apks").isPresent } }

    buildTypes {
        release {
            if (keystoreProps != null) signingConfig = signingConfigs.getByName("upload")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
}

/** Builds `libfoxy.so` for every ABI with cargo-ndk (release profile, 16 KB pages). */
abstract class CargoNdk @Inject constructor(private val exec: ExecOperations) : DefaultTask() {
    @get:Internal abstract val coreDir: DirectoryProperty
    @get:InputFiles abstract val sources: ConfigurableFileCollection
    @get:Input abstract val abis: ListProperty<String>
    @get:Input abstract val ndkHome: Property<String>
    @get:OutputDirectory abstract val outDir: DirectoryProperty

    @TaskAction fun run() {
        exec.exec {
            workingDir = coreDir.get().asFile
            environment("ANDROID_NDK_HOME", ndkHome.get())
            // Limitation: NDK r28+ already links 16 KB pages; the flag keeps it true for older NDKs too.
            val flags = "-C link-arg=-Wl,-z,max-page-size=16384"
            environment("CARGO_TARGET_AARCH64_LINUX_ANDROID_RUSTFLAGS", flags)
            environment("CARGO_TARGET_X86_64_LINUX_ANDROID_RUSTFLAGS", flags)
            commandLine(listOf("cargo", "ndk") + abis.get().flatMap { listOf("-t", it) } +
                listOf("--platform", "26", "-o", outDir.get().asFile.path, "build", "-p", "foxy-ffi", "--release"))
        }
    }
}

/** Generates the Kotlin bindings from the built library (UniFFI library mode). */
abstract class UniffiBindgen @Inject constructor(private val exec: ExecOperations) : DefaultTask() {
    @get:Internal abstract val coreDir: DirectoryProperty
    @get:InputDirectory abstract val libs: DirectoryProperty
    @get:OutputDirectory abstract val outDir: DirectoryProperty

    @TaskAction fun run() {
        exec.exec {
            workingDir = coreDir.get().asFile
            commandLine("cargo", "run", "-q", "-p", "foxy-ffi", "--features", "bindgen", "--bin", "uniffi-bindgen", "--",
                "generate", "--library", libs.get().file("arm64-v8a/libfoxy.so").asFile.path,
                "--language", "kotlin", "--no-format", "--out-dir", outDir.get().asFile.path)
        }
    }
}

/** Builds `libfoxyengines.so` (Xray-core, sing-box, amneziawg-go in one Go runtime) from engines/go. */
abstract class GoEngines @Inject constructor(private val exec: ExecOperations) : DefaultTask() {
    @get:Internal abstract val srcDir: DirectoryProperty
    @get:InputFiles abstract val sources: ConfigurableFileCollection
    @get:Input abstract val abis: ListProperty<String>
    @get:Input abstract val ndkHome: Property<String>
    @get:Input abstract val goExe: Property<String>
    @get:OutputDirectory abstract val outDir: DirectoryProperty

    @TaskAction fun run() {
        val win = System.getProperty("os.name").startsWith("Windows")
        val host = if (win) "windows-x86_64" else if (System.getProperty("os.name").startsWith("Mac")) "darwin-x86_64" else "linux-x86_64"
        for (abi in abis.get()) {
            val (goArch, triple) = when (abi) {
                "arm64-v8a" -> "arm64" to "aarch64-linux-android"
                "x86_64" -> "amd64" to "x86_64-linux-android"
                else -> error("unsupported ABI $abi")
            }
            val cc = "${ndkHome.get()}/toolchains/llvm/prebuilt/$host/bin/${triple}26-clang" + if (win) ".cmd" else ""
            exec.exec {
                workingDir = srcDir.get().asFile
                environment(mapOf("GOTOOLCHAIN" to "go1.27.4", "CGO_ENABLED" to "1", "GOOS" to "android", "GOARCH" to goArch, "CC" to cc))
                commandLine(goExe.get(), "build", "-trimpath", "-buildmode=c-shared",
                    "-ldflags", "-s -w -buildid= -checklinkname=0 -extldflags=-Wl,-z,max-page-size=16384",
                    "-tags", "with_quic,with_gvisor,with_utls,with_wireguard,with_openvpn,with_openconnect,with_tailscale,with_naive_outbound",
                    "-o", outDir.get().file("$abi/libfoxyengines.so").asFile.path, ".")
            }
            outDir.get().file("$abi/libfoxyengines.h").asFile.delete()
        }
    }
}

// Machine-local tool paths (`foxy.go=` the Go launcher), next to sdk.dir.
val localProps = Properties().apply {
    rootProject.file("local.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
}
val engineSrc = rootProject.layout.projectDirectory.dir("engines/go")
val goEngines = tasks.register<GoEngines>("goEngines") {
    srcDir.set(engineSrc)
    sources.from(fileTree(engineSrc) { include("*.go", "go.mod", "go.sum") })
    abis.set(abiList)
    ndkHome.set(androidComponents.sdkComponents.sdkDirectory.map { it.dir("ndk/$ndkVer").asFile.path })
    goExe.set(localProps.getProperty("foxy.go") ?: "go")
    outDir.set(layout.buildDirectory.dir("go/jniLibs"))
}

val cargoNdk = tasks.register<CargoNdk>("cargoNdk") {
    coreDir.set(coreRoot)
    sources.from(fileTree(coreRoot) { include("crates/**/*.rs", "crates/**/Cargo.toml", "crates/**/*.ftl", "Cargo.toml", "Cargo.lock", "i18n/**") })
    abis.set(abiList)
    ndkHome.set(androidComponents.sdkComponents.sdkDirectory.map { it.dir("ndk/$ndkVer").asFile.path })
    outDir.set(layout.buildDirectory.dir("rust/jniLibs"))
}
val bindgen = tasks.register<UniffiBindgen>("uniffiBindgen") {
    coreDir.set(coreRoot)
    libs.set(cargoNdk.flatMap { it.outDir })
    outDir.set(layout.buildDirectory.dir("generated/uniffi"))
}

// A foxy-core release's Android build (`foxy.coreDist=` the extracted foxy-core folder: jniLibs/ and kotlin/) in place
// of building libfoxy.so and its bindings from the core checkout
val coreDist = providers.gradleProperty("foxy.coreDist").orNull?.let { file(it) }

androidComponents.onVariants { v: ApplicationVariant ->
    if (coreDist != null) {
        v.sources.jniLibs?.addStaticSourceDirectory(coreDist.resolve("jniLibs").path)
        v.sources.kotlin?.addStaticSourceDirectory(coreDist.resolve("kotlin").path)
    } else {
        v.sources.jniLibs?.addGeneratedSourceDirectory(cargoNdk, CargoNdk::outDir)
        v.sources.kotlin?.addGeneratedSourceDirectory(bindgen, UniffiBindgen::outDir)
    }
    v.sources.jniLibs?.addGeneratedSourceDirectory(goEngines, GoEngines::outDir)
    // The default geo set (geoip.dat, geosite.dat), packaged as assets/geo/: `foxy.geo=` in local.properties (a
    // folder holding both), else Xray-core's own from engines/geo/fetch.sh
    (localProps.getProperty("foxy.geo")?.let { file(it) } ?: rootProject.file("engines/geo/out")).takeIf { it.resolve("geoip.dat").isFile }?.let { geo ->
        val staged = layout.buildDirectory.dir("geo-assets").get().asFile.resolve("geo")
        staged.mkdirs()
        listOf("geoip.dat", "geosite.dat").forEach { n -> geo.resolve(n).copyTo(staged.resolve(n), overwrite = true) }
        v.sources.assets?.addStaticSourceDirectory(staged.parentFile.path)
    }
    // libfoxyike.so + strongSwan from engines/ike/build.sh (ndk-build)
    rootProject.file("engines/ike/out").takeIf { it.isDirectory }?.let { v.sources.jniLibs?.addStaticSourceDirectory(it.path) }
        ?: logger.warn("engines/ike/out is missing: this APK has no IKEv2 / L2TP (run engines/ike/build.sh)")
}

dependencies {
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.coroutines.android)
    implementation(libs.serialization.json)
    implementation(libs.haze)
    implementation(libs.haze.blur)
    implementation(libs.zxing)
    implementation(libs.camera.camera2)
    implementation(libs.camera.lifecycle)
    implementation(libs.camera.view)
    implementation("${libs.jna.get()}@aar")
    debugImplementation(libs.compose.ui.tooling)
    testImplementation(libs.junit)
}
