package org.fcitx.fcitx5.android.plugin.yivacy

import java.io.File

internal object YivacyDictCompiler {
    init {
        System.loadLibrary("yivacy_dict_jni")
    }

    fun compileDirectory(srcDir: File, outBin: File, outManifest: File): String =
        nativeCompileDirectory(srcDir.absolutePath, outBin.absolutePath, outManifest.absolutePath)
            ?.toString(Charsets.UTF_8) ?: """{"ok":false,"error":"词库编译未返回结果"}"""

    fun validateBin(binFile: File): Long = nativeValidateBin(binFile.absolutePath)

    @JvmStatic
    private external fun nativeCompileDirectory(
        srcDir: String,
        outBinPath: String,
        outManifestPath: String,
    ): ByteArray?

    @JvmStatic
    private external fun nativeValidateBin(binPath: String): Long
}
