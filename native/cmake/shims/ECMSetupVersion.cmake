function(ecm_setup_version)
    set(options)
    set(oneValueArgs VARIABLE_PREFIX VERSION_HEADER PACKAGE_VERSION_FILE SOVERSION)
    set(multiValueArgs)
    cmake_parse_arguments(ESV "${options}" "${oneValueArgs}" "${multiValueArgs}" ${ARGN})
    # First positional arg can be PROJECT or an explicit version string
    list(GET ESV_UNPARSED_ARGUMENTS 0 _ver_arg)
    if (_ver_arg STREQUAL "PROJECT")
        set(_ver "${PROJECT_VERSION}")
    else()
        set(_ver "${_ver_arg}")
    endif()
    string(REPLACE "." ";" _ver_parts "${_ver}")
    list(GET _ver_parts 0 _major)
    list(GET _ver_parts 1 _minor)
    list(GET _ver_parts 2 _patch)
    if (ESV_VARIABLE_PREFIX)
        set(${ESV_VARIABLE_PREFIX}_VERSION "${_ver}" PARENT_SCOPE)
        set(${ESV_VARIABLE_PREFIX}_VERSION_STRING "${_ver}" PARENT_SCOPE)
        set(${ESV_VARIABLE_PREFIX}_VERSION_MAJOR "${_major}" PARENT_SCOPE)
        set(${ESV_VARIABLE_PREFIX}_VERSION_MINOR "${_minor}" PARENT_SCOPE)
        set(${ESV_VARIABLE_PREFIX}_VERSION_PATCH "${_patch}" PARENT_SCOPE)
        set(${ESV_VARIABLE_PREFIX}_SOVERSION "${ESV_SOVERSION}" PARENT_SCOPE)
    endif()
    if (ESV_PACKAGE_VERSION_FILE)
        include(CMakePackageConfigHelpers)
        write_basic_package_version_file(
            "${ESV_PACKAGE_VERSION_FILE}"
            VERSION "${_ver}"
            COMPATIBILITY AnyNewerVersion
        )
    endif()
    if (ESV_VERSION_HEADER)
        file(WRITE "${ESV_VERSION_HEADER}"
            "#pragma once\n"
            "#define ${ESV_VARIABLE_PREFIX}_VERSION_STRING \"${_ver}\"\n"
            "#define ${ESV_VARIABLE_PREFIX}_VERSION_MAJOR ${_major}\n"
            "#define ${ESV_VARIABLE_PREFIX}_VERSION_MINOR ${_minor}\n"
            "#define ${ESV_VARIABLE_PREFIX}_VERSION_PATCH ${_patch}\n"
        )
    endif()
endfunction()
