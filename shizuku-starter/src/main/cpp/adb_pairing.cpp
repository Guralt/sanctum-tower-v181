#include <jni.h>
#include <dirent.h>
#include <cstring>
#include <cstdlib>
#include <cinttypes>
#include <sys/system_properties.h>
#include <openssl/curve25519.h>
#include <openssl/hkdf.h>
#include <openssl/evp.h>
#include "adb_pairing.h"

#define LOG_TAG "AdbPairClient"
#include "logging.h"

static constexpr spake2_role_t kClientRole = spake2_role_alice;
static constexpr spake2_role_t kServerRole = spake2_role_bob;
static const uint8_t kClientName[] = "adb pair client";
static const uint8_t kServerName[] = "adb pair server";
static constexpr size_t kHkdfKeyLength = 16;

struct PairingContextNative {
    SPAKE2_CTX *spake2_ctx;
    uint8_t key[SPAKE2_MAX_MSG_SIZE];
    size_t key_size;
    EVP_AEAD_CTX *aes_ctx;
    uint64_t dec_sequence;
    uint64_t enc_sequence;
};

static jlong PairingContext_Constructor(JNIEnv *env, jclass, jboolean isClient, jbyteArray jPassword) {
    spake2_role_t spake_role;
    const uint8_t *my_name;
    const uint8_t *their_name;
    size_t my_len;
    size_t their_len;
    if (isClient) {
        spake_role = kClientRole;
        my_name = kClientName;
        my_len = sizeof(kClientName);
        their_name = kServerName;
        their_len = sizeof(kServerName);
    } else {
        spake_role = kServerRole;
        my_name = kServerName;
        my_len = sizeof(kServerName);
        their_name = kClientName;
        their_len = sizeof(kClientName);
    }

    auto *spake2_ctx = SPAKE2_CTX_new(spake_role, my_name, my_len, their_name, their_len);
    if (spake2_ctx == nullptr) {
        LOGE("Unable to create a SPAKE2 context.");
        return 0;
    }

    auto pswd_size = env->GetArrayLength(jPassword);
    auto *pswd = env->GetByteArrayElements(jPassword, nullptr);
    size_t key_size = 0;
    uint8_t key[SPAKE2_MAX_MSG_SIZE];
    int status = SPAKE2_generate_msg(
        spake2_ctx,
        key,
        &key_size,
        SPAKE2_MAX_MSG_SIZE,
        reinterpret_cast<uint8_t *>(pswd),
        static_cast<size_t>(pswd_size)
    );
    env->ReleaseByteArrayElements(jPassword, pswd, 0);
    if (status != 1 || key_size == 0) {
        LOGE("Unable to generate the SPAKE2 public key.");
        SPAKE2_CTX_free(spake2_ctx);
        return 0;
    }

    auto *ctx = static_cast<PairingContextNative *>(calloc(1, sizeof(PairingContextNative)));
    if (ctx == nullptr) {
        SPAKE2_CTX_free(spake2_ctx);
        return 0;
    }
    ctx->spake2_ctx = spake2_ctx;
    memcpy(ctx->key, key, SPAKE2_MAX_MSG_SIZE);
    ctx->key_size = key_size;
    return reinterpret_cast<jlong>(ctx);
}

static jbyteArray PairingContext_Msg(JNIEnv *env, jobject, jlong ptr) {
    auto *ctx = reinterpret_cast<PairingContextNative *>(ptr);
    jbyteArray our_msg = env->NewByteArray(static_cast<jsize>(ctx->key_size));
    env->SetByteArrayRegion(our_msg, 0, static_cast<jsize>(ctx->key_size), reinterpret_cast<jbyte *>(ctx->key));
    return our_msg;
}

