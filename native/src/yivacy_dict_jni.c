#include <jni.h>
#include <stddef.h>
#include <stdint.h>
#include <string.h>

extern char *yivacy_dict_exec(const uint8_t *req, size_t req_len);
extern void yivacy_dict_string_free(char *ptr);

JNIEXPORT jbyteArray JNICALL
Java_org_fcitx_fcitx5_android_plugin_yivacy_YivacyDictCompiler_nativeExec(
    JNIEnv *env,
    jclass clazz,
    jbyteArray request) {
    (void)clazz;
    if (!request) {
        return NULL;
    }
    jsize reqLen = (*env)->GetArrayLength(env, request);
    jbyte *reqBytes = (*env)->GetByteArrayElements(env, request, NULL);
    if (!reqBytes) {
        return NULL;
    }
    char *outJson = yivacy_dict_exec((const uint8_t *)reqBytes, (size_t)reqLen);
    (*env)->ReleaseByteArrayElements(env, request, reqBytes, JNI_ABORT);
    if (!outJson) {
        return NULL;
    }
    jsize outLen = (jsize)strlen(outJson);
    jbyteArray result = (*env)->NewByteArray(env, outLen);
    if (result) {
        (*env)->SetByteArrayRegion(env, result, 0, outLen, (const jbyte *)outJson);
    }
    yivacy_dict_string_free(outJson);
    return result;
}
