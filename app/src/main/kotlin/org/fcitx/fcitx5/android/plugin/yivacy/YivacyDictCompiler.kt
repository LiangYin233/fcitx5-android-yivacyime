package org.fcitx.fcitx5.android.plugin.yivacy

import java.io.File

internal object YivacyDictCompiler {
    init {
        System.loadLibrary("yivacy_dict_jni")
    }

    private fun ByteArray?.utf8(): String? = this?.toString(Charsets.UTF_8)

    fun compileDirectory(srcDir: String, outBin: String, outManifest: String): String? =
        nativeCompileDirectory(srcDir, outBin, outManifest)
            .utf8()

    fun validateBin(binFile: File): Long = nativeValidateBin(binFile.absolutePath)

    fun engineVersion(): String? = nativeEngineVersion().utf8()

    fun userDictionaryState(dbFile: File, query: UserDictionaryQuery): String? =
        nativeUserDictionaryState(
            dbFile.absolutePath,
            query.permanentPage.toLong(),
            query.frequencyPage.toLong(),
            query.overridePage.toLong(),
            USER_DICT_PAGE_SIZE,
            query.sort.wireId,
            query.search,
        ).utf8()

    fun userDictDeleteEntry(dbFile: File, layer: Int, code: String, text: String): String? =
        nativeUserDictDeleteEntry(dbFile.absolutePath, layer, code, text)
            .utf8()

    fun userDictClear(dbFile: File, scope: Int): String? =
        nativeUserDictClear(dbFile.absolutePath, scope).utf8()

    fun userDictImportYaml(dbFile: File, dictBinFile: File?, yamlFile: File): String? =
        nativeUserDictImportYaml(dbFile.absolutePath, dictBinFile?.absolutePath, yamlFile.absolutePath)
            .utf8()

    fun userDictExportYaml(dbFile: File, outYamlFile: File): String? =
        nativeUserDictExportYaml(dbFile.absolutePath, outYamlFile.absolutePath)
            .utf8()

    fun userDictExportJson(dbFile: File, outJsonFile: File): String? =
        nativeUserDictExportJson(dbFile.absolutePath, outJsonFile.absolutePath)
            .utf8()

    fun userDictMergeJson(dbFile: File, jsonFile: File): String? =
        nativeUserDictMergeJson(dbFile.absolutePath, jsonFile.absolutePath)
            .utf8()

    fun userOverrideClear(dbFile: File, code: String, text: String): String? =
        nativeUserOverrideClear(dbFile.absolutePath, code, text)
            .utf8()

    fun userOverrideClearAll(dbFile: File): String? =
        nativeUserOverrideClearAll(dbFile.absolutePath)
            .utf8()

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
    private external fun nativeUserDictionaryState(
        dbPath: String,
        permanentPage: Long,
        frequencyPage: Long,
        overridePage: Long,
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
    private external fun nativeUserOverrideClear(
        dbPath: String,
        code: String,
        text: String,
    ): ByteArray?

    @JvmStatic
    private external fun nativeUserOverrideClearAll(dbPath: String): ByteArray?
}