static jboolean PairingContext_InitCipher(JNIEnv *env, jobject, jlong ptr, jbyteArray jTheirMsg) {
    auto *ctx = reinterpret_cast<PairingContextNative *>(ptr);
    auto *spake2_ctx = ctx->spake2_ctx;
    auto their_msg_size = env->GetArrayLength(jTheirMsg);
    if (their_msg_size < 0 || static_cast<size_t>(their_msg_size) > SPAKE2_MAX_MSG_SIZE) {
        LOGE("their_msg size [%d] out of range [0..%d].", their_msg_size, SPAKE2_MAX_MSG_SIZE);
        return JNI_FALSE;
    }

    auto *their_msg = env->GetByteArrayElements(jTheirMsg, nullptr);
    size_t key_material_len = 0;
    uint8_t key_material[SPAKE2_MAX_KEY_SIZE];
    int status = SPAKE2_process_msg(
        spake2_ctx,
        key_material,
        &key_material_len,
        sizeof(key_material),
        reinterpret_cast<uint8_t *>(their_msg),
        static_cast<size_t>(their_msg_size)
    );
    env->ReleaseByteArrayElements(jTheirMsg, their_msg, 0);
    if (status != 1) {
        LOGE("Unable to process their public key.");
        return JNI_FALSE;
    }

    uint8_t key[kHkdfKeyLength];
    uint8_t info_bytes[] = "adb pairing_auth aes-128-gcm key";
    status = HKDF(
        key,
        sizeof(key),
        EVP_sha256(),
        key_material,
        key_material_len,
        nullptr,
        0,
        info_bytes,
        sizeof(info_bytes) - 1
    );
    if (status != 1) {
        LOGE("HKDF failed.");
        return JNI_FALSE;
    }

    ctx->aes_ctx = EVP_AEAD_CTX_new(
        EVP_aead_aes_128_gcm(),
        key,
        sizeof(key),
        EVP_AEAD_DEFAULT_TAG_LENGTH
    );
    if (!ctx->aes_ctx) {
        LOGE("EVP_AEAD_CTX_new failed.");
        return JNI_FALSE;
    }

    return JNI_TRUE;
}

static jbyteArray PairingContext_Encrypt(JNIEnv *env, jobject, jlong ptr, jbyteArray jIn) {
    auto *ctx = reinterpret_cast<PairingContextNative *>(ptr);
    auto *aes_ctx = ctx->aes_ctx;
    if (!aes_ctx) return nullptr;

    auto in_size = env->GetArrayLength(jIn);
    if (in_size < 0) return nullptr;
    auto *in = env->GetByteArrayElements(jIn, nullptr);

    size_t out_size = static_cast<size_t>(in_size) + EVP_AEAD_max_overhead(EVP_AEAD_CTX_aead(aes_ctx));
    auto *out = static_cast<uint8_t *>(malloc(out_size));
    if (!out) {
        env->ReleaseByteArrayElements(jIn, in, 0);
        return nullptr;
    }

    size_t nonce_size = EVP_AEAD_nonce_length(EVP_AEAD_CTX_aead(aes_ctx));
    uint8_t nonce[64];
    if (nonce_size > sizeof(nonce)) {
        free(out);
        env->ReleaseByteArrayElements(jIn, in, 0);
        return nullptr;
    }
    memset(nonce, 0, nonce_size);
    memcpy(nonce, &ctx->enc_sequence, sizeof(ctx->enc_sequence));

    size_t written_sz = 0;
    int status = EVP_AEAD_CTX_seal(
        aes_ctx,
        out,
        &written_sz,
        out_size,
        nonce,
        nonce_size,
        reinterpret_cast<uint8_t *>(in),
        static_cast<size_t>(in_size),
        nullptr,
        0
    );
    env->ReleaseByteArrayElements(jIn, in, 0);
    if (!status) {
        LOGE("Failed to encrypt (in_len=%d, out_len=%" PRIuPTR ")", in_size, out_size);
        free(out);
        return nullptr;
    }

    ++ctx->enc_sequence;
    jbyteArray jOut = env->NewByteArray(static_cast<jsize>(written_sz));
    env->SetByteArrayRegion(jOut, 0, static_cast<jsize>(written_sz), reinterpret_cast<jbyte *>(out));
    free(out);
    return jOut;
}

