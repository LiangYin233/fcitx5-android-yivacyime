#include <jni.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>

extern char *yivacy_compile_dictionary_dir(
    const char *src_dir,
    const char *out_bin_path,
    const char *out_manifest_path);

extern int32_t yivacy_validate_dictionary_bin(
    const char *bin_path,
    uint64_t *out_rows);

extern char *yivacy_dict_engine_version(void);
extern char *yivacy_user_dictionary_state(
    const char *db_path,
    uint64_t permanent_page,
    uint64_t frequency_page,
    uint64_t override_page,
    uint8_t page_size,
    uint32_t sort,
    const char *search);
extern char *yivacy_user_dict_delete_entry(
    const char *db_path,
    uint32_t layer,
    const char *code,
    const char *text);
extern char *yivacy_user_dict_clear(const char *db_path, uint32_t scope);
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

typedef char *(*one_str_fn)(const char *);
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

// Each UTF-16 code unit needs at most three bytes (a surrogate pair uses four).
// U+0000 cannot cross the NUL-terminated Rust ABI without truncation.
static int encode_utf16(const jchar *input, size_t len, char *output) {
    unsigned char *out = (unsigned char *)output;
    for (size_t i = 0; i < len; ++i) {
        uint32_t cp = input[i];
        if (cp == 0 || (cp >= 0xdc00 && cp <= 0xdfff)) {
            return 0;
        }
        if (cp >= 0xd800 && cp <= 0xdbff) {
            if (++i == len || input[i] < 0xdc00 || input[i] > 0xdfff) {
                return 0;
            }
            cp = 0x10000 + ((cp - 0xd800) << 10) + (input[i] - 0xdc00);
        }
        if (cp <= 0x7f) {
            *out++ = (unsigned char)cp;
            continue;
        }
        if (cp <= 0x7ff) {
            *out++ = (unsigned char)(0xc0 | (cp >> 6));
        } else if (cp <= 0xffff) {
            *out++ = (unsigned char)(0xe0 | (cp >> 12));
            *out++ = (unsigned char)(0x80 | ((cp >> 6) & 0x3f));
        } else {
            *out++ = (unsigned char)(0xf0 | (cp >> 18));
            *out++ = (unsigned char)(0x80 | ((cp >> 12) & 0x3f));
            *out++ = (unsigned char)(0x80 | ((cp >> 6) & 0x3f));
        }
        *out++ = (unsigned char)(0x80 | (cp & 0x3f));
    }
    *out = 0;
    return 1;
}

static void throw_java(JNIEnv *env, const char *className, const char *message) {
    jclass exceptionClass = (*env)->FindClass(env, className);
    if (exceptionClass) {
        (*env)->ThrowNew(env, exceptionClass, message);
        (*env)->DeleteLocalRef(env, exceptionClass);
    }
}

static char *copy_utf8(JNIEnv *env, jstring value) {
    const size_t len = (size_t)(*env)->GetStringLength(env, value);
    char *output = len <= (SIZE_MAX - 1) / 3 ? malloc(len * 3 + 1) : NULL;
    if (!output) {
        throw_java(env, "java/lang/OutOfMemoryError", "UTF-8 conversion allocation failed");
        return NULL;
    }

    const jchar *input = (*env)->GetStringChars(env, value, NULL);
    if (!input) {
        free(output);
        return NULL;
    }
    const int valid = encode_utf16(input, len, output);
    (*env)->ReleaseStringChars(env, value, input);
    if (!valid) {
        free(output);
        throw_java(env, "java/lang/IllegalArgumentException",
                   "Native string cannot contain U+0000 or unpaired UTF-16 surrogates");
        return NULL;
    }
    return output;
}

static jbyteArray call_one_str_json(JNIEnv *env, jstring arg, one_str_fn fn) {
    if (!arg) {
        return NULL;
    }
    char *value = copy_utf8(env, arg);
    char *outJson = value ? fn(value) : NULL;
    free(value);
    return own_json_to_jbyte_array(env, outJson);
}

