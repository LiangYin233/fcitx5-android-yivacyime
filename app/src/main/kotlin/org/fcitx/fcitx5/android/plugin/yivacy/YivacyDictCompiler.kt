package org.fcitx.fcitx5.android.plugin.yivacy

import java.io.File

internal object YivacyDictCompiler {
    init {
        System.loadLibrary("yivacy_dict_jni")
    }

    private fun ByteArray?.utf8OrError(fallbackError: String): String =
        this?.toString(Charsets.UTF_8) ?: """{"ok":false,"error":"$fallbackError"}"""

    fun compileDirectory(srcDir: File, outBin: File, outManifest: File): String =
        nativeCompileDirectory(srcDir.absolutePath, outBin.absolutePath, outManifest.absolutePath)
            .utf8OrError("词库编译未返回结果")

    fun validateBin(binFile: File): Long = nativeValidateBin(binFile.absolutePath)

    fun engineVersion(): String = nativeEngineVersion().utf8OrError("读取引擎版本未返回结果")

    fun userDictCounts(dbFile: File): String =
        nativeUserDictCounts(dbFile.absolutePath).utf8OrError("读取用户词典计数未返回结果")

    fun userDictPage(
        dbFile: File,
        layer: Int,
        offset: Long,
        pageSize: Int,
        sort: Int,
        search: String,
    ): String =
        nativeUserDictPage(dbFile.absolutePath, layer, offset, pageSize, sort, search)
            .utf8OrError("读取用户词典分页未返回结果")

    fun userDictDeleteEntry(dbFile: File, layer: Int, code: String, text: String): String =
        nativeUserDictDeleteEntry(dbFile.absolutePath, layer, code, text)
            .utf8OrError("删除用户词条未返回结果")

    fun userDictClear(dbFile: File, scope: Int): String =
        nativeUserDictClear(dbFile.absolutePath, scope).utf8OrError("清空用户词典未返回结果")

    fun userDictImportYaml(dbFile: File, dictBinFile: File?, yamlFile: File): String =
        nativeUserDictImportYaml(dbFile.absolutePath, dictBinFile?.absolutePath, yamlFile.absolutePath)
            .utf8OrError("导入用户词典未返回结果")

    fun userDictExportYaml(dbFile: File, outYamlFile: File): String =
        nativeUserDictExportYaml(dbFile.absolutePath, outYamlFile.absolutePath)
            .utf8OrError("导出用户词典未返回结果")

    fun userDictExportJson(dbFile: File, outJsonFile: File): String =
        nativeUserDictExportJson(dbFile.absolutePath, outJsonFile.absolutePath)
            .utf8OrError("导出用户数据备份未返回结果")

    fun userDictMergeJson(dbFile: File, jsonFile: File): String =
        nativeUserDictMergeJson(dbFile.absolutePath, jsonFile.absolutePath)
            .utf8OrError("导入用户数据备份未返回结果")

    fun userOverridePage(dbFile: File, offset: Long, pageSize: Int): String =
        nativeUserOverridePage(dbFile.absolutePath, offset, pageSize)
            .utf8OrError("读取候选屏蔽与置顶未返回结果")

    fun userOverrideClear(dbFile: File, code: String, text: String): String =
        nativeUserOverrideClear(dbFile.absolutePath, code, text)
            .utf8OrError("删除候选屏蔽与置顶未返回结果")

    fun userOverrideClearAll(dbFile: File): String =
        nativeUserOverrideClearAll(dbFile.absolutePath)
            .utf8OrError("清空候选屏蔽与置顶未返回结果")

    @JvmStatic
    private external fun nativeCompileDirectory(
        srcDir: String,
        outBinPath: String,
        outManifestPath: String,
    ): ByteArray?

    @JvmStatic
    private external fun nativeValidateBin(binPath: String): Long

    @JvmStatic
    private external fun nativeEngineVersion(): ByteArray?

    @JvmStatic
    private external fun nativeUserDictCounts(dbPath: String): ByteArray?

    @JvmStatic
    private external fun nativeUserDictPage(
        dbPath: String,
        layer: Int,
        offset: Long,
        pageSize: Int,
        sort: Int,
        search: String,
    ): ByteArray?

    @JvmStatic
    private external fun nativeUserDictDeleteEntry(
        dbPath: String,
        layer: Int,
        code: String,
        text: String,
    ): ByteArray?

    @JvmStatic
    private external fun nativeUserDictClear(dbPath: String, scope: Int): ByteArray?

    @JvmStatic
    private external fun nativeUserDictImportYaml(
        dbPath: String,
        dictBinPath: String?,
        yamlPath: String,
    ): ByteArray?

    @JvmStatic
    private external fun nativeUserDictExportYaml(dbPath: String, outYamlPath: String): ByteArray?

    @JvmStatic
    private external fun nativeUserDictExportJson(dbPath: String, outJsonPath: String): ByteArray?

    @JvmStatic
    private external fun nativeUserDictMergeJson(dbPath: String, jsonPath: String): ByteArray?

    @JvmStatic
    private external fun nativeUserOverridePage(
        dbPath: String,
        offset: Long,
        pageSize: Int,
    ): ByteArray?

    @JvmStatic
    private external fun nativeUserOverrideClear(
        dbPath: String,
        code: String,
        text: String,
    ): ByteArray?

    @JvmStatic
    private external fun nativeUserOverrideClearAll(dbPath: String): ByteArray?
}
