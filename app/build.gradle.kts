import groovy.json.JsonOutput
import java.security.MessageDigest
import javax.inject.Inject
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.FileSystemOperations
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import java.util.Properties
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

fun propBool(name: String, defaultValue: Boolean): Boolean =
    providers.gradleProperty(name).orNull?.toBoolean() ?: defaultValue

val abiList = providers.gradleProperty("yivacy.abis").orElse("arm64-v8a").get()
    .split(",").map { it.trim() }.filter { it.isNotEmpty() }
val enableReranker = propBool("yivacy.enableReranker", true)
val enableLearningStore = propBool("yivacy.enableLearningStore", true)

val fcitx5SrcDir = rootProject.file(".deps/fcitx5").absolutePath.replace('\\', '/')
val fcitx5PrebuiltDir = rootProject.file(".deps/prebuilt").absolutePath.replace('\\', '/')
val rustFfiRoot = rootProject.file("build/rust-ffi").absolutePath.replace('\\', '/')
val engineVersion: String = run {
    val gitResult = try {
        val process = ProcessBuilder("git", "log", "-1", "--format=%cs %h", "--abbrev=7")
            .directory(rootProject.file("yivacy-ime"))
            .redirectErrorStream(true)
            .start()
        val output = process.inputStream.bufferedReader().readText().trim()
        if (process.waitFor() == 0 && output.isNotEmpty()) output else null
    } catch (_: Exception) {
        null
    }
    val parts = gitResult?.split(" ")
    if (parts != null && parts.size == 2) {
        "${parts[0].replace('-', '.')}-${parts[1]}"
    } else {
        val cargoToml = rootProject.file("yivacy-ime/engine/Cargo.toml")
        var inWorkspacePkg = false
        var version: String? = null
        if (cargoToml.isFile) {
            for (line in cargoToml.readLines(Charsets.UTF_8)) {
                val trimmed = line.trim()
                if (trimmed.startsWith("[")) {
                    inWorkspacePkg = trimmed == "[workspace.package]"
                    continue
                }
                if (inWorkspacePkg && trimmed.startsWith("version")) {
                    val value = trimmed.substringAfter("=", "").trim().trim('"')
                    if (value.isNotEmpty()) {
                        version = value
                        break
                    }
                }
            }
        }
        version ?: "—"
    }
}

