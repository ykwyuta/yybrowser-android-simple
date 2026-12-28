import javax.inject.Inject
import org.gradle.process.ExecOperations

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

/** `rust/` の中核を、対応する CPU ごとにビルドして jniLibs の形に並べる。 */
abstract class CargoBuild @Inject constructor(private val exec: ExecOperations) : DefaultTask() {
    /** ABI の名前 → Rust のターゲット */
    @get:Input
    abstract val targets: MapProperty<String, String>

    @get:Input
    abstract val minSdk: Property<Int>

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sources: ConfigurableFileCollection

    @get:Internal
    abstract val crate: DirectoryProperty

    @get:Internal
    abstract val ndk: DirectoryProperty

    @get:OutputDirectory
    abstract val output: DirectoryProperty

    @TaskAction
    fun build() {
        val os = System.getProperty("os.name").lowercase()
        val windows = "windows" in os
        val prebuilt = if (windows) "windows-x86_64" else if ("mac" in os) "darwin-x86_64" else "linux-x86_64"
        val clang = ndk.get().file("toolchains/llvm/prebuilt/$prebuilt/bin/clang" + if (windows) ".exe" else "").asFile
        val out = output.get().asFile
        out.deleteRecursively()
        // 1 回の呼び出しにまとめると、CPU ごとのビルドが並行して進む
        exec.exec {
            workingDir = crate.get().asFile
            commandLine(listOf("cargo", "build", "--locked", "--release", "--lib") + targets.get().values.flatMap { listOf("--target", it) })
            targets.get().values.forEach { target ->
                val name = target.uppercase().replace('-', '_')
                environment("CARGO_TARGET_${name}_LINKER", clang.path)
                environment(
                    "CARGO_TARGET_${name}_RUSTFLAGS",
                    // 16 KB ページの端末でも読み込めるようにする
                    "-Clink-arg=--target=$target${minSdk.get()} -Clink-arg=-Wl,-z,max-page-size=16384",
                )
            }
        }
        targets.get().forEach { (abi, target) ->
            crate.file("target/$target/release/libyybrowser.so").get().asFile
                .copyTo(out.resolve("$abi/libyybrowser.so"))
        }
    }
}

// 手元の確認では `-Pabi=x86_64` のように 1 つに絞れる
val abis = mapOf("arm64-v8a" to "aarch64-linux-android", "x86_64" to "x86_64-linux-android")
    .filterKeys { providers.gradleProperty("abi").orNull?.equals(it) ?: true }

android {
    namespace = "dev.yybrowser"
    compileSdk = 36
    ndkVersion = "28.2.13676358"

    defaultConfig {
        applicationId = "dev.yybrowser.simple"
        minSdk = 30
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
        ndk { abiFilters += abis.keys }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }
}

val cargoBuild = tasks.register<CargoBuild>("cargoBuild") {
    targets.putAll(abis)
    minSdk.set(30)
    crate.set(rootProject.layout.projectDirectory.dir("rust"))
    sources.from(
        rootProject.fileTree("rust/src"),
        rootProject.files("rust/Cargo.toml", "rust/Cargo.lock"),
    )
    ndk.set(androidComponents.sdkComponents.ndkDirectory)
}

androidComponents {
    onVariants { it.sources.jniLibs?.addGeneratedSourceDirectory(cargoBuild, CargoBuild::output) }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.03.01"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.core:core-ktx:1.18.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.10.0")
    implementation("androidx.webkit:webkit:1.15.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")

    testImplementation("junit:junit:4.13.2")
}
