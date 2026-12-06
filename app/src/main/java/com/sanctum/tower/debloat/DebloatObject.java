package com.sanctum.tower.debloat;

import androidx.annotation.IntDef;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * Debloat catalog entry mapped from bundled {@code assets/debloat.json},
 * adapted from AppManager's {@code DebloatObject} (freeze-only scope).
 */
public class DebloatObject {

    @IntDef({REMOVAL_SAFE, REMOVAL_REPLACE, REMOVAL_CAUTION, REMOVAL_UNSAFE})
    @Retention(RetentionPolicy.SOURCE)
    public @interface Removal {
    }

    public static final int REMOVAL_SAFE = 1;
    public static final int REMOVAL_REPLACE = 1 << 1;
    public static final int REMOVAL_CAUTION = 1 << 2;
    public static final int REMOVAL_UNSAFE = 1 << 3;

    @NonNull
    public final String packageName;

    @NonNull
    private String label;

    @NonNull
    public final String type;

    @Nullable
    public final String description;

    @Removal
    private final int removal;

    @Nullable
    public final String warning;

    @Nullable
    public final String suggestionId;

    @Nullable
    private final String[] dependencies;

    @Nullable
    private final String[] requiredBy;

    private boolean installed;
    private boolean frozen;
    private boolean systemApp;

    @Nullable
    private String installedLabel;

    @NonNull
    private List<SuggestionObject> suggestions = Collections.emptyList();

    public DebloatObject(
            @NonNull String packageName,
            @NonNull String label,
            @NonNull String type,
            @Nullable String description,
            @Removal int removal,
            @Nullable String warning,
            @Nullable String suggestionId,
            @Nullable String[] dependencies,
            @Nullable String[] requiredBy
    ) {
        this.packageName = packageName;
        this.label = label;
        this.type = type;
        this.description = description;
        this.removal = removal;
        this.warning = warning;
        this.suggestionId = suggestionId;
        this.dependencies = dependencies;
        this.requiredBy = requiredBy;
    }

    @NonNull
    public String getLabel() {
        return label;
    }

    public void setLabel(@NonNull String label) {
        this.label = label;
    }

    @NonNull
    public String getDisplayLabel() {
        if (installedLabel != null && !installedLabel.trim().isEmpty()) {
            return installedLabel;
        }
        if (!label.trim().isEmpty()) {
            return label;
        }
        return packageName;
    }

    @Removal
    public int getRemoval() {
        return removal;
    }

    public boolean isSafeTier() {
        return removal == REMOVAL_SAFE || removal == REMOVAL_REPLACE;
    }

    public boolean isReplaceTier() {
        return removal == REMOVAL_REPLACE;
    }

    public boolean isCautionTier() {
        return removal == REMOVAL_CAUTION;
    }

    public boolean isUnsafeTier() {
        return removal == REMOVAL_UNSAFE;
    }

    @Nullable
    public String[] getDependencies() {
        return dependencies;
    }

    @Nullable
    public String[] getRequiredBy() {
        return requiredBy;
    }

    public boolean isInstalled() {
        return installed;
    }

    public boolean isFrozen() {
        return frozen;
    }

    public void setFrozen(boolean frozen) {
        this.frozen = frozen;
    }

    public boolean isSystemApp() {
        return systemApp;
    }

    @Nullable
    public String getInstalledLabel() {
        return installedLabel;
    }

    public void setInstalledInfo(
            boolean installed,
            boolean frozen,
            boolean systemApp,
            @Nullable String installedLabel
    ) {
        this.installed = installed;
        this.frozen = frozen;
        this.systemApp = systemApp;
        this.installedLabel = installedLabel;
    }

    @NonNull
    public List<SuggestionObject> getSuggestions() {
        return suggestions;
    }

    public void setSuggestions(@NonNull List<SuggestionObject> suggestions) {
        this.suggestions = suggestions;
    }

    @NonNull
    public static String getRemovalRawString(@Removal int removal) {
        switch (removal) {
            case REMOVAL_SAFE:
                return "delete";
            case REMOVAL_REPLACE:
                return "replace";
            case REMOVAL_CAUTION:
                return "caution";
            case REMOVAL_UNSAFE:
            default:
                return "unsafe";
        }
    }

    @Removal
    public static int parseRemoval(@Nullable String raw) {
        if (raw == null) {
            return REMOVAL_CAUTION;
        }
        switch (raw.trim().toLowerCase(java.util.Locale.ROOT)) {
            case "delete":
                return REMOVAL_SAFE;
            case "replace":
                return REMOVAL_REPLACE;
            case "caution":
                return REMOVAL_CAUTION;
            case "unsafe":
            default:
                return REMOVAL_UNSAFE;
        }
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof DebloatObject)) return false;
        DebloatObject that = (DebloatObject) o;
        return removal == that.removal
                && installed == that.installed
                && frozen == that.frozen
                && systemApp == that.systemApp
                && Objects.equals(packageName, that.packageName)
                && Objects.equals(label, that.label)
                && Objects.equals(type, that.type)
                && Objects.equals(description, that.description)
                && Objects.equals(warning, that.warning)
                && Objects.equals(suggestionId, that.suggestionId)
                && Objects.equals(installedLabel, that.installedLabel);
    }

    @Override
    public int hashCode() {
        return Objects.hash(
                packageName,
                label,
                type,
                description,
                removal,
                warning,
                suggestionId,
                installed,
                frozen,
                systemApp,
                installedLabel
        );
    }
}
