-keep class org.fcitx.fcitx5.android.plugin.yivacy.YivacyDictCompiler {
    private static native byte[] nativeCompileDirectory(java.lang.String, java.lang.String, java.lang.String);
    private static native long nativeValidateBin(java.lang.String);
}

-keep class org.fcitx.fcitx5.android.plugin.yivacy.MainActivity {
    public <init>();
}
-keep class org.fcitx.fcitx5.android.plugin.yivacy.PluginManifestActivity {
    public <init>();
}
