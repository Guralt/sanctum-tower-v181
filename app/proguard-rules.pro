# Add project specific ProGuard rules here.
# You can control the set of applied configuration files using the
# proguardFiles setting in build.gradle.
#
# For more details, see
#   http://developer.android.com/guide/developing/tools/proguard.html

# If your project uses WebView with JS, uncomment the following
# and specify the fully qualified class name to the JavaScript interface
# class:
#-keepclassmembers class fqcn.of.javascript.interface.for.webview {
#   public *;
#}

# Uncomment this to preserve the line number information for
# debugging stack traces.
#-keepattributes SourceFile,LineNumberTable

# If you keep the line number information, uncomment this to
# hide the original source file name.
#-renamesourcefileattribute SourceFile

-dontwarn io.github.libxposed.annotation.**
-adaptresourcefilecontents META-INF/xposed/java_init.list
-keep,allowoptimization,allowobfuscation public class * extends io.github.libxposed.api.XposedModule {
    public <init>();
}

# WireGuard and Proton go-vpn-lib JNI callbacks
-dontwarn com.wireguard.**
-keep class com.wireguard.** { *; }
-dontwarn com.proton.gopenpgp.**
-keep class com.proton.gopenpgp.** { *; }
-dontwarn go.**
-keep class go.** { *; }
-dontwarn localAgent.**
-keep class localAgent.** { *; }
-dontwarn srp.**
-keep class srp.** { *; }

# Termux terminal-emulator JNI and terminal-view classes
-keep class com.termux.terminal.JNI { *; }
-keep class com.termux.terminal.TerminalSession { *; }
-keep class com.termux.view.** { *; }

# JSch SSH client (dynamically loads ciphers/MACs/KEX/signatures via Class.forName)
-dontwarn com.jcraft.jsch.**
-keep class com.jcraft.jsch.** { *; }

# BouncyCastle (self-signed X.509 certificate generation for Neural Transfer)
-dontwarn org.bouncycastle.**
-dontwarn javax.naming.**
-dontwarn java.beans.**
-keep class org.bouncycastle.** { *; }

# Mirage Dual-Mode JNI bridge (hev-socks5-tunnel)
-keep class com.sanctum.tower.vpn.engine.Tun2SocksBridge { *; }

# Sanctum Tower embedded daemon (JNI pairing, binder AIDL, server main reflection & hidden-API stubs)
-keep class com.sanctum.tower.daemon.adb.PairingContext { *; }
-keep class rikka.shizuku.** { *; }
-keep class moe.shizuku.** { *; }
-keep class com.sanctum.tower.shizuku.server.** { *; }
-dontwarn android.app.IProcessObserver
-dontwarn android.app.IProcessObserver$Stub
-dontwarn android.content.IContentProvider
-dontwarn android.os.ServiceManager

