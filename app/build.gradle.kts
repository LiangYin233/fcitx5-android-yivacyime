import java.security.MessageDigest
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

android {
    namespace = "org.fcitx.fcitx5.android.plugin.yivacy"
    compileSdk = 36
    buildToolsVersion = "36.1.0"
    ndkVersion = providers.gradleProperty("yivacy.ndkVersion").orElse("27.0.12077973").get()

    defaultConfig {
        applicationId = "org.fcitx.fcitx5.android.plugin.yivacy"
        minSdk = if (enableReranker) 24 else 23
        targetSdk = 36
        versionCode = 22
        versionName = "0.10.0"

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
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation(platform("androidx.compose:compose-bom:2025.05.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.foundation:foundation")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    if (enableReranker) {
        implementation("com.microsoft.onnxruntime:onnxruntime-android:1.23.2")
    }
}

val assetsDir = layout.projectDirectory.dir("src/main/assets").asFile
val yivacyShareDir = File(assetsDir, "usr/share/fcitx5/yivacy")

val stageYivacyAssets by tasks.registering {
    group = "yivacy"
    description = "Stage optional reranker assets into plugin assets without built-in dictionary"
    doLast {
        yivacyShareDir.mkdirs()
        val staleDict = File(yivacyShareDir, "dictionary.bin")
        if (staleDict.exists()) {
            staleDict.delete()
            logger.lifecycle("Removed stale built-in dictionary: ${staleDict.absolutePath}")
        }

        val rerankerDestDir = File(yivacyShareDir, "reranker")
        if (enableReranker) {
            val rerankerSrcDir = rootProject.file("third_party/yivacy-ime/assets/reranker")
            val files = listOf("yivacyime_lm_v2.int8.onnx", "tokenizer.json", "reranker.json")
            rerankerDestDir.mkdirs()
            files.forEach { name ->
                val src = File(rerankerSrcDir, name)
                if (!src.isFile) {
                    throw GradleException("Missing reranker asset: ${src.absolutePath}")
                }
                src.copyTo(File(rerankerDestDir, name), overwrite = true)
            }
            logger.lifecycle("Staged ONNX reranker assets from ${rerankerSrcDir.absolutePath}")
        } else if (rerankerDestDir.exists()) {
            rerankerDestDir.deleteRecursively()
        }
    }
}

val generateDataDescriptor by tasks.registering {
    group = "yivacy"
    description = "Generate fcitx5-android assets/descriptor.json"
    dependsOn(stageYivacyAssets)
    doLast {
        val descriptorFile = File(assetsDir, "descriptor.json")
        val md = MessageDigest.getInstance("SHA-256")
        fun sha256Hex(bytes: ByteArray): String =
            md.digest(bytes).joinToString("") { "%02x".format(it) }

        val filesMap = sortedMapOf<String, String>()
        assetsDir.walkTopDown().forEach { f ->
            if (f == assetsDir || f == descriptorFile) return@forEach
            val rel = f.relativeTo(assetsDir).path.replace(File.separatorChar, '/')
            if (f.isDirectory) {
                filesMap[rel] = ""
            } else if (f.isFile) {
                filesMap[rel] = sha256Hex(f.readBytes())
                // Ensure all parent dirs are recorded with ""
                var p = File(rel).parentFile
                while (p != null) {
                    val pRel = p.path.replace(File.separatorChar, '/')
                    filesMap.putIfAbsent(pRel, "")
                    p = p.parentFile
                }
            }
        }
        val topHashInput = filesMap.entries.joinToString(", ") { it.key + it.value }
        val topHash = sha256Hex(topHashInput.toByteArray(Charsets.UTF_8))
        fun jsonStr(s: String): String =
            "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
        val filesJson = filesMap.entries.joinToString(",") { (k, v) ->
            "${jsonStr(k)}:${jsonStr(v)}"
        }
        val descriptorJson =
            """{"sha256":${jsonStr(topHash)},"files":{$filesJson},"symlinks":{}}"""
        descriptorFile.writeText(descriptorJson, Charsets.UTF_8)
        logger.lifecycle("Generated ${descriptorFile.absolutePath} with ${filesMap.size} entries")
    }
}

tasks.configureEach {
    if (name.startsWith("merge") && name.endsWith("Assets")) {
        dependsOn(generateDataDescriptor)
    }
}
