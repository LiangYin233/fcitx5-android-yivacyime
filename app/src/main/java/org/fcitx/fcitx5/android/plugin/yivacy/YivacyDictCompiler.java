package org.fcitx.fcitx5.android.plugin.yivacy;

import java.io.File;

final class YivacyDictCompiler {
    static {
        System.loadLibrary("yivacy_dict_jni");
    }

    private YivacyDictCompiler() {}

    static String compileDirectory(File srcDir, File outBin, File outManifest) {
        return nativeCompileDirectory(
            srcDir.getAbsolutePath(),
            outBin.getAbsolutePath(),
            outManifest.getAbsolutePath()
        );
    }

    static long validateBin(File binFile) {
        return nativeValidateBin(binFile.getAbsolutePath());
    }

    private static native String nativeCompileDirectory(
        String srcDir,
        String outBinPath,
        String outManifestPath
    );

    private static native long nativeValidateBin(String binPath);
}
