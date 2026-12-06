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
import java.io.File
import java.io.IOException

private const val COMPILE = 1
private const val RESULT = 2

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
        val response = Message.obtain(null, RESULT).apply {
            data = try {
                Bundle().apply {
                    putString(
                        "result",
                        YivacyDictCompiler.compileDirectory(
                            File(checkNotNull(request.data.getString("source"))),
                            File(checkNotNull(request.data.getString("image"))),
                            File(checkNotNull(request.data.getString("manifest"))),
                        ),
                    )
                }
            } catch (error: Exception) {
                Log.e("YivacyPlugin", "词库编译失败", error)
                Bundle().apply { putString("error", error.message ?: "词库编译失败") }
            }
        }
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
        val payload = message.data.getString("result")
        if (payload != null) {
            result.complete(payload)
        } else {
            result.completeExceptionally(IOException(message.data.getString("error")))
        }
        true
    })
    val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, service: IBinder) {
            if (result.isCompleted) return
            val request = Message.obtain(null, COMPILE).apply {
                replyTo = reply
                data = Bundle().apply {
                    putString("source", source.absolutePath)
                    putString("image", image.absolutePath)
                    putString("manifest", manifest.absolutePath)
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