static jbyteArray call_two_str_json(JNIEnv *env, jstring arg1, jstring arg2, two_str_fn fn) {
    if (!arg1 || !arg2) {
        return NULL;
    }
    char *c1 = copy_utf8(env, arg1);
    char *c2 = c1 ? copy_utf8(env, arg2) : NULL;
    char *outJson = c2 ? fn(c1, c2) : NULL;
    free(c1);
    free(c2);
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
    char *cSrc = copy_utf8(env, srcDir);
    char *cBin = cSrc ? copy_utf8(env, outBinPath) : NULL;
    char *cManifest = cBin ? copy_utf8(env, outManifestPath) : NULL;
    char *outJson = cManifest ? yivacy_compile_dictionary_dir(cSrc, cBin, cManifest) : NULL;
    free(cSrc);
    free(cBin);
    free(cManifest);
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
    char *cPath = copy_utf8(env, binPath);
    if (!cPath) {
        return (jlong)-1;
    }
    uint64_t rows = 0;
    int32_t rc = yivacy_validate_dictionary_bin(cPath, &rows);
    free(cPath);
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
Java_org_fcitx_fcitx5_android_plugin_yivacy_YivacyDictCompiler_nativeUserDictionaryState(
    JNIEnv *env,
    jclass clazz,
    jstring dbPath,
    jlong permanentPage,
    jlong frequencyPage,
    jlong overridePage,
    jint pageSize,
    jint sort,
    jstring search) {
    (void)clazz;
    if (!dbPath || !search || permanentPage < 0 || frequencyPage < 0 || overridePage < 0 ||
        pageSize < 1 || pageSize > 255 || sort < 0 || sort > 2) {
        return NULL;
    }
    char *cDb = copy_utf8(env, dbPath);
    char *cSearch = cDb ? copy_utf8(env, search) : NULL;
    char *outJson = cSearch
        ? yivacy_user_dictionary_state(
              cDb,
              (uint64_t)permanentPage,
              (uint64_t)frequencyPage,
              (uint64_t)overridePage,
              (uint8_t)pageSize,
              (uint32_t)sort,
              cSearch)
        : NULL;
    free(cSearch);
    free(cDb);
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
    char *cDb = copy_utf8(env, dbPath);
    char *cCode = cDb ? copy_utf8(env, code) : NULL;
    char *cText = cCode ? copy_utf8(env, text) : NULL;
    char *outJson = cText
        ? yivacy_user_dict_delete_entry(cDb, (uint32_t)layer, cCode, cText)
        : NULL;
    free(cDb);
    free(cCode);
    free(cText);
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
    char *cDb = copy_utf8(env, dbPath);
    char *outJson = cDb ? yivacy_user_dict_clear(cDb, (uint32_t)scope) : NULL;
    free(cDb);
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
    char *cDb = copy_utf8(env, dbPath);
    char *cDict = (cDb && dictBinPath) ? copy_utf8(env, dictBinPath) : NULL;
    char *cYaml = (cDb && (!dictBinPath || cDict)) ? copy_utf8(env, yamlPath) : NULL;
    char *outJson = cYaml ? yivacy_user_dict_import_yaml(cDb, cDict, cYaml) : NULL;
    free(cDb);
    free(cDict);
    free(cYaml);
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
    char *cDb = copy_utf8(env, dbPath);
    char *cCode = cDb ? copy_utf8(env, code) : NULL;
    char *cText = cCode ? copy_utf8(env, text) : NULL;
    char *outJson = cText ? yivacy_user_override_clear(cDb, cCode, cText) : NULL;
    free(cDb);
    free(cCode);
    free(cText);
    return own_json_to_jbyte_array(env, outJson);
}

JNIEXPORT jbyteArray JNICALL
Java_org_fcitx_fcitx5_android_plugin_yivacy_YivacyDictCompiler_nativeUserOverrideClearAll(
    JNIEnv *env,
    jclass clazz,
    jstring dbPath) {
    (void)clazz;
    return call_one_str_json(env, dbPath, yivacy_user_override_clear_all);
}
