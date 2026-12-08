#include <jni.h>
#include <dlfcn.h>
#include <pthread.h>
#include <stdint.h>
#include <stdbool.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>
#include <android/log.h>

#define LOG_TAG "MirageTun2SocksJNI"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

typedef int (*fn_hev_main)(const char *config_path, int tun_fd);
typedef void (*fn_hev_quit)(void);
typedef void (*fn_hev_stats)(size_t *tx_packets, size_t *tx_bytes, size_t *rx_packets, size_t *rx_bytes);

typedef struct {
    char *config_path;
    int tun_fd;
} tun_worker_args_t;

static pthread_mutex_t g_lock = PTHREAD_MUTEX_INITIALIZER;
static void *g_hev_handle = NULL;
static fn_hev_main g_hev_main = NULL;
static fn_hev_quit g_hev_quit = NULL;
static fn_hev_stats g_hev_stats = NULL;

static bool g_thread_active = false;
static volatile bool g_running = false;
static pthread_t g_worker_thread;

static bool ensure_hev_symbols_locked(void) {
    if (g_hev_main != NULL && g_hev_quit != NULL) {
        return true;
    }

    if (g_hev_handle == NULL) {
        g_hev_handle = dlopen("libhev-socks5-tunnel.so", RTLD_NOW | RTLD_GLOBAL);
        if (g_hev_handle == NULL) {
            LOGE("dlopen(libhev-socks5-tunnel.so) failed: %s", dlerror());
            return false;
        }
    }

    g_hev_main = (fn_hev_main) dlsym(g_hev_handle, "hev_socks5_tunnel_main_from_file");
    if (g_hev_main == NULL) {
        g_hev_main = (fn_hev_main) dlsym(g_hev_handle, "hev_socks5_tunnel_main");
    }
    g_hev_quit = (fn_hev_quit) dlsym(g_hev_handle, "hev_socks5_tunnel_quit");
    g_hev_stats = (fn_hev_stats) dlsym(g_hev_handle, "hev_socks5_tunnel_stats");

    if (g_hev_main == NULL || g_hev_quit == NULL) {
        LOGE("Required hev-socks5-tunnel symbols missing: main=%p quit=%p", g_hev_main, g_hev_quit);
        return false;
    }
    return true;
}

static void *tun_worker_entry(void *arg) {
    tun_worker_args_t *args = (tun_worker_args_t *) arg;
    char *cfg = args->config_path;
    int fd = args->tun_fd;
    free(args);

    LOGI("Starting hev-socks5-tunnel worker fd=%d", fd);
    int rc = g_hev_main(cfg, fd);
    LOGI("hev-socks5-tunnel worker exited rc=%d", rc);

    free(cfg);

    pthread_mutex_lock(&g_lock);
    g_running = false;
    pthread_mutex_unlock(&g_lock);
    return NULL;
}

JNIEXPORT jint JNICALL
Java_com_sanctum_tower_vpn_engine_Tun2SocksBridge_nativeStart(
        JNIEnv *env,
        jobject thiz,
        jstring config_path,
        jint tun_fd) {
    if (config_path == NULL || tun_fd < 0) {
        if (tun_fd >= 0) close(tun_fd);
        return -1;
    }

    const char *raw_path = (*env)->GetStringUTFChars(env, config_path, NULL);
    if (raw_path == NULL) {
        close(tun_fd);
        return -2;
    }
    char *path_copy = strdup(raw_path);
    (*env)->ReleaseStringUTFChars(env, config_path, raw_path);
    if (path_copy == NULL) {
        close(tun_fd);
        return -3;
    }

    pthread_mutex_lock(&g_lock);
    if (g_thread_active) {
        if (g_hev_quit != NULL) {
            g_hev_quit();
        }
        pthread_t old_thread = g_worker_thread;
        g_thread_active = false;
        pthread_mutex_unlock(&g_lock);
        pthread_join(old_thread, NULL);
        pthread_mutex_lock(&g_lock);
    }

    if (!ensure_hev_symbols_locked()) {
        pthread_mutex_unlock(&g_lock);
        free(path_copy);
        close(tun_fd);
        return -4;
    }

    tun_worker_args_t *args = (tun_worker_args_t *) malloc(sizeof(tun_worker_args_t));
    if (args == NULL) {
        pthread_mutex_unlock(&g_lock);
        free(path_copy);
        close(tun_fd);
        return -5;
    }
    args->config_path = path_copy;
    args->tun_fd = (int) tun_fd;

    g_running = true;
    int create_rc = pthread_create(&g_worker_thread, NULL, tun_worker_entry, args);
    if (create_rc != 0) {
        g_running = false;
        pthread_mutex_unlock(&g_lock);
        free(args);
        free(path_copy);
        close(tun_fd);
        LOGE("pthread_create failed: %d", create_rc);
        return -6;
    }

    g_thread_active = true;
    pthread_mutex_unlock(&g_lock);
    return 0;
}

JNIEXPORT void JNICALL
Java_com_sanctum_tower_vpn_engine_Tun2SocksBridge_nativeStop(
        JNIEnv *env,
        jobject thiz) {
    pthread_mutex_lock(&g_lock);
    bool should_join = g_thread_active;
    pthread_t thread_to_join = g_worker_thread;
    fn_hev_quit quit_fn = g_hev_quit;
    g_thread_active = false;
    g_running = false;
    pthread_mutex_unlock(&g_lock);

    if (quit_fn != NULL) {
        quit_fn();
    }
    if (should_join) {
        pthread_join(thread_to_join, NULL);
        LOGI("hev-socks5-tunnel worker joined cleanly");
    }
}

JNIEXPORT jboolean JNICALL
Java_com_sanctum_tower_vpn_engine_Tun2SocksBridge_nativeIsRunning(
        JNIEnv *env,
        jobject thiz) {
    return g_running ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jlongArray JNICALL
Java_com_sanctum_tower_vpn_engine_Tun2SocksBridge_nativeGetStats(
        JNIEnv *env,
        jobject thiz) {
    jlong values[4] = {0, 0, 0, 0};

    pthread_mutex_lock(&g_lock);
    fn_hev_stats stats_fn = g_hev_stats;
    bool running = g_running;
    pthread_mutex_unlock(&g_lock);

    if (running && stats_fn != NULL) {
        size_t tx_pkts = 0, tx_bytes = 0, rx_pkts = 0, rx_bytes = 0;
        stats_fn(&tx_pkts, &tx_bytes, &rx_pkts, &rx_bytes);
        values[0] = (jlong) tx_pkts;
        values[1] = (jlong) tx_bytes;
        values[2] = (jlong) rx_pkts;
        values[3] = (jlong) rx_bytes;
    }

    jlongArray out = (*env)->NewLongArray(env, 4);
    if (out != NULL) {
        (*env)->SetLongArrayRegion(env, out, 0, 4, values);
    }
    return out;
}
