#include <cstdio>
#include <cstdlib>
#include <fcntl.h>
#include <unistd.h>
#include <dirent.h>
#include <ctime>
#include <cstring>
#include <libgen.h>
#include <limits.h>
#include <sys/stat.h>
#include <sys/socket.h>
#include <sys/un.h>
#include <sys/time.h>
#include <sys/system_properties.h>
#include <sys/wait.h>
#include <cerrno>
#include <cstdarg>
#include <string>
#include <termios.h>
#include <android/api-level.h>
#include "misc.h"
#include "selinux.h"
#include "cgroup.h"

#define LOG_TAG "SanctumShizukuStarter"
#include "logging.h"

#ifdef DEBUG
#define JAVA_DEBUGGABLE
#endif

static FILE *s_manager_log = nullptr;

static void log_to_manager(const char *fmt, ...) __attribute__((format(printf, 1, 2)));
static void log_to_manager(const char *fmt, ...) {
    if (s_manager_log == nullptr) return;
    va_list args;
    va_start(args, fmt);
    vfprintf(s_manager_log, fmt, args);
    va_end(args);
    fflush(s_manager_log);
}

#define perrorf(...) do { fprintf(stderr, __VA_ARGS__); LOGE(__VA_ARGS__); log_to_manager(__VA_ARGS__); } while (0)
#define info(...) do { printf(__VA_ARGS__); LOGI(__VA_ARGS__); fflush(stdout); log_to_manager(__VA_ARGS__); } while (0)

#define EXIT_FATAL_SET_CLASSPATH 3
#define EXIT_FATAL_FORK 4
#define EXIT_FATAL_APP_PROCESS 5
#define EXIT_FATAL_UID 6
#define EXIT_FATAL_PM_PATH 7
#define EXIT_FATAL_BINDER_BLOCKED_BY_SELINUX 10

#define MANAGER_PACKAGE "com.sanctum.tower"
#define SERVER_NAME "sanctum_shizuku_server"
#define SERVER_CLASS_PATH "com.sanctum.tower.shizuku.server.ShizukuServerMain"

#define SERVER_ATTEMPTS 16
#define SERVER_ATTEMPT_INTERVAL_US 16000
#define SERVER_WATCH_ATTEMPTS 15
#define SERVER_WATCH_INTERVAL_US 200000
#define MANAGER_LOG_MAX_SIZE (256 * 1024)

#if defined(__arm__)
#define ABI "arm"
#elif defined(__i386__)
#define ABI "x86"
#elif defined(__x86_64__)
#define ABI "x86_64"
#elif defined(__aarch64__)
#define ABI "arm64"
#else
#define ABI "arm64"
#endif

static std::string s_server_version;

static bool try_reattach_existing_server(const char *expected_version) {
    int sock = socket(AF_UNIX, SOCK_STREAM, 0);
    if (sock < 0) return false;

    struct timeval tv{};
    tv.tv_sec = 1;
    tv.tv_usec = 200000;
    setsockopt(sock, SOL_SOCKET, SO_RCVTIMEO, &tv, sizeof(tv));
    setsockopt(sock, SOL_SOCKET, SO_SNDTIMEO, &tv, sizeof(tv));

    struct sockaddr_un addr{};
    addr.sun_family = AF_UNIX;
    const char *sock_name = "sanctum_shizuku_ctrl";
    size_t name_len = strlen(sock_name);
    addr.sun_path[0] = '\0';
    memcpy(addr.sun_path + 1, sock_name, name_len);
    socklen_t addr_len = static_cast<socklen_t>(offsetof(struct sockaddr_un, sun_path) + 1 + name_len);

    if (connect(sock, reinterpret_cast<struct sockaddr *>(&addr), addr_len) != 0) {
        close(sock);
        return false;
    }

    char cmd[128];
    if (expected_version != nullptr && expected_version[0] != '\0') {
        snprintf(cmd, sizeof(cmd), "REATTACH %s\n", expected_version);
    } else {
        snprintf(cmd, sizeof(cmd), "REATTACH\n");
    }

    ssize_t cmd_len = static_cast<ssize_t>(strlen(cmd));
    if (write(sock, cmd, cmd_len) != cmd_len) {
        close(sock);
        return false;
    }

    char reply[128]{0};
    ssize_t n = read(sock, reply, sizeof(reply) - 1);
    close(sock);
    if (n <= 0) return false;
    return strncmp(reply, "OK", 2) == 0;
}

