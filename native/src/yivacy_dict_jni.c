#include <jni.h>
#include <stdint.h>
#include <string.h>

extern char *yivacy_compile_dictionary_dir(
    const char *src_dir,
    const char *out_bin_path,
    const char *out_manifest_path);

extern int32_t yivacy_validate_dictionary_bin(
    const char *bin_path,
    uint64_t *out_rows);

extern char *yivacy_dict_engine_version(void);
extern char *yivacy_user_dict_counts(const char *db_path);
extern char *yivacy_user_dict_page(
    const char *db_path,
    uint32_t layer,
    uint64_t offset,
    uint8_t page_size,
    uint32_t sort,
    const char *search);
extern char *yivacy_user_dict_delete_entry(
    const char *db_path,
    uint32_t layer,
    const char *code,
    const char *text);
extern char *yivacy_user_dict_clear(const char *db_path, uint32_t scope);
extern char *yivacy_user_override_page(
    const char *db_path,
    uint64_t offset,
    uint8_t page_size);
extern char *yivacy_user_override_clear(
    const char *db_path,
    const char *code,
    const char *text);
extern char *yivacy_user_override_clear_all(const char *db_path);
extern char *yivacy_user_dict_import_yaml(
    const char *db_path,
    const char *dict_bin_path,
    const char *yaml_path);
extern char *yivacy_user_dict_export_yaml(const char *db_path, const char *out_yaml_path);
extern char *yivacy_user_dict_export_json(const char *db_path, const char *out_json_path);
extern char *yivacy_user_dict_merge_json(const char *db_path, const char *json_path);

extern void yivacy_dict_string_free(char *ptr);

typedef char *(*two_str_fn)(const char *, const char *);

static jbyteArray own_json_to_jbyte_array(JNIEnv *env, char *outJson) {
    if (!outJson) {
        return NULL;
    }
    jsize len = (jsize)strlen(outJson);
    jbyteArray result = (*env)->NewByteArray(env, len);
    if (result) {
        (*env)->SetByteArrayRegion(env, result, 0, len, (const jbyte *)outJson);
    }
    yivacy_dict_string_free(outJson);
    return result;
}

static jbyteArray call_two_str_json(JNIEnv *env, jstring arg1, jstring arg2, two_str_fn fn) {
    if (!arg1 || !arg2) {
        return NULL;
    }
    const char *c1 = (*env)->GetStringUTFChars(env, arg1, NULL);
    const char *c2 = c1 ? (*env)->GetStringUTFChars(env, arg2, NULL) : NULL;
    char *outJson = c2 ? fn(c1, c2) : NULL;
    if (c1) (*env)->ReleaseStringUTFChars(env, arg1, c1);
    if (c2) (*env)->ReleaseStringUTFChars(env, arg2, c2);
    return own_json_to_jbyte_array(env, outJson);
}

JNIEXPORT jbyteArray JNICALL
Java_org_fcitx_fcitx5_android_plugin_yivacy_YivacyDictCompiler_nativeCompileDirectory(
    JNIEnv *env,
    jclass clazz,
    jstring srcDir,
    jstring outBinPath,
    jstring outManifestPath) {
    (void)clazz;
    if (!srcDir || !outBinPath || !outManifestPath) {
        return NULL;
    }
    const char *cSrc = (*env)->GetStringUTFChars(env, srcDir, NULL);
    const char *cBin = cSrc ? (*env)->GetStringUTFChars(env, outBinPath, NULL) : NULL;
    const char *cManifest = cBin ? (*env)->GetStringUTFChars(env, outManifestPath, NULL) : NULL;
    char *outJson = cManifest ? yivacy_compile_dictionary_dir(cSrc, cBin, cManifest) : NULL;
    if (cSrc) (*env)->ReleaseStringUTFChars(env, srcDir, cSrc);
    if (cBin) (*env)->ReleaseStringUTFChars(env, outBinPath, cBin);
    if (cManifest) (*env)->ReleaseStringUTFChars(env, outManifestPath, cManifest);
    return own_json_to_jbyte_array(env, outJson);
}

JNIEXPORT jlong JNICALL
Java_org_fcitx_fcitx5_android_plugin_yivacy_YivacyDictCompiler_nativeValidateBin(
    JNIEnv *env,
    jclass clazz,
    jstring binPath) {
    (void)clazz;
    if (!binPath) {
        return (jlong)-1;
    }
    const char *cPath = (*env)->GetStringUTFChars(env, binPath, NULL);
    if (!cPath) {
        return (jlong)-1;
    }
    uint64_t rows = 0;
    int32_t rc = yivacy_validate_dictionary_bin(cPath, &rows);
    (*env)->ReleaseStringUTFChars(env, binPath, cPath);
    return rc == 0 ? (jlong)rows : (jlong)-1;
}

