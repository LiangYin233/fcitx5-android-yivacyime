package org.fcitx.fcitx5.android.plugin.yivacy

import org.json.JSONObject

internal object YivacyDictCompiler {
    init {
        System.loadLibrary("yivacy_dict_jni")
    }

    fun exec(request: JSONObject): String? =
        nativeExec(request.toString().toByteArray(Charsets.UTF_8))?.toString(Charsets.UTF_8)

    fun execOk(request: JSONObject, failureMessage: String): JSONObject =
        requireOkJson(exec(request), failureMessage)

    @JvmStatic
    private external fun nativeExec(request: ByteArray): ByteArray?
}
