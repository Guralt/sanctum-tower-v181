package com.sanctum.tower.debloat;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Objects;

/**
 * Replacement suggestion entry mapped from bundled {@code assets/suggestions.json},
 * mirroring AppManager's {@code SuggestionObject} without external URL actions.
 */
public class SuggestionObject {

    @NonNull
    public final String id;

    @Nullable
    public final String packageName;

    @NonNull
    public final String label;

    @Nullable
    public final String reason;

    public SuggestionObject(
            @NonNull String id,
            @Nullable String packageName,
            @NonNull String label,
            @Nullable String reason
    ) {
        this.id = id;
        this.packageName = packageName;
        this.label = label;
        this.reason = reason;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof SuggestionObject)) return false;
        SuggestionObject that = (SuggestionObject) o;
        return Objects.equals(id, that.id)
                && Objects.equals(packageName, that.packageName)
                && Objects.equals(label, that.label)
                && Objects.equals(reason, that.reason);
    }

    @Override
    public int hashCode() {
        return Objects.hash(id, packageName, label, reason);
    }
}