JNIEXPORT jbyteArray JNICALL
Java_org_fcitx_fcitx5_android_plugin_yivacy_YivacyDictCompiler_nativeEngineVersion(
    JNIEnv *env,
    jclass clazz) {
    (void)clazz;
    return own_json_to_jbyte_array(env, yivacy_dict_engine_version());
}

JNIEXPORT jbyteArray JNICALL
Java_org_fcitx_fcitx5_android_plugin_yivacy_YivacyDictCompiler_nativeUserDictCounts(
    JNIEnv *env,
    jclass clazz,
    jstring dbPath) {
    (void)clazz;
    if (!dbPath) {
        return NULL;
    }
    const char *cDb = (*env)->GetStringUTFChars(env, dbPath, NULL);
    char *outJson = cDb ? yivacy_user_dict_counts(cDb) : NULL;
    if (cDb) (*env)->ReleaseStringUTFChars(env, dbPath, cDb);
    return own_json_to_jbyte_array(env, outJson);
}

JNIEXPORT jbyteArray JNICALL
Java_org_fcitx_fcitx5_android_plugin_yivacy_YivacyDictCompiler_nativeUserDictPage(
    JNIEnv *env,
    jclass clazz,
    jstring dbPath,
    jint layer,
    jlong offset,
    jint pageSize,
    jint sort,
    jstring search) {
    (void)clazz;
    if (!dbPath || layer < 0 || offset < 0 || pageSize < 0 || pageSize > 255 ||
        sort < 0 || sort > 2) {
        return NULL;
    }
    const char *cDb = (*env)->GetStringUTFChars(env, dbPath, NULL);
    const char *cSearch = (cDb && search) ? (*env)->GetStringUTFChars(env, search, NULL) : NULL;
    char *outJson = (cDb && (!search || cSearch))
        ? yivacy_user_dict_page(
              cDb,
              (uint32_t)layer,
              (uint64_t)offset,
              (uint8_t)pageSize,
              (uint32_t)sort,
              cSearch)
        : NULL;
    if (cSearch) (*env)->ReleaseStringUTFChars(env, search, cSearch);
    if (cDb) (*env)->ReleaseStringUTFChars(env, dbPath, cDb);
    return own_json_to_jbyte_array(env, outJson);
}

JNIEXPORT jbyteArray JNICALL
Java_org_fcitx_fcitx5_android_plugin_yivacy_YivacyDictCompiler_nativeUserDictDeleteEntry(
    JNIEnv *env,
    jclass clazz,
    jstring dbPath,
    jint layer,
    jstring code,
    jstring text) {
    (void)clazz;
    if (!dbPath || layer < 0 || !code || !text) {
        return NULL;
    }
    const char *cDb = (*env)->GetStringUTFChars(env, dbPath, NULL);
    const char *cCode = cDb ? (*env)->GetStringUTFChars(env, code, NULL) : NULL;
    const char *cText = cCode ? (*env)->GetStringUTFChars(env, text, NULL) : NULL;
    char *outJson = cText
        ? yivacy_user_dict_delete_entry(cDb, (uint32_t)layer, cCode, cText)
        : NULL;
    if (cDb) (*env)->ReleaseStringUTFChars(env, dbPath, cDb);
    if (cCode) (*env)->ReleaseStringUTFChars(env, code, cCode);
    if (cText) (*env)->ReleaseStringUTFChars(env, text, cText);
    return own_json_to_jbyte_array(env, outJson);
}

JNIEXPORT jbyteArray JNICALL
Java_org_fcitx_fcitx5_android_plugin_yivacy_YivacyDictCompiler_nativeUserDictClear(
    JNIEnv *env,
    jclass clazz,
    jstring dbPath,
    jint scope) {
    (void)clazz;
    if (!dbPath || scope < 0) {
        return NULL;
    }
    const char *cDb = (*env)->GetStringUTFChars(env, dbPath, NULL);
    char *outJson = cDb ? yivacy_user_dict_clear(cDb, (uint32_t)scope) : NULL;
    if (cDb) (*env)->ReleaseStringUTFChars(env, dbPath, cDb);
    return own_json_to_jbyte_array(env, outJson);
}

