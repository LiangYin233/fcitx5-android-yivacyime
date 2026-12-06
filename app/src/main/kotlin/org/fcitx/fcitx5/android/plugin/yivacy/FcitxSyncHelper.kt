package org.fcitx.fcitx5.android.plugin.yivacy

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import java.io.File
import java.io.IOException

internal const val PREFS_NAME = "yivacy_plugin_prefs"
internal const val IO_BUFFER_SIZE = 64 * 1024

internal object FcitxSyncHelper {
    private const val KEY_TREE_URI = "fcitx_tree_uri"
    private const val ACCESS_FLAGS =
        Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION

    private fun getSavedTreeUri(context: Context): Uri? =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_TREE_URI, null)?.takeIf(String::isNotEmpty)?.let(Uri::parse)

    fun getAuthorizedTreeUri(context: Context): Uri? {
        val treeUri = getSavedTreeUri(context) ?: return null
        if (!isFcitxTree(context, treeUri)) return null
        val resolver = context.contentResolver
        val granted = resolver.persistedUriPermissions.any {
            it.uri == treeUri && it.isReadPermission && it.isWritePermission
        }
        return treeUri.takeIf { granted && existsDocument(resolver, it) }
    }

    fun isFcitxTree(context: Context, uri: Uri): Boolean {
        val authority = uri.authority ?: return false
        return context.packageManager.resolveContentProvider(authority, 0)?.packageName ==
            BuildConfig.MAIN_APPLICATION_ID
    }

    fun discoverFcitxDocumentsAuthority(context: Context): String? =
        try {
            val query = Intent(DocumentsContract.PROVIDER_INTERFACE).setPackage(BuildConfig.MAIN_APPLICATION_ID)
            context.packageManager.queryIntentContentProviders(query, 0)
                .firstNotNullOfOrNull { it.providerInfo?.authority?.takeIf(String::isNotEmpty) }
        } catch (_: Exception) {
            null
        }

    fun buildTreePickerIntent(context: Context): Intent {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
            .addFlags(ACCESS_FLAGS or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or
                Intent.FLAG_GRANT_PREFIX_URI_PERMISSION)
            .putExtra("android.provider.extra.SHOW_ADVANCED", true)

        val authority = discoverFcitxDocumentsAuthority(context)
        if (authority != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            intent.putExtra(DocumentsContract.EXTRA_INITIAL_URI, DocumentsContract.buildRootUri(authority, "files"))
        }

        val documentsUi = listOf("com.google.android.documentsui", "com.android.documentsui")
            .firstOrNull { context.packageManager.resolveActivity(Intent(intent).setPackage(it), 0) != null }
        return intent.setPackage(documentsUi)
    }

    fun takePersistablePermission(context: Context, uri: Uri) {
        try {
            context.contentResolver.takePersistableUriPermission(uri, ACCESS_FLAGS)
        } catch (error: SecurityException) {
            throw IOException("系统拒绝保存持久目录权限：${error.message}", error)
        }
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_TREE_URI, uri.toString()).apply()
    }

    fun syncFileToFcitx(
        context: Context,
        treeUri: Uri,
        localFile: File,
        remoteName: String = localFile.name,
    ) {
        if (!localFile.isFile) throw IOException("本地文件不存在：${localFile.name}")
        val resolver = context.contentResolver
        val yivacyDir = resolveYivacyDataDir(resolver, treeUri, createIfMissing = true)
            ?: throw IOException("无法在已授权目录中创建 data/yivacy 目录")
        val existing = findChildDocument(resolver, treeUri, yivacyDir, remoteName)
        val target = existing?.takeUnless { deleteDocument(resolver, it) }
            ?: DocumentsContract.createDocument(resolver, yivacyDir, "application/octet-stream", remoteName)
            ?: throw IOException("无法创建目标文件：$remoteName")

        localFile.inputStream().use { input ->
            val output = resolver.openOutputStream(target, "wt")
                ?: throw IOException("无法打开目标输出流：$remoteName")
            output.use { input.copyTo(it, IO_BUFFER_SIZE) }
        }
    }

    fun existsFileInFcitx(context: Context, treeUri: Uri, remoteName: String): Boolean {
        val resolver = context.contentResolver
        val directory = resolveYivacyDataDir(resolver, treeUri, createIfMissing = false) ?: return false
        return findChildDocument(resolver, treeUri, directory, remoteName) != null
    }

    fun copyFileFromFcitx(
        context: Context,
        treeUri: Uri,
        remoteName: String,
        destination: File,
    ): Boolean {
        val resolver = context.contentResolver
        val directory = resolveYivacyDataDir(resolver, treeUri, createIfMissing = false) ?: return false
        val target = findChildDocument(resolver, treeUri, directory, remoteName) ?: return false
        val parent = checkNotNull(destination.parentFile)
        parent.mkdirs()
        val temp = File(parent, ".${destination.name}.pull.tmp")
        try {
            val input = resolver.openInputStream(target)
                ?: throw IOException("无法读取 Fcitx5 中的文件：$remoteName")
            input.use { src ->
                temp.outputStream().use { dst -> src.copyTo(dst, IO_BUFFER_SIZE) }
            }
            android.system.Os.rename(temp.absolutePath, destination.absolutePath)
            return true
        } finally {
            temp.delete()
        }
    }

    fun deleteFileInFcitx(context: Context, treeUri: Uri, remoteName: String) {
        val resolver = context.contentResolver
        val directory = resolveYivacyDataDir(resolver, treeUri, createIfMissing = false) ?: return
        val target = findChildDocument(resolver, treeUri, directory, remoteName) ?: return
        if (!DocumentsContract.deleteDocument(resolver, target)) {
            throw IOException("无法删除 Fcitx5 中的文件：$remoteName")
        }
    }

    private fun deleteDocument(resolver: ContentResolver, uri: Uri): Boolean =
        try {
            DocumentsContract.deleteDocument(resolver, uri)
        } catch (_: Exception) {
            false
        }

    private fun existsDocument(resolver: ContentResolver, treeUri: Uri): Boolean =
        try {
            val doc = DocumentsContract.buildDocumentUriUsingTree(treeUri, DocumentsContract.getTreeDocumentId(treeUri))
            resolver.query(doc, arrayOf(Document.COLUMN_DOCUMENT_ID), null, null, null)
                ?.use { it.moveToFirst() } == true
        } catch (_: Exception) {
            false
        }

    private fun resolveYivacyDataDir(
        resolver: ContentResolver,
        treeUri: Uri,
        createIfMissing: Boolean,
    ): Uri? {
        val root = DocumentsContract.buildDocumentUriUsingTree(treeUri, DocumentsContract.getTreeDocumentId(treeUri))
        val name = queryDisplayName(resolver, root)
        if (name.equals("yivacy", ignoreCase = true)) return root
        val data = if (name.equals("data", ignoreCase = true)) root else {
            ensureDirectory(resolver, treeUri, root, "data", createIfMissing) ?: return null
        }
        return ensureDirectory(resolver, treeUri, data, "yivacy", createIfMissing)
    }

    private fun ensureDirectory(
        resolver: ContentResolver,
        treeUri: Uri,
        parent: Uri,
        name: String,
        createIfMissing: Boolean,
    ): Uri? {
        findChildDocument(resolver, treeUri, parent, name)?.let { return it }
        if (!createIfMissing) return null
        return try {
            DocumentsContract.createDocument(resolver, parent, Document.MIME_TYPE_DIR, name)
                ?: throw IOException("创建目录失败：$name")
        } catch (error: Exception) {
            throw IOException("创建目录失败：$name", error)
        }
    }

    private fun findChildDocument(
        resolver: ContentResolver,
        treeUri: Uri,
        parent: Uri,
        displayName: String,
    ): Uri? {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, DocumentsContract.getDocumentId(parent))
        val columns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME)
        val cursor = resolver.query(children, columns, null, null, null)
            ?: throw IOException("无法读取 Fcitx5 目录")
        cursor.use {
            while (it.moveToNext()) {
                if (it.getString(1) == displayName) {
                    return DocumentsContract.buildDocumentUriUsingTree(treeUri, it.getString(0))
                }
            }
        }
        return null
    }

    private fun queryDisplayName(resolver: ContentResolver, document: Uri): String? =
        try {
            resolver.query(document, arrayOf(Document.COLUMN_DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null }
        } catch (_: Exception) {
            null
        }
}
