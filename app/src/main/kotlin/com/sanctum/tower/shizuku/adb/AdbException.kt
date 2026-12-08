package com.sanctum.tower.shizuku.adb

open class AdbException : Exception {
    constructor(message: String, cause: Throwable?) : super(message, cause)
    constructor(message: String) : super(message)
    constructor(cause: Throwable) : super(cause)
    constructor()
}

class AdbInvalidPairingCodeException : AdbException("Invalid pairing code or SPAKE2+ peer info mismatch.")

class AdbPairingRequiredException(message: String? = null, cause: Throwable? = null) :
    AdbException(message ?: "Wireless debugging TLS pairing required.", cause)

class AdbKeyException(cause: Throwable) : AdbException("ADB key error", cause)