static jbyteArray PairingContext_Decrypt(JNIEnv *env, jobject, jlong ptr, jbyteArray jIn) {
    auto *ctx = reinterpret_cast<PairingContextNative *>(ptr);
    auto *aes_ctx = ctx->aes_ctx;
    if (!aes_ctx) return nullptr;

    auto in_size = env->GetArrayLength(jIn);
    if (in_size < 0) return nullptr;
    auto *in = env->GetByteArrayElements(jIn, nullptr);

    size_t out_size = static_cast<size_t>(in_size);
    auto *out = static_cast<uint8_t *>(malloc(out_size > 0 ? out_size : 1));
    if (!out) {
        env->ReleaseByteArrayElements(jIn, in, 0);
        return nullptr;
    }

    size_t nonce_size = EVP_AEAD_nonce_length(EVP_AEAD_CTX_aead(aes_ctx));
    uint8_t nonce[64];
    if (nonce_size > sizeof(nonce)) {
        free(out);
        env->ReleaseByteArrayElements(jIn, in, 0);
        return nullptr;
    }
    memset(nonce, 0, nonce_size);
    memcpy(nonce, &ctx->dec_sequence, sizeof(ctx->dec_sequence));

    size_t written_sz = 0;
    int status = EVP_AEAD_CTX_open(
        aes_ctx,
        out,
        &written_sz,
        out_size,
        nonce,
        nonce_size,
        reinterpret_cast<uint8_t *>(in),
        static_cast<size_t>(in_size),
        nullptr,
        0
    );
    env->ReleaseByteArrayElements(jIn, in, 0);
    if (!status) {
        LOGE("Failed to decrypt (in_len=%d)", in_size);
        free(out);
        return nullptr;
    }

    ++ctx->dec_sequence;
    jbyteArray jOut = env->NewByteArray(static_cast<jsize>(written_sz));
    env->SetByteArrayRegion(jOut, 0, static_cast<jsize>(written_sz), reinterpret_cast<jbyte *>(out));
    free(out);
    return jOut;
}

static void PairingContext_Destroy(JNIEnv *, jobject, jlong ptr) {
    auto *ctx = reinterpret_cast<PairingContextNative *>(ptr);
    if (!ctx) return;
    if (ctx->spake2_ctx) SPAKE2_CTX_free(ctx->spake2_ctx);
    if (ctx->aes_ctx) EVP_AEAD_CTX_free(ctx->aes_ctx);
    free(ctx);
}

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM *vm, void *) {
    JNIEnv *env = nullptr;
    if (vm->GetEnv(reinterpret_cast<void **>(&env), JNI_VERSION_1_6) != JNI_OK)
        return -1;

    jclass clazz = env->FindClass("com/sanctum/tower/shizuku/adb/PairingContext");
    if (clazz == nullptr) {
        LOGE("PairingContext class not found");
        return -1;
    }

    JNINativeMethod methods_PairingContext[] = {
        {"nativeConstructor", "(Z[B)J", reinterpret_cast<void *>(PairingContext_Constructor)},
        {"nativeMsg", "(J)[B", reinterpret_cast<void *>(PairingContext_Msg)},
        {"nativeInitCipher", "(J[B)Z", reinterpret_cast<void *>(PairingContext_InitCipher)},
        {"nativeEncrypt", "(J[B)[B", reinterpret_cast<void *>(PairingContext_Encrypt)},
        {"nativeDecrypt", "(J[B)[B", reinterpret_cast<void *>(PairingContext_Decrypt)},
        {"nativeDestroy", "(J)V", reinterpret_cast<void *>(PairingContext_Destroy)},
    };
    if (env->RegisterNatives(clazz, methods_PairingContext,
                             sizeof(methods_PairingContext) / sizeof(JNINativeMethod)) < 0) {
        return -1;
    }
    return JNI_VERSION_1_6;
}
