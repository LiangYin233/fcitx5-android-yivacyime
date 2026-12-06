package org.fcitx.fcitx5.android.plugin.yivacy;

import java.io.File;
import java.nio.charset.StandardCharsets;

final class YivacyDictCompiler {
    static {
        System.loadLibrary("yivacy_dict_jni");
    }

    private YivacyDictCompiler() {}

    static String compileDirectory(File srcDir, File outBin, File outManifest) {
        byte[] bytes = nativeCompileDirectory(
            srcDir.getAbsolutePath(),
            outBin.getAbsolutePath(),
            outManifest.getAbsolutePath()
        );
        if (bytes == null) {
            return "{\"ok\":false,\"error\":\"词库编译未返回结果\"}";
        }
        return new String(bytes, StandardCharsets.UTF_8);
    }

    static long validateBin(File binFile) {
        return nativeValidateBin(binFile.getAbsolutePath());
    }

    private static native byte[] nativeCompileDirectory(
        String srcDir,
        String outBinPath,
        String outManifestPath
    );

    private static native long nativeValidateBin(String binPath);
}