android {
    namespace = "org.fcitx.fcitx5.android.plugin.yivacy"
    compileSdk = 36
    buildToolsVersion = "36.1.0"
    ndkVersion = providers.gradleProperty("yivacy.ndkVersion").orElse("27.0.12077973").get()

    defaultConfig {
        applicationId = "org.fcitx.fcitx5.android.plugin.yivacy"
        minSdk = if (enableReranker) 24 else 23
        targetSdk = 36
        versionCode = 52
        versionName = "0.21.3"
        buildConfigField("String", "ENGINE_VERSION", "\"$engineVersion\"")

        @Suppress("UnstableApiUsage")
        externalNativeBuild {
            cmake {
                targets("yivacy", "yivacy_dict_jni")
                arguments(
                    "-DANDROID_STL=c++_shared",
                    "-DFCITX5_SRC_DIR=$fcitx5SrcDir",
                    "-DFCITX5_PREBUILT_DIR=$fcitx5PrebuiltDir",
                    "-DYIVACY_FFI_ROOT=$rustFfiRoot",
                    "-DYIVACY_ENABLE_RERANKER=${if (enableReranker) "ON" else "OFF"}",
                    "-DYIVACY_ENABLE_LEARNING_STORE=${if (enableLearningStore) "ON" else "OFF"}"
                )
            }
        }
    }

    externalNativeBuild {
        cmake {
            version = providers.gradleProperty("yivacy.cmakeVersion").orElse("3.31.6").get()
            path = file("../native/CMakeLists.txt")
        }
    }

    splits {
        abi {
            isEnable = true
            isUniversalApk = false
            reset()
            abiList.forEach { include(it) }
        }
    }

    buildFeatures {
        resValues = true
        buildConfig = true
        compose = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }

    signingConfigs {
        val signingProps = Properties().apply {
            val propsFile = rootProject.file("signing.properties")
            if (propsFile.isFile) {
                propsFile.inputStream().use { load(it) }
            }
        }
        val rawStorePath = System.getenv("KEYSTORE_PATH")
            ?: signingProps.getProperty("storeFile")
        val resolvedStoreFile = rawStorePath?.takeIf { it.isNotBlank() }?.let { path ->
            val candidate = File(path)
            if (candidate.isAbsolute) candidate else rootProject.file(path)
        }
        if (resolvedStoreFile != null && resolvedStoreFile.isFile) {
            create("release") {
                storeFile = resolvedStoreFile
                storePassword = System.getenv("KEYSTORE_PASSWORD")
                    ?: signingProps.getProperty("storePassword", "")
                keyAlias = System.getenv("KEY_ALIAS")
                    ?: signingProps.getProperty("keyAlias", "")
                keyPassword = System.getenv("KEY_PASSWORD")
                    ?: signingProps.getProperty("keyPassword", "")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfigs.findByName("release")?.let { signingConfig = it }
            resValue("string", "app_name", "@string/app_name_release")
            manifestPlaceholders["mainApplicationId"] = "org.fcitx.fcitx5.android"
            buildConfigField("String", "MAIN_APPLICATION_ID", "\"org.fcitx.fcitx5.android\"")
        }
        debug {
            applicationIdSuffix = ".debug"
            resValue("string", "app_name", "@string/app_name_debug")
            manifestPlaceholders["mainApplicationId"] = "org.fcitx.fcitx5.android.debug"
            buildConfigField("String", "MAIN_APPLICATION_ID", "\"org.fcitx.fcitx5.android.debug\"")
        }
    }

    // Package the filtered tree produced below, not historical in-place outputs.
    sourceSets.named("main") {
        assets.setSrcDirs(emptyList<String>())
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true
            excludes += setOf(
                "**/libc++_shared.so",
                "**/libFcitx5*"
            )
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_11)
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation(platform("androidx.compose:compose-bom:2025.05.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.compose.foundation:foundation")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    if (enableReranker) {
        implementation("com.microsoft.onnxruntime:onnxruntime-android:1.23.2")
    }
}

@CacheableTask
abstract class GenerateYivacyAssets @Inject constructor(
    private val fileSystem: FileSystemOperations,
) : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val staticAssets: ConfigurableFileCollection

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NAME_ONLY)
    abstract val rerankerAssets: ConfigurableFileCollection

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun generate() {
        val target = outputDir.get().asFile
        rerankerAssets.files.forEach { asset ->
            check(asset.isFile) { "Missing reranker asset: ${asset.absolutePath}" }
        }
        fileSystem.sync {
            into(target)
            includeEmptyDirs = false
            from(staticAssets)
            from(rerankerAssets) {
                into("usr/share/fcitx5/yivacy/reranker")
            }
        }

        val digest = MessageDigest.getInstance("SHA-256")
        fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }
        val entries = sortedMapOf<String, String>()
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        target.walkTopDown().filter { it != target }.forEach { file ->
            val name = file.relativeTo(target).invariantSeparatorsPath
            entries[name] = if (file.isDirectory) "" else {
                file.inputStream().use { input ->
                    while (true) {
                        val size = input.read(buffer)
                        if (size < 0) break
                        digest.update(buffer, 0, size)
                    }
                }
                hex(digest.digest())
            }
        }
        val topInput = entries.entries.joinToString(", ") { it.key + it.value }
        val descriptor = mapOf(
            "sha256" to hex(digest.digest(topInput.toByteArray(Charsets.UTF_8))),
            "files" to entries,
            "symlinks" to emptyMap<String, String>(),
        )
        File(target, "descriptor.json").writeText(JsonOutput.toJson(descriptor), Charsets.UTF_8)
    }
}

val generateYivacyAssets by tasks.registering(GenerateYivacyAssets::class) {
    group = "yivacy"
    description = "Generate the packaged Fcitx5 assets and their descriptor"
    staticAssets.from(fileTree("src/main/assets") {
        exclude(
            "descriptor.json",
            "usr/share/fcitx5/yivacy/dictionary.bin",
            "usr/share/fcitx5/yivacy/reranker/**",
        )
    })
    if (enableReranker) {
        val modelDir = rootProject.layout.projectDirectory.dir("yivacy-ime/assets/reranker")
        rerankerAssets.from(
            modelDir.file("yivacyime_lm_v6.int8.onnx"),
            modelDir.file("tokenizer.json"),
            modelDir.file("reranker.json"),
            modelDir.file("LICENSES"),
        )
    }
    outputDir.set(layout.buildDirectory.dir("generated/assets/generateYivacyAssets"))
}

androidComponents.onVariants { variant ->
    variant.sources.assets?.addGeneratedSourceDirectory(generateYivacyAssets, GenerateYivacyAssets::outputDir)
}
