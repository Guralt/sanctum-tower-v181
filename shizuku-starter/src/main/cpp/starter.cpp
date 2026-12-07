#include <android/log.h>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <string>
#include <unistd.h>

#define LOG_TAG "SanctumShizukuStarter"

/**
 * Native starter binary compiled to libshizuku.so for Sanctum Shizuku.
 * Forked from Shizuku-Next 14.0.43-next (Apache-2.0).
 *
 * UPSTREAM_PLACEHOLDER: Replace with upstream Shizuku-Next 14.0.43-next starter.cpp
 * (daemonization, SELinux context switching, --apk classpath extraction, app_process exec,
 * and stdout/exit-code reporting) at sync time.
 */
int main(int argc, char* argv[]) {
    std::string apk_path;
    for (int i = 1; i < argc; ++i) {
        if (std::strncmp(argv[i], "--apk=", 6) == 0) {
            apk_path = argv[i] + 6;
        }
    }

    if (apk_path.empty()) {
        std::fprintf(stderr, "Sanctum Shizuku starter error: --apk=<path> is required\n");
        return 1;
    }

    __android_log_print(
        ANDROID_LOG_INFO,
        LOG_TAG,
        "Starting Sanctum Shizuku server from apk=%s uid=%d",
        apk_path.c_str(),
        static_cast<int>(getuid())
    );

    const char* classpath_env = std::getenv("CLASSPATH");
    std::string next_classpath = classpath_env && *classpath_env
        ? (std::string(classpath_env) + ":" + apk_path)
        : apk_path;
    setenv("CLASSPATH", next_classpath.c_str(), 1);

    const char* app_process = "/system/bin/app_process";
    if (sizeof(void*) == 8 && access("/system/bin/app_process64", X_OK) == 0) {
        app_process = "/system/bin/app_process64";
    } else if (access("/system/bin/app_process32", X_OK) == 0) {
        app_process = "/system/bin/app_process32";
    }

    char* const exec_argv[] = {
        const_cast<char*>(app_process),
        const_cast<char*>("/system/bin"),
        const_cast<char*>("--nice-name=sanctum_shizuku_server"),
        const_cast<char*>("com.sanctum.tower.shizuku.server.ShizukuServerMain"),
        nullptr
    };

    execv(app_process, exec_argv);
    std::perror("execv(app_process) failed");
    return 127;
}
