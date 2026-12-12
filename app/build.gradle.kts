import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.hiddenApi)
}

// ==================== rustic 依赖版本 ====================

// 直接读 rust_bridge/rustic_bridge/Cargo.toml，编译期写进 BuildConfig，设置页用来展示
val cargoTomlText = providers.fileContents(
    layout.projectDirectory.file("src/main/rust_bridge/rustic_bridge/Cargo.toml")
).asText

fun cargoCrateVersion(text: String, crate: String): String {
    val escaped = Regex.escape(crate)
    // rustic_backend = { version = "0.7.0", default-features = false }
    Regex("""(?m)^\s*$escaped\s*=\s*\{[^}]*?version\s*=\s*"([^"]+)"""")
        .find(text)?.groupValues?.get(1)
        ?.let { return it }
    // rustic_core = "0.13.0"
    Regex("""(?m)^\s*$escaped\s*=\s*"([^"]+)"""")
        .find(text)?.groupValues?.get(1)
        ?.let { return it }
    return "unknown"
}

val rusticCoreVersion = cargoCrateVersion(cargoTomlText.getOrElse(""), "rustic_core")
val rusticBackendVersion = cargoCrateVersion(cargoTomlText.getOrElse(""), "rustic_backend")

// 更新检查要比对的版本号，和 versionName 同一个来源（CI 用 -PversionName 覆盖）
val appVersionName = providers.gradleProperty("versionName").orNull
    ?.takeIf { it.isNotBlank() } ?: "1.0.0"

android {
    namespace = "com.cc.libackupnext"
    compileSdk {
        version = release(37)
    }
    ndkVersion = "30.0.16248370"

    defaultConfig {
        applicationId = "com.cc.libackupnext"
        minSdk = 31
        targetSdk = 37
        // CI 用 -PversionName / -PversionCode 覆盖；本地不传就是 1 / 1.0
        versionCode = providers.gradleProperty("versionCode").orNull?.toIntOrNull() ?: 1
        versionName = appVersionName

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        // 设置页展示用（值来自 Cargo.toml）
        buildConfigField("String", "RUSTIC_CORE_VERSION", "\"$rusticCoreVersion\"")
        buildConfigField("String", "RUSTIC_BACKEND_VERSION", "\"$rusticBackendVersion\"")
        // 启动时检查更新用：GitHub release 的 tag_name 就是这个值
        buildConfigField("String", "APP_VERSION", "\"$appVersionName\"")
    }

    buildTypes {
        debug {
            // 调试包同时带 x86_64，方便模拟器跑
            ndk {
                abiFilters += listOf("arm64-v8a", "x86_64")
            }
        }
        release {
            // 正式包只打 arm64-v8a
            ndk {
                abiFilters += "arm64-v8a"
            }
            // 只裁剪 + 优化，不混淆（混淆 androidx 会导致正式包启动闪退，见 proguard-rules.pro）
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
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

    // 纯逻辑单测（Retention / OperationPlan / usecase）跑在 JVM 上，
    // 它们间接调用的 android.util.Log 需要返回默认值而不是抛「not mocked」
    testOptions {
        unitTests.isReturnDefaultValues = true
    }

    packaging {
        jniLibs {
            // cargo-ndk 会把依赖 crate 的 cdylib 一起拷进来，这里只保留我们自己的库
            excludes += "**/libcrc_fast-*.so"
            // go build -o xxx.so 会顺带生成 xxx.h，别打进 APK
            excludes += "**/*.h"
            // librclone.so 是精简版 rclone 的 c-shared 库，librclone_bridge.so 会按
            // nativeLibraryDir 里的绝对路径 dlopen 它，所以这些 .so 都必须解压出来
            // 压缩 APK 里的 .so（安装时解压），能省一大截体积
            useLegacyPackaging = true
        }
        dex {
            useLegacyPackaging = true
        }
    }
}

dependencies {
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.material3)
    implementation(libs.materialKolor)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation("top.yukonga.miuix.kmp:miuix-ui:0.5.1")
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    testImplementation(libs.junit)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    debugImplementation(libs.androidx.compose.ui.tooling)

    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.compose.material3.icons)

    implementation(libs.libsu.core)
    implementation(libs.libsu.service)
    implementation(libs.rikkax.parcelablelist)


    implementation(platform(libs.kotlinx.serialization.bom))
    implementation(libs.kotlinx.serialization.json)

    implementation(libs.hiddenApi.runtime)
    compileOnly(project(":hidden-api"))

}

// ==================== rustic JNI 库 ====================

val rustDir = rootProject.layout.projectDirectory.dir("app/src/main/rust_bridge")
val jniLibsDir = layout.projectDirectory.dir("src/main/jniLibs")

/** 从 local.properties 的 sdk.dir 推出 NDK 路径，给 cargo-ndk 用。 */
val ndkHome: String? = run {
    System.getenv("ANDROID_NDK_HOME")?.takeIf { it.isNotBlank() }?.let { return@run it }

    val localProperties = rootProject.file("local.properties")
    if (!localProperties.exists()) return@run null

    val sdkDir = Properties().apply {
        localProperties.inputStream().use { load(it) }
    }.getProperty("sdk.dir") ?: return@run null

    val ndkRoot = file("$sdkDir/ndk")
    ndkRoot.listFiles()
        ?.filter { it.isDirectory }
        ?.maxByOrNull { it.name }
        ?.absolutePath
}

val cargoBinDir: String? = run {
    val home = File(System.getProperty("user.home"), ".cargo/bin")
    home.takeIf { it.isDirectory }?.absolutePath
}

val cargoCmd: String = run {
    System.getenv("CARGO")?.takeIf { it.isNotBlank() }?.let { return@run it }

    cargoBinDir?.let { dir ->
        listOf(File(dir, "cargo.exe"), File(dir, "cargo"))
            .firstOrNull { it.exists() }?.absolutePath
    } ?: "cargo"
}

// 默认两个 ABI；打正式包可以 `-PrustAbis=arm64-v8a` 只编 v8a，省一半时间
val rustAbis: List<String> = (providers.gradleProperty("rustAbis").orNull ?: "arm64-v8a,x86_64")
    .split(",")
    .map { it.trim() }
    .filter { it.isNotEmpty() }

val buildRust = tasks.register<Exec>("buildRust") {
    group = "build"
    description = "编译 rustic_bridge / rclone_bridge 两个 JNI 库（默认 arm64-v8a + x86_64，可用 -PrustAbis 指定）"

    workingDir = rustDir.asFile
    ndkHome?.let { environment("ANDROID_NDK_HOME", it) }
    cargoBinDir?.let {
        val path = System.getenv("PATH").orEmpty()
        environment("PATH", if (path.isBlank()) it else "$it${File.pathSeparator}$path")
    }

    commandLine(
        buildList {
            add(cargoCmd)
            add("ndk")
            rustAbis.forEach {
                add("-t")
                add(it)
            }
            add("-P")
            add("30")
            add("-o")
            add(jniLibsDir.asFile.absolutePath)
            add("build")
            add("--release")
            // virtual workspace：显式带 --workspace，保证两个 cdylib 都产出
            add("--workspace")
        }
    )

    inputs.file(rustDir.file("Cargo.toml"))
    // 两个 crate 的源码 / manifest 都要进 inputs，改任意一个都触发重编
    inputs.dir(rustDir.dir("rustic_bridge/src"))
    inputs.file(rustDir.file("rustic_bridge/Cargo.toml"))
    inputs.dir(rustDir.dir("rclone_bridge/src"))
    inputs.dir(rustDir.dir("vendor"))
    inputs.file(rustDir.file("rclone_bridge/Cargo.toml"))
    inputs.file(rustDir.file("Cargo.lock"))
    outputs.dir(jniLibsDir)
}

// ==================== 精简 librclone（进程内 RC 库） ====================

/** 和 cargoCmd 一样，允许用环境变量 GO 指定 go 可执行文件，否则交给 PATH 解析。 */
val goCmd: String = System.getenv("GO")?.takeIf { it.isNotBlank() } ?: "go"

val librcloneSrcDir = rootProject.layout.projectDirectory.dir("app/librclone")

/**
 * rclone v1.76.0 的 SMB 连接池在 DirMove / List 里写了 `defer f.putConnection(&cn, err)`，
 * defer 参数在注册时求值、err 恒为 nil，坏会话跳过 Echo 检查被塞回池子且复用不探活，
 * 表现为列目录永久 500。上游 master 已修，v1.76.0 是最新发布版。
 *
 * 不能用 `go build -overlay`（Go 禁止替换 GOMODCACHE 下的文件），所以把整个 rclone
 * 复制到 build 目录、摘掉 backend/smb/smb.go 由补丁文件顶上，再用带 `replace` 的
 * 替代 go.mod（`-modfile`）编译。
 */
val rclonePatchSrc = librcloneSrcDir.file("rclone-patch/smb.go")

/** Go 自己的判断最准；拿不到就按默认布局拼。 */
val goModCache: String = runCatching {
    providers.exec {
        commandLine(goCmd, "env", "GOMODCACHE")
    }.standardOutput.asText.get().trim()
}.getOrDefault("").ifEmpty {
    File(System.getProperty("user.home"), "go/pkg/mod").absolutePath
}

val rcloneVersion: String = run {
    val text = providers.fileContents(librcloneSrcDir.file("go.mod")).asText.getOrElse("")
    Regex("github\\.com/rclone/rclone v(\\S+)").find(text)?.groupValues?.get(1)
        ?: error("app/librclone/go.mod 里找不到 rclone 版本，补丁副本无法定位")
}

val rcloneCacheDir = File(goModCache, "github.com/rclone/rclone@v$rcloneVersion")
val rclonePatchedSrc = layout.buildDirectory.dir("rclone-patched/src")

/** 替代 go.mod：与 app/librclone/go.mod 相同，只多一条指向补丁副本的 replace。 */
val rcloneAltModFile = layout.buildDirectory.file("rclone-patched/librclone.mod")

/** module cache 为空时（首次 clone / 换机器）先把它拉下来。 */
val downloadRcloneModule = tasks.register<Exec>("downloadRcloneModule") {
    group = "build"
    description = "确保 module cache 里有 rclone $rcloneVersion（补丁副本的来源）"

    workingDir = librcloneSrcDir.asFile
    inputs.file(librcloneSrcDir.file("go.mod"))
    environment("GOTOOLCHAIN", "auto")
    environment(
        "GOPROXY",
        System.getenv("GOPROXY").takeUnless { it.isNullOrBlank() } ?: "https://goproxy.cn,direct"
    )
    commandLine(goCmd, "mod", "download", "github.com/rclone/rclone")
}

val prepareRcloneSrc = tasks.register<Sync>("prepareRcloneSrc") {
    group = "build"
    description = "把 rclone $rcloneVersion 复制到 build 目录并覆盖 SMB 连接池补丁文件"

    from(rcloneCacheDir) {
        // 摘掉这份，让补丁文件成为唯一来源（不依赖同名覆盖的处理顺序）
        exclude("backend/smb/smb.go")
    }
    from(rclonePatchSrc) { into("backend/smb") }
    into(rclonePatchedSrc)

    filePermissions { unix("rw-r--r--") }
    dirPermissions { unix("rwxr-xr-x") }

    dependsOn(downloadRcloneModule)
    inputs.file(librcloneSrcDir.file("go.mod"))
    inputs.file(rclonePatchSrc)
    inputs.file(File(rcloneCacheDir, "go.mod"))
    outputs.dir(rclonePatchedSrc)
}

run {
    // replace 的相对路径按主模块根（app/librclone）解析，绕不到 build 目录，只能写绝对路径。
    // 这个文件每次配置时重写，机器搬家自然跟上。
    val patchedDir = rclonePatchedSrc.get().asFile.absolutePath.replace("\\", "/")
    val modFile = rcloneAltModFile.get().asFile
    modFile.parentFile.mkdirs()
    modFile.writeText(
        librcloneSrcDir.file("go.mod").asFile.readText() +
            "\n// 本地补丁副本：rclone $rcloneVersion + SMB 连接池的两处 defer 修复（见 backend/smb/smb.go 头部）\n" +
            "replace github.com/rclone/rclone => $patchedDir\n"
    )
    // -modfile 要求配套的 go.sum 叫 <名字>.sum
    librcloneSrcDir.file("go.sum").asFile.copyTo(
        modFile.resolveSibling(modFile.nameWithoutExtension + ".sum"),
        overwrite = true
    )
}

/** GOOS=android + c-shared 必须走 NDK 的 clang；Windows 上带 .cmd 后缀。 */
val librcloneHostTag: String = run {
    val osName = System.getProperty("os.name").orEmpty()
    when {
        osName.startsWith("Windows") -> "windows-x86_64"
        osName.startsWith("Mac") -> "darwin-x86_64"
        else -> "linux-x86_64"
    }
}
val librcloneClangExt: String = if (librcloneHostTag == "windows-x86_64") ".cmd" else ""

/** ABI -> (GOARCH, NDK clang 前缀)。debug 要 x86_64 给模拟器，正式包只会用到 arm64。 */
fun librcloneTargetOf(abi: String): Pair<String, String> = when (abi) {
    "arm64-v8a" -> "arm64" to "aarch64-linux-android31-clang"
    "x86_64" -> "amd64" to "x86_64-linux-android31-clang"
    else -> error("librclone 不支持的 ABI：$abi（rustAbis 只支持 arm64-v8a / x86_64）")
}

// jniLibs 被 .gitignore 忽略，首次克隆后必须能自动重建，所以挂到 preBuild。
// ABI 列表直接复用 rustAbis：debug 默认 arm64 + x86_64 两个，打正式包时用
// 每个 ABI 一个 task，inputs/outputs 独立，改一个 ABI 不会触发另一个重编。
val librcloneTasks = rustAbis.map { abi ->
    val (goArch, clangPrefix) = librcloneTargetOf(abi)
    val out = layout.projectDirectory.file("src/main/jniLibs/$abi/librclone.so")
    val taskName = "buildLibrclone_${abi.replace('-', '_')}"
    val clang = ndkHome?.let { ndk ->
        File(
            ndk,
            "toolchains/llvm/prebuilt/$librcloneHostTag/bin/$clangPrefix$librcloneClangExt"
        ).takeIf { it.exists() }?.absolutePath
    }
    if (clang == null) {
        logger.warn("找不到 NDK 的 $clangPrefix，$taskName 会失败；请检查 ANDROID_NDK_HOME / local.properties")
    }

    tasks.register<Exec>(taskName) {
        group = "build"
        description = "编译 $abi 的 librclone.so（c-shared，webdav/sftp/smb + serve restic RC）"

        workingDir = librcloneSrcDir.asFile
        inputs.file(librcloneSrcDir.file("main.go"))
        inputs.file(librcloneSrcDir.file("go.mod"))
        inputs.file(librcloneSrcDir.file("go.sum"))
        outputs.file(out)
        dependsOn(prepareRcloneSrc)

        environment("GOTOOLCHAIN", "auto")
        environment(
            "GOPROXY",
            System.getenv("GOPROXY").takeUnless { it.isNullOrBlank() } ?: "https://goproxy.cn,direct"
        )
        environment("GOOS", "android")
        environment("GOARCH", goArch)
        environment("CGO_ENABLED", "1")
        environment("GOFLAGS", "-mod=mod")
        clang?.let { environment("CC", it) }

        // 不挂 doFirst/doLast 闭包：Gradle Kotlin DSL 的脚本对象引用会破坏 configuration cache。
        // 顺带生成的 librclone.h 由 packaging.excludes 挡在 APK 外。
        commandLine(
            goCmd, "build", "-buildmode=c-shared", "-trimpath",
            "-ldflags=-s -w -buildid=",
            // 替代 go.mod 把 rclone 指向 build 目录里的补丁副本
            "-modfile=${rcloneAltModFile.get().asFile.absolutePath}",
            "-o", out.asFile.absolutePath, "."
        )
    }
}

/** 聚合任务：保留原来的任务名，外部脚本 / 文档不用改。 */
val buildLibrclone = tasks.register("buildLibrclone") {
    group = "build"
    description = "编译 librclone.so（ABI：${rustAbis.joinToString()}）"
    dependsOn(librcloneTasks)
}

tasks.named("preBuild").configure {
    dependsOn(buildRust, buildLibrclone)
}