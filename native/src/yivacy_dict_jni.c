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

extern void yivacy_dict_string_free(char *ptr);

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

    if (cSrc) {
        (*env)->ReleaseStringUTFChars(env, srcDir, cSrc);
    }
    if (cBin) {
        (*env)->ReleaseStringUTFChars(env, outBinPath, cBin);
    }
    if (cManifest) {
        (*env)->ReleaseStringUTFChars(env, outManifestPath, cManifest);
    }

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
