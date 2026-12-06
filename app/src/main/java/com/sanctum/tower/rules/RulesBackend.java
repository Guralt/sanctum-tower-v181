package com.sanctum.tower.rules;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.List;

/**
 * Privilege backend abstraction allowing the Java rules engine to execute
 * PackageManager and Intent Firewall operations through Sanctum Tower's
 * existing HShizuku, HShell, and HPackages engines.
 */
public interface RulesBackend {

    boolean canUsePm();

    boolean canUseIfw();

    boolean isRoot();

    boolean canModifyComponentType(@NonNull ComponentRule.Type type);

    boolean setPmComponentState(@NonNull String packageName, @NonNull String componentName, int newState);

    int getPmComponentState(@NonNull String packageName, @NonNull String componentName);

    @Nullable
    String readIfwFile(@NonNull String path);

    boolean writeIfwFile(@NonNull String path, @NonNull String xmlContent);

    boolean deleteIfwFile(@NonNull String path);

    @NonNull
    List<String> listIfwFiles();
}
