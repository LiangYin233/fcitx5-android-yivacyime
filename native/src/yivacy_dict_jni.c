#include <jni.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>

extern int32_t yivacy_compile_dictionary_dir(
    const char *src_dir,
    const char *out_bin_path,
    const char *out_manifest_path,
    char **out_json);

extern int32_t yivacy_validate_dictionary_bin(
    const char *bin_path,
    uint64_t *out_rows);

extern void yivacy_dict_string_free(char *ptr);

static jbyteArray bytesFromCString(JNIEnv *env, const char *utf8) {
    if (!utf8) {
        return NULL;
    }
    jsize len = (jsize)strlen(utf8);
    jbyteArray arr = (*env)->NewByteArray(env, len);
    if (arr && len > 0) {
        (*env)->SetByteArrayRegion(env, arr, 0, len, (const jbyte *)utf8);
    }
    return arr;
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
        return bytesFromCString(
            env, "{\"ok\":false,\"error\":\"JNI 参数为空\"}");
    }

    const char *cSrc = (*env)->GetStringUTFChars(env, srcDir, NULL);
    const char *cBin = (*env)->GetStringUTFChars(env, outBinPath, NULL);
    const char *cManifest = (*env)->GetStringUTFChars(env, outManifestPath, NULL);

    char *outJson = NULL;
    if (cSrc && cBin && cManifest) {
        yivacy_compile_dictionary_dir(cSrc, cBin, cManifest, &outJson);
    }

    if (cSrc) {
        (*env)->ReleaseStringUTFChars(env, srcDir, cSrc);
    }
    if (cBin) {
        (*env)->ReleaseStringUTFChars(env, outBinPath, cBin);
    }
    if (cManifest) {
        (*env)->ReleaseStringUTFChars(env, outManifestPath, cManifest);
    }

    jbyteArray result;
    if (outJson) {
        result = bytesFromCString(env, outJson);
        yivacy_dict_string_free(outJson);
    } else {
        result = bytesFromCString(
            env, "{\"ok\":false,\"error\":\"词库编译未返回结果\"}");
    }
    return result;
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

    if (rc != 0) {
        return (jlong)-1;
    }
    return (jlong)rows;
}