static void run_server(const char *dex_path, const char *main_class, const char *process_name) {
    if (setenv("CLASSPATH", dex_path, true)) {
        LOGE("can't set CLASSPATH\n");
        exit(EXIT_FATAL_SET_CLASSPATH);
    }

#define ARG(v) char **v = nullptr; \
    char buf_##v[PATH_MAX]; \
    size_t v_size = 0; \
    uintptr_t v_current = 0;

#define ARG_PUSH(v, arg) v_size += sizeof(char *); \
    if (v == nullptr) { \
        v = static_cast<char **>(malloc(v_size)); \
    } else { \
        v = static_cast<char **>(realloc(v, v_size)); \
    } \
    v_current = reinterpret_cast<uintptr_t>(v) + v_size - sizeof(char *); \
    *reinterpret_cast<char **>(v_current) = arg ? strdup(arg) : nullptr;

#define ARG_END(v) ARG_PUSH(v, nullptr)
#define ARG_PUSH_FMT(v, fmt, ...) snprintf(buf_##v, PATH_MAX, fmt, __VA_ARGS__); \
    ARG_PUSH(v, buf_##v)

#define ARG_PUSH_DEBUGGABLE_PARAMS(v) \
    ARG_PUSH(v, "-Xcompiler-option"); \
    ARG_PUSH(v, "--debuggable"); \
    ARG_PUSH(v, "-Xcompiler-option"); \
    ARG_PUSH(v, "--compiler-filter=speed")

#ifdef JAVA_DEBUGGABLE
#define ARG_PUSH_DEBUG_ONLY(v, arg) ARG_PUSH(v, arg)
#define ARG_PUSH_JDWP_PARAMS(v) \
    if (android_get_device_api_level() >= 30) { \
        ARG_PUSH(v, "-XjdwpProvider:adbconnection"); \
        ARG_PUSH(v, "-XjdwpOptions:suspend=n,server=y"); \
    } else if (android_get_device_api_level() >= 28) { \
        ARG_PUSH(v, "-XjdwpProvider:internal"); \
        ARG_PUSH(v, "-XjdwpOptions:transport=dt_android_adb,suspend=n,server=y"); \
    } else { \
        ARG_PUSH(v, "-agentlib:jdwp=transport=dt_android_adb,suspend=n,server=y"); \
    }
#else
#define ARG_PUSH_JDWP_PARAMS(v)
#define ARG_PUSH_DEBUG_ONLY(v, arg)
#endif

    char dex_copy[PATH_MAX]{0};
    snprintf(dex_copy, sizeof(dex_copy), "%s", dex_path);
    char lib_path[PATH_MAX]{0};
    snprintf(lib_path, PATH_MAX, "%s/lib/%s", dirname(dex_copy), ABI);

    ARG(argv)
    ARG_PUSH(argv, "/system/bin/app_process")
    ARG_PUSH_FMT(argv, "-Djava.class.path=%s", dex_path)
    ARG_PUSH_FMT(argv, "-Dshizuku.library.path=%s", lib_path)
    ARG_PUSH_FMT(argv, "-Dshizuku.manager.application.id=%s", MANAGER_PACKAGE)
    if (!s_server_version.empty()) {
        ARG_PUSH_FMT(argv, "-Dsanctum.server.version=%s", s_server_version.c_str())
    }
    ARG_PUSH_DEBUGGABLE_PARAMS(argv)
    ARG_PUSH_JDWP_PARAMS(argv)
    ARG_PUSH(argv, "/system/bin")
    ARG_PUSH_FMT(argv, "--nice-name=%s", process_name)
    ARG_PUSH(argv, main_class)
    ARG_PUSH_DEBUG_ONLY(argv, "--debug")
    ARG_END(argv)

    LOGD("exec app_process");
    if (execvp(const_cast<const char *>(argv[0]), argv)) {
        perrorf("warn: can't exec %s (%d: %s)\n", const_cast<const char *>(argv[0]), errno,
                strerror(errno));
    }
}

static void start_server(const char *path, const char *main_class, const char *process_name) {
    int fds[2];
    if (pipe(fds) < 0) {
        perrorf("fatal: can't create pipe\n");
        exit(EXIT_FATAL_FORK);
    }

    pid_t pid = fork();
    switch (pid) {
        case -1: {
            perrorf("fatal: can't fork\n");
            exit(EXIT_FATAL_FORK);
        }
        case 0: {
            LOGD("child");
            close(fds[0]);

            setsid();
            chdir("/");

            int fd = open("/dev/null", O_RDWR);
            if (fd != -1) {
                dup2(fd, STDIN_FILENO);
                dup2(fd, STDOUT_FILENO);
                dup2(fd, STDERR_FILENO);
                if (fd > 2) close(fd);
            }

            char ready = 1;
            write(fds[1], &ready, 1);
            close(fds[1]);

            for (int attempt = 0; attempt < SERVER_ATTEMPTS; attempt++) {
                run_server(path, main_class, process_name);
                usleep(SERVER_ATTEMPT_INTERVAL_US);
            }

            perrorf("fatal: can't start the server after %d attempts\n", SERVER_ATTEMPTS);
            exit(EXIT_FATAL_APP_PROCESS);
        }
        default: {
            close(fds[1]);
            char ready = 0;
            read(fds[0], &ready, 1);
            close(fds[0]);

            info("info: %s pid is %d\n", SERVER_NAME, static_cast<int>(pid));

            int status = 0;
            pid_t ended = 0;
            int watched = 0;
            for (; watched < SERVER_WATCH_ATTEMPTS; watched++) {
                ended = waitpid(pid, &status, WNOHANG);
                if (ended == pid) break;
                usleep(SERVER_WATCH_INTERVAL_US);
            }

            int waited_ms = watched * (SERVER_WATCH_INTERVAL_US / 1000);
            if (ended == pid) {
                if (WIFSIGNALED(status)) {
                    perrorf("warn: the server was killed by signal %d, %d ms after it started\n",
                            WTERMSIG(status), waited_ms);
                } else {
                    perrorf("warn: the server exited with %d, %d ms after it started\n",
                            WEXITSTATUS(status), waited_ms);
                }
            } else {
                info("info: the server is still running %d ms after it was started\n", waited_ms);
            }

            info("info: shizuku_starter exit with 0\n");
            exit(EXIT_SUCCESS);
        }
    }
}

static int check_selinux(const char *s, const char *t, const char *c, const char *p) {
    int res = se::selinux_check_access(s, t, c, p, nullptr);
#ifndef DEBUG
    if (res != 0) {
#endif
    printf("info: selinux_check_access %s %s %s %s: %d\n", s, t, c, p, res);
    fflush(stdout);
#ifndef DEBUG
    }
#endif
    return res;
}

static void log_cgroup(const char *when) {
    FILE *file = fopen("/proc/self/cgroup", "r");
    if (file == nullptr) {
        info("info: cgroup %s: can't read /proc/self/cgroup (%d: %s)\n", when, errno,
             strerror(errno));
        return;
    }

    char line[256];
    while (fgets(line, sizeof(line), file) != nullptr) {
        size_t length = strlen(line);
        if (length > 0 && line[length - 1] == '\n') line[length - 1] = '\0';
        info("info: cgroup %s: %s\n", when, line);
    }
    fclose(file);
}

static int move_into_cgroup(const char *path, int pid) {
    if (!cgroup::switch_cgroup(path, pid)) {
        info("info: switch cgroup, could not move this process into %s\n", path);
        return 0;
    }

    info("info: switch cgroup, moved this process into %s\n", path);
    return 1;
}

static int switch_cgroup(bool system_uid) {
    int pid = getpid();
    int moved = 0;

    moved += move_into_cgroup("/acct", pid);
    moved += move_into_cgroup("/sys/fs/cgroup", pid);
    moved += move_into_cgroup("/dev/cg2_bpf", pid);

    if (system_uid) {
        moved += move_into_cgroup("/acct/uid_0", pid);
        moved += move_into_cgroup("/sys/fs/cgroup/uid_0", pid);
    }

    char buf[PROP_VALUE_MAX + 1];
    if (__system_property_get("ro.config.per_app_memcg", buf) > 0 &&
        strncmp(buf, "false", 5) != 0) {
        moved += move_into_cgroup("/dev/memcg/apps", pid);
        if (system_uid) {
            moved += move_into_cgroup("/dev/memcg/apps/uid_0", pid);
        }
    }

    if (moved == 0) {
        perrorf("warn: can't switch cgroup: every path refused\n");
        return -1;
    }

    info("info: switch cgroup, moved this process in %d hierarchies\n", moved);
    return 0;
}

static int s_existing_count = 0;
static int s_killed_count = 0;

static std::string package_from_path(const char *path) {
    std::string value(path);
    size_t app = value.find("/data/app/");
    if (app == std::string::npos) return "";

    size_t start = app + strlen("/data/app/");
    if (value.compare(start, 2, "~~") == 0) {
        size_t level = value.find('/', start);
        if (level == std::string::npos) return "";
        start = level + 1;
    }

    size_t end = value.find('/', start);
    std::string dir = value.substr(start, end == std::string::npos ? std::string::npos : end - start);

    size_t dash = dir.find('-');
    return dash == std::string::npos ? dir : dir.substr(0, dash);
}

static bool open_log(const char *path, bool append) {
    struct stat st{};
    if (stat(path, &st) == 0 && st.st_size > MANAGER_LOG_MAX_SIZE) {
        append = false;
    }

    s_manager_log = fopen(path, append ? "a" : "w");
    return s_manager_log != nullptr;
}

static void open_manager_log(const char *manager_path) {
    std::string package = package_from_path(manager_path);
    if (package.empty()) package = MANAGER_PACKAGE;

    char dir[PATH_MAX];
    snprintf(dir, sizeof(dir), "/storage/emulated/0/Android/data/%s", package.c_str());
    mkdir(dir, 0775);
    strncat(dir, "/files", sizeof(dir) - strlen(dir) - 1);
    mkdir(dir, 0775);

    char candidates[2][PATH_MAX];
    snprintf(candidates[0], sizeof(candidates[0]), "%s/starter.log", dir);

    char media_dir[PATH_MAX];
    snprintf(media_dir, sizeof(media_dir), "/storage/emulated/0/Android/media/%s", package.c_str());
    mkdir(media_dir, 0775);
    snprintf(candidates[1], sizeof(candidates[1]), "%s/starter.log", media_dir);

    const char *chosen = nullptr;
    for (int i = 0; i < 2 && chosen == nullptr; i++) {
        chosen = open_log(candidates[i], true) ? candidates[i] : nullptr;
    }
    if (s_manager_log == nullptr) {
        perrorf("warn: no writable place for the starter's log in %s\n", dir);
    } else {
        info("info: ---- start ----\n");
        info("info: starter log is %s\n", chosen);
    }
}

int main(int argc, char *argv[]) {
    std::string apk_path;
    bool force_restart = false;
    s_server_version.clear();
    for (int i = 1; i < argc; ++i) {
        if (strncmp(argv[i], "--apk=", 6) == 0) {
            apk_path = argv[i] + 6;
        } else if (strncmp(argv[i], "--version=", 10) == 0) {
            s_server_version = argv[i] + 10;
        } else if (strcmp(argv[i], "--restart") == 0) {
            force_restart = true;
        }
    }

    {
        char self[PATH_MAX];
        ssize_t length = readlink("/proc/self/exe", self, sizeof(self) - 1);
        if (length > 0) {
            self[length] = '\0';
            open_manager_log(self);
        }
    }

    uid_t uid = getuid();
    if (uid != 0 && uid != 1000 && uid != 2000) {
        perrorf("fatal: run Shizuku from non root/system/adb user (uid=%u).\n", uid);
        exit(EXIT_FATAL_UID);
    }

    se::init();

    if (uid == 0 || uid == 1000) {
        log_cgroup("before switch");
        switch_cgroup(uid == 1000);
        log_cgroup("after switch");
        if (android_get_device_api_level() >= 29) {
            printf("info: switching mount namespace to init...\n");
            switch_mnt_ns(1);
        }
    }

    if (uid == 0) {
        char *context = nullptr;
        if (se::getcon(&context) == 0 && context != nullptr) {
            int res = 0;
            res |= check_selinux("u:r:untrusted_app:s0", context, "binder", "call");
            res |= check_selinux("u:r:untrusted_app:s0", context, "binder", "transfer");
            if (res != 0) {
                perrorf("fatal: the su you are using does not allow app (u:r:untrusted_app:s0) to connect to su (%s) with binder.\n",
                        context);
                se::freecon(context);
                exit(EXIT_FATAL_BINDER_BLOCKED_BY_SELINUX);
            }
            se::freecon(context);
        }
    }

    info("info: starter begin\n");

    printf("info: checking for existing server processes...\n");
    fflush(stdout);

    s_existing_count = 0;
    foreach_proc([](pid_t pid) {
        if (pid == getpid()) return;
        if (!is_shizuku_server(pid, SERVER_NAME)) return;
        s_existing_count++;
    });

    if (s_existing_count == 1 && !force_restart &&
        try_reattach_existing_server(s_server_version.c_str())) {
        info("info: existing server re-delivered binder cleanly (idempotent)\n");
        info("info: shizuku_starter exit with 0\n");
        exit(EXIT_SUCCESS);
    }

    s_killed_count = 0;
    foreach_proc([](pid_t pid) {
        if (pid == getpid()) return;
        if (!is_shizuku_server(pid, SERVER_NAME))
            return;

        printf("info: found active server process %d\n", static_cast<int>(pid));
        if (kill(pid, SIGKILL) == 0) {
            printf("info: killed process %d\n", static_cast<int>(pid));
            s_killed_count++;
        } else if (errno == EPERM) {
            perrorf("warn: can't kill %d (owned by another uid), starting anyway\n", static_cast<int>(pid));
        } else {
            printf("warn: failed to kill %d\n", static_cast<int>(pid));
        }
    });

    if (s_killed_count == 0) {
        printf("info: no existing server process running\n");
    } else {
        printf("info: cleanly terminated %d existing process(es)\n", s_killed_count);
        usleep(100000);
    }
    fflush(stdout);

    if (!apk_path.empty() && access(apk_path.c_str(), R_OK) == 0) {
        printf("info: use apk path from argv\n");
        fflush(stdout);
    }

    if (apk_path.empty()) {
        char buf[PATH_MAX];
        ssize_t len = readlink("/proc/self/exe", buf, sizeof(buf) - 1);
        if (len == -1) {
            perror("readlink");
            return 1;
        }
        buf[len] = '\0';
        std::string exe_path(buf);
        size_t lib_pos = exe_path.find("/lib/");
        if (lib_pos != std::string::npos) {
            apk_path = exe_path.substr(0, lib_pos) + "/base.apk";
        }
    }

    if (apk_path.empty()) {
        perrorf("fatal: can't get path of manager\n");
        exit(EXIT_FATAL_PM_PATH);
    }

    info("info: apk path is %s\n", apk_path.c_str());

    if (access(apk_path.c_str(), R_OK) != 0) {
        perrorf("fatal: can't access manager %s\n", apk_path.c_str());
        exit(EXIT_FATAL_PM_PATH);
    }

    info("info: starting server...\n");
    LOGD("start_server");
    start_server(apk_path.c_str(), SERVER_CLASS_PATH, SERVER_NAME);
    return 0;
}
