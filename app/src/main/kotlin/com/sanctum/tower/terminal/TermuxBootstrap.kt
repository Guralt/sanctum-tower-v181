package com.sanctum.tower.terminal

object TermuxBootstrap {
    enum class PackageManager(val managerName: String) {
        APT("apt");

        companion object {
            fun managerOf(name: String?): PackageManager? =
                if (name.isNullOrEmpty()) null else entries.firstOrNull { it.managerName == name }
        }
    }

    enum class PackageVariant(val variantName: String) {
        APT_ANDROID_7("apt-android-7");

        companion object {
            fun variantOf(name: String?): PackageVariant? =
                if (name.isNullOrEmpty()) null else entries.firstOrNull { it.variantName == name }
        }
    }

    val CURRENT_PACKAGE_MANAGER = PackageManager.APT
    val CURRENT_PACKAGE_VARIANT = PackageVariant.APT_ANDROID_7
}
