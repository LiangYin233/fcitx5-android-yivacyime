set(PKG_CONFIG_FOUND TRUE)
set(PkgConfig_FOUND TRUE)
function(pkg_check_modules)
    # No-op shim for Android build where libuv/libintl-lite are found via CMake CONFIG packages
endfunction()
function(pkg_get_variable)
endfunction()