JNIEXPORT jbyteArray JNICALL
Java_org_fcitx_fcitx5_android_plugin_yivacy_YivacyDictCompiler_nativeUserDictImportYaml(
    JNIEnv *env,
    jclass clazz,
    jstring dbPath,
    jstring dictBinPath,
    jstring yamlPath) {
    (void)clazz;
    if (!dbPath || !yamlPath) {
        return NULL;
    }
    const char *cDb = (*env)->GetStringUTFChars(env, dbPath, NULL);
    const char *cDict = (cDb && dictBinPath) ? (*env)->GetStringUTFChars(env, dictBinPath, NULL) : NULL;
    const char *cYaml = cDb ? (*env)->GetStringUTFChars(env, yamlPath, NULL) : NULL;
    char *outJson = cYaml ? yivacy_user_dict_import_yaml(cDb, cDict, cYaml) : NULL;
    if (cDb) (*env)->ReleaseStringUTFChars(env, dbPath, cDb);
    if (cDict && dictBinPath) (*env)->ReleaseStringUTFChars(env, dictBinPath, cDict);
    if (cYaml) (*env)->ReleaseStringUTFChars(env, yamlPath, cYaml);
    return own_json_to_jbyte_array(env, outJson);
}

JNIEXPORT jbyteArray JNICALL
Java_org_fcitx_fcitx5_android_plugin_yivacy_YivacyDictCompiler_nativeUserDictExportYaml(
    JNIEnv *env,
    jclass clazz,
    jstring dbPath,
    jstring outYamlPath) {
    (void)clazz;
    return call_two_str_json(env, dbPath, outYamlPath, yivacy_user_dict_export_yaml);
}

JNIEXPORT jbyteArray JNICALL
Java_org_fcitx_fcitx5_android_plugin_yivacy_YivacyDictCompiler_nativeUserDictExportJson(
    JNIEnv *env,
    jclass clazz,
    jstring dbPath,
    jstring outJsonPath) {
    (void)clazz;
    return call_two_str_json(env, dbPath, outJsonPath, yivacy_user_dict_export_json);
}

JNIEXPORT jbyteArray JNICALL
Java_org_fcitx_fcitx5_android_plugin_yivacy_YivacyDictCompiler_nativeUserDictMergeJson(
    JNIEnv *env,
    jclass clazz,
    jstring dbPath,
    jstring jsonPath) {
    (void)clazz;
    return call_two_str_json(env, dbPath, jsonPath, yivacy_user_dict_merge_json);
}

JNIEXPORT jbyteArray JNICALL
Java_org_fcitx_fcitx5_android_plugin_yivacy_YivacyDictCompiler_nativeUserOverridePage(
    JNIEnv *env,
    jclass clazz,
    jstring dbPath,
    jlong offset,
    jint pageSize) {
    (void)clazz;
    if (!dbPath || offset < 0 || pageSize < 0 || pageSize > 255) {
        return NULL;
    }
    const char *cDb = (*env)->GetStringUTFChars(env, dbPath, NULL);
    char *outJson = cDb
        ? yivacy_user_override_page(cDb, (uint64_t)offset, (uint8_t)pageSize)
        : NULL;
    if (cDb) (*env)->ReleaseStringUTFChars(env, dbPath, cDb);
    return own_json_to_jbyte_array(env, outJson);
}

JNIEXPORT jbyteArray JNICALL
Java_org_fcitx_fcitx5_android_plugin_yivacy_YivacyDictCompiler_nativeUserOverrideClear(
    JNIEnv *env,
    jclass clazz,
    jstring dbPath,
    jstring code,
    jstring text) {
    (void)clazz;
    if (!dbPath || !code || !text) {
        return NULL;
    }
    const char *cDb = (*env)->GetStringUTFChars(env, dbPath, NULL);
    const char *cCode = cDb ? (*env)->GetStringUTFChars(env, code, NULL) : NULL;
    const char *cText = cCode ? (*env)->GetStringUTFChars(env, text, NULL) : NULL;
    char *outJson = cText ? yivacy_user_override_clear(cDb, cCode, cText) : NULL;
    if (cDb) (*env)->ReleaseStringUTFChars(env, dbPath, cDb);
    if (cCode) (*env)->ReleaseStringUTFChars(env, code, cCode);
    if (cText) (*env)->ReleaseStringUTFChars(env, text, cText);
    return own_json_to_jbyte_array(env, outJson);
}

JNIEXPORT jbyteArray JNICALL
Java_org_fcitx_fcitx5_android_plugin_yivacy_YivacyDictCompiler_nativeUserOverrideClearAll(
    JNIEnv *env,
    jclass clazz,
    jstring dbPath) {
    (void)clazz;
    if (!dbPath) {
        return NULL;
    }
    const char *cDb = (*env)->GetStringUTFChars(env, dbPath, NULL);
    char *outJson = cDb ? yivacy_user_override_clear_all(cDb) : NULL;
    if (cDb) (*env)->ReleaseStringUTFChars(env, dbPath, cDb);
    return own_json_to_jbyte_array(env, outJson);
}
