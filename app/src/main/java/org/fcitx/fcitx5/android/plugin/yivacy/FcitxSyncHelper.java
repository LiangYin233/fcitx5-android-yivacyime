package org.fcitx.fcitx5.android.plugin.yivacy;

import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.UriPermission;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.provider.DocumentsContract;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.List;

final class FcitxSyncHelper {
    private static final String PREFS_NAME = "yivacy_plugin_prefs";
    private static final String KEY_TREE_URI = "fcitx_tree_uri";
    private static final int IO_BUFFER_SIZE = 64 * 1024;

    private FcitxSyncHelper() {}

    static Uri getSavedTreeUri(Context context) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        String raw = prefs.getString(KEY_TREE_URI, null);
        if (raw == null || raw.isEmpty()) {
            return null;
        }
        return Uri.parse(raw);
    }

    static void saveTreeUri(Context context, Uri treeUri) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        if (treeUri == null) {
            prefs.edit().remove(KEY_TREE_URI).apply();
        } else {
            prefs.edit().putString(KEY_TREE_URI, treeUri.toString()).apply();
        }
    }

    static boolean hasValidTreePermission(Context context) {
        Uri treeUri = getSavedTreeUri(context);
        if (treeUri == null) {
            return false;
        }
        List<UriPermission> perms = context.getContentResolver().getPersistedUriPermissions();
        for (UriPermission perm : perms) {
            if (treeUri.equals(perm.getUri()) && perm.isReadPermission() && perm.isWritePermission()) {
                return existsDocument(context.getContentResolver(), treeUri);
            }
        }
        return false;
    }

    static String discoverFcitxDocumentsAuthority(Context context, String mainAppId) {
        if (mainAppId == null || mainAppId.isEmpty()) {
            return null;
        }
        try {
            PackageManager pm = context.getPackageManager();
            Intent query = new Intent(DocumentsContract.PROVIDER_INTERFACE).setPackage(mainAppId);
            List<ResolveInfo> providers = pm.queryIntentContentProviders(query, 0);
            if (providers != null) {
                for (ResolveInfo ri : providers) {
                    if (ri.providerInfo != null
                        && ri.providerInfo.authority != null
                        && !ri.providerInfo.authority.isEmpty()) {
                        return ri.providerInfo.authority;
                    }
                }
            }
        } catch (Exception ignored) {
            return null;
        }
        return null;
    }

    static boolean isFcitxTreeUri(Context context, Uri treeUri, String mainAppId) {
        if (treeUri == null) {
            return false;
        }
        String treeAuth = treeUri.getAuthority();
        if (treeAuth == null || treeAuth.isEmpty()) {
            return false;
        }
        String discovered = discoverFcitxDocumentsAuthority(context, mainAppId);
        if (discovered != null) {
            return discovered.equals(treeAuth);
        }
        return !"com.android.externalstorage.documents".equals(treeAuth)
            && treeAuth.startsWith(mainAppId);
    }

    static Intent buildTreePickerIntent(
        Context context,
        String mainAppId,
        boolean preferAospDocumentsUi
    ) {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        intent.addFlags(
            Intent.FLAG_GRANT_READ_URI_PERMISSION
                | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
                | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION);
        intent.putExtra("android.provider.extra.SHOW_ADVANCED", true);

        String authority = discoverFcitxDocumentsAuthority(context, mainAppId);
        if (authority != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                intent.putExtra(
                    DocumentsContract.EXTRA_INITIAL_URI,
                    DocumentsContract.buildRootUri(authority, "files"));
            } catch (Exception ignored) {
                // Optional initial URI hint
            }
        }

        if (preferAospDocumentsUi) {
            PackageManager pm = context.getPackageManager();
            String[] candidates = {
                "com.google.android.documentsui",
                "com.android.documentsui"
            };
            for (String pkg : candidates) {
                Intent probe = new Intent(intent).setPackage(pkg);
                if (pm.resolveActivity(probe, 0) != null) {
                    intent.setPackage(pkg);
                    break;
                }
            }
        }
        return intent;
    }

    static void takePersistablePermission(Context context, Intent data) throws IOException {
        if (data == null || data.getData() == null) {
            throw new IOException("未返回所选目录的 URI");
        }
        Uri uri = data.getData();
        int flags = data.getFlags()
            & (Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        if (flags == 0) {
            flags = Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION;
        }
        try {
            context.getContentResolver().takePersistableUriPermission(uri, flags);
        } catch (SecurityException e) {
            throw new IOException("系统拒绝保存持久目录权限：" + e.getMessage(), e);
        }
        saveTreeUri(context, uri);
    }

    static void syncFileToFcitx(Context context, Uri treeUri, File localFile, String remoteName)
        throws IOException {
        if (!localFile.isFile()) {
            throw new IOException("本地文件不存在：" + localFile.getName());
        }
        ContentResolver resolver = context.getContentResolver();
        Uri yivacyDir = resolveYivacyDataDir(resolver, treeUri, true);
        if (yivacyDir == null) {
            throw new IOException("无法在已授权目录中创建 data/yivacy 目录");
        }
        Uri targetDoc = null;
        Uri existing = findChildDocument(resolver, treeUri, yivacyDir, remoteName);
        if (existing != null) {
            try {
                if (!DocumentsContract.deleteDocument(resolver, existing)) {
                    targetDoc = existing;
                }
            } catch (Exception ignored) {
                targetDoc = existing;
            }
        }
        if (targetDoc == null) {
            targetDoc = DocumentsContract.createDocument(
                resolver, yivacyDir, "application/octet-stream", remoteName);
        }
        if (targetDoc == null) {
            throw new IOException("无法创建目标文件：" + remoteName);
        }
        try (InputStream in = new FileInputStream(localFile);
             OutputStream out = resolver.openOutputStream(targetDoc, "wt")) {
            if (out == null) {
                throw new IOException("无法打开目标输出流：" + remoteName);
            }
            byte[] buf = new byte[IO_BUFFER_SIZE];
            int read;
            while ((read = in.read(buf)) != -1) {
                out.write(buf, 0, read);
            }
            out.flush();
        }
    }

    static boolean deleteFileInFcitx(Context context, Uri treeUri, String remoteName) {
        if (treeUri == null) {
            return false;
        }
        ContentResolver resolver = context.getContentResolver();
        try {
            Uri yivacyDir = resolveYivacyDataDir(resolver, treeUri, false);
            if (yivacyDir == null) {
                return true;
            }
            Uri targetDoc = findChildDocument(resolver, treeUri, yivacyDir, remoteName);
            if (targetDoc == null) {
                return true;
            }
            return DocumentsContract.deleteDocument(resolver, targetDoc);
        } catch (Exception e) {
            return false;
        }
    }

    private static boolean existsDocument(ContentResolver resolver, Uri treeUri) {
        try {
            String docId = DocumentsContract.getTreeDocumentId(treeUri);
            Uri docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId);
            try (Cursor cursor = resolver.query(
                docUri,
                new String[]{DocumentsContract.Document.COLUMN_DOCUMENT_ID},
                null,
                null,
                null
            )) {
                return cursor != null && cursor.moveToFirst();
            }
        } catch (Exception e) {
            return false;
        }
    }

    private static Uri resolveYivacyDataDir(
        ContentResolver resolver,
        Uri treeUri,
        boolean createIfMissing
    ) throws IOException {
        String rootDocId = DocumentsContract.getTreeDocumentId(treeUri);
        Uri rootDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, rootDocId);
        String rootName = queryDisplayName(resolver, rootDocUri);

        if ("yivacy".equalsIgnoreCase(rootName)) {
            return rootDocUri;
        }
        if ("data".equalsIgnoreCase(rootName)) {
            return ensureDirectory(resolver, treeUri, rootDocUri, "yivacy", createIfMissing);
        }
        Uri dataDir = ensureDirectory(resolver, treeUri, rootDocUri, "data", createIfMissing);
        if (dataDir == null) {
            return null;
        }
        return ensureDirectory(resolver, treeUri, dataDir, "yivacy", createIfMissing);
    }

    private static Uri ensureDirectory(
        ContentResolver resolver,
        Uri treeUri,
        Uri parentDocUri,
        String name,
        boolean createIfMissing
    ) throws IOException {
        Uri existing = findChildDocument(resolver, treeUri, parentDocUri, name);
        if (existing != null) {
            return existing;
        }
        if (!createIfMissing) {
            return null;
        }
        try {
            Uri created = DocumentsContract.createDocument(
                resolver, parentDocUri, DocumentsContract.Document.MIME_TYPE_DIR, name);
            if (created == null) {
                throw new IOException("创建目录失败：" + name);
            }
            return created;
        } catch (Exception e) {
            throw new IOException("创建目录失败：" + name, e);
        }
    }

    private static Uri findChildDocument(
        ContentResolver resolver,
        Uri treeUri,
        Uri parentDocUri,
        String displayName
    ) {
        String parentDocId = DocumentsContract.getDocumentId(parentDocUri);
        Uri childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId);
        String[] projection = new String[]{
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME
        };
        try (Cursor cursor = resolver.query(childrenUri, projection, null, null, null)) {
            if (cursor == null) {
                return null;
            }
            while (cursor.moveToNext()) {
                String docId = cursor.getString(0);
                String name = cursor.getString(1);
                if (displayName.equals(name)) {
                    return DocumentsContract.buildDocumentUriUsingTree(treeUri, docId);
                }
            }
        } catch (Exception ignored) {
            return null;
        }
        return null;
    }

    private static String queryDisplayName(ContentResolver resolver, Uri docUri) {
        try (Cursor cursor = resolver.query(
            docUri,
            new String[]{DocumentsContract.Document.COLUMN_DISPLAY_NAME},
            null,
            null,
            null
        )) {
            if (cursor != null && cursor.moveToFirst()) {
                return cursor.getString(0);
            }
        } catch (Exception ignored) {
            return "";
        }
        return "";
    }
}
