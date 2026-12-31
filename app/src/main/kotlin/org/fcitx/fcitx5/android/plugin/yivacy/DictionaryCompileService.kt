package org.fcitx.fcitx5.android.plugin.yivacy

import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.RemoteException
import android.util.Log
import kotlinx.coroutines.CompletableDeferred
import org.json.JSONObject
import java.io.File
import java.io.IOException

private const val COMPILE = 1
private const val RESULT = 2
private const val KEY_SOURCE = "source"
private const val KEY_IMAGE = "image"
private const val KEY_MANIFEST = "manifest"
private const val KEY_RESULT = "result"
private const val KEY_ERROR = "error"

internal class DictionaryCompileService : Service() {
    private val worker = HandlerThread("YivacyDictionaryCompiler")

    override fun onCreate() {
        super.onCreate()
        worker.start()
    }

    override fun onBind(intent: Intent): IBinder =
        Messenger(Handler(worker.looper, ::handleRequest)).binder

    override fun onDestroy() {
        worker.quitSafely()
        super.onDestroy()
    }

    private fun handleRequest(request: Message): Boolean {
        if (request.what != COMPILE) return false
        val payload = Bundle()
        try {
            val input = request.data
            val result = YivacyDictCompiler.exec(
                JSONObject()
                    .put("op", "compile_directory")
                    .put("src_dir", checkNotNull(input.getString(KEY_SOURCE)))
                    .put("out_bin", checkNotNull(input.getString(KEY_IMAGE)))
                    .put("out_manifest", checkNotNull(input.getString(KEY_MANIFEST))),
            ) ?: throw IOException("词库编译未返回结果")
            payload.putString(KEY_RESULT, result)
        } catch (error: Exception) {
            Log.e("YivacyPlugin", "词库编译失败", error)
            payload.putString(KEY_ERROR, error.message ?: "词库编译失败")
        }
        val response = Message.obtain(null, RESULT).apply { data = payload }
        try {
            request.replyTo.send(response)
        } catch (_: RemoteException) {
            // The app process that requested compilation has exited.
        }
        return true
    }
}

internal suspend fun compileDictionaryInService(
    context: Context,
    source: File,
    image: File,
    manifest: File,
): String {
    val result = CompletableDeferred<String>()
    val reply = Messenger(Handler(Looper.getMainLooper()) { message ->
        if (message.what != RESULT) return@Handler false
        val payload = message.data.getString(KEY_RESULT)
        if (payload != null) {
            result.complete(payload)
        } else {
            result.completeExceptionally(IOException(message.data.getString(KEY_ERROR)))
        }
        true
    })
    val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, service: IBinder) {
            if (result.isCompleted) return
            val request = Message.obtain(null, COMPILE).apply {
                replyTo = reply
                data = Bundle().apply {
                    putString(KEY_SOURCE, source.absolutePath)
                    putString(KEY_IMAGE, image.absolutePath)
                    putString(KEY_MANIFEST, manifest.absolutePath)
                }
            }
            try {
                Messenger(service).send(request)
            } catch (error: RemoteException) {
                result.completeExceptionally(IOException("无法向词库编译进程发送请求", error))
            }
        }

        override fun onServiceDisconnected(name: ComponentName) {
            result.completeExceptionally(IOException("词库编译进程意外退出，可能是设备内存不足。"))
        }

        override fun onBindingDied(name: ComponentName) = onServiceDisconnected(name)

        override fun onNullBinding(name: ComponentName) {
            result.completeExceptionally(IOException("无法连接到词库编译进程"))
        }
    }
    val intent = Intent(context, DictionaryCompileService::class.java)
    try {
        if (!context.bindService(intent, connection, Context.BIND_AUTO_CREATE)) {
            throw IOException("无法启动词库编译进程")
        }
        return result.await()
    } finally {
        context.unbindService(connection)
    }
}
