package com.sanctum.tower.rules;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Objects;

/**
 * Per-component rule model adapted from AppManager's ComponentRule for Sanctum Tower.
 */
public final class ComponentRule {

    public enum Type {
        ACTIVITY,
        RECEIVER,
        SERVICE,
        PROVIDER
    }

    public static final String COMPONENT_BLOCKED = "dis_true";
    public static final String COMPONENT_BLOCKED_IFW = "ifw_true";
    public static final String COMPONENT_ENABLED = "en_true";
    public static final String COMPONENT_TO_BE_UNBLOCKED = "unblocked";

    public static final String COMPONENT_TO_BE_BLOCKED = "dis_false";
    public static final String COMPONENT_TO_BE_BLOCKED_IFW = "ifw_false";
    public static final String COMPONENT_TO_BE_ENABLED = "en_false";

    @NonNull
    public final String packageName;
    @NonNull
    public final String name;
    @NonNull
    public final Type type;
    @NonNull
    private String ruleStatus;

    public ComponentRule(
            @NonNull String packageName,
            @NonNull String name,
            @NonNull Type type,
            @NonNull String ruleStatus
    ) {
        this.packageName = packageName;
        this.name = name;
        this.type = type;
        this.ruleStatus = isValidStatus(ruleStatus) ? ruleStatus : COMPONENT_TO_BE_UNBLOCKED;
    }

    @NonNull
    public String getRuleStatus() {
        return ruleStatus;
    }

    public void setRuleStatus(@NonNull String status) {
        if (isValidStatus(status)) {
            this.ruleStatus = status;
        }
    }

    public boolean isBlocked() {
        return COMPONENT_BLOCKED.equals(ruleStatus)
                || COMPONENT_BLOCKED_IFW.equals(ruleStatus)
                || COMPONENT_TO_BE_BLOCKED.equals(ruleStatus)
                || COMPONENT_TO_BE_BLOCKED_IFW.equals(ruleStatus);
    }

    public boolean isIfw() {
        return COMPONENT_BLOCKED_IFW.equals(ruleStatus)
                || COMPONENT_TO_BE_BLOCKED_IFW.equals(ruleStatus);
    }

    public boolean isPmDisabled() {
        return COMPONENT_BLOCKED.equals(ruleStatus)
                || COMPONENT_TO_BE_BLOCKED.equals(ruleStatus);
    }

    public boolean isEnabledOverride() {
        return COMPONENT_ENABLED.equals(ruleStatus)
                || COMPONENT_TO_BE_ENABLED.equals(ruleStatus);
    }

    public boolean isUnblocked() {
        return COMPONENT_TO_BE_UNBLOCKED.equals(ruleStatus);
    }

    public boolean isPending() {
        return COMPONENT_TO_BE_BLOCKED.equals(ruleStatus)
                || COMPONENT_TO_BE_BLOCKED_IFW.equals(ruleStatus)
                || COMPONENT_TO_BE_ENABLED.equals(ruleStatus)
                || COMPONENT_TO_BE_UNBLOCKED.equals(ruleStatus);
    }

    @NonNull
    public String toCommittedStatus() {
        switch (ruleStatus) {
            case COMPONENT_TO_BE_BLOCKED:
                return COMPONENT_BLOCKED;
            case COMPONENT_TO_BE_BLOCKED_IFW:
                return COMPONENT_BLOCKED_IFW;
            case COMPONENT_TO_BE_ENABLED:
                return COMPONENT_ENABLED;
            default:
                return ruleStatus;
        }
    }

    @NonNull
    public String toPendingStatus() {
        switch (ruleStatus) {
            case COMPONENT_BLOCKED:
                return COMPONENT_TO_BE_BLOCKED;
            case COMPONENT_BLOCKED_IFW:
                return COMPONENT_TO_BE_BLOCKED_IFW;
            case COMPONENT_ENABLED:
                return COMPONENT_TO_BE_ENABLED;
            default:
                return ruleStatus;
        }
    }

    public static boolean isValidStatus(@Nullable String status) {
        return COMPONENT_BLOCKED.equals(status)
                || COMPONENT_BLOCKED_IFW.equals(status)
                || COMPONENT_ENABLED.equals(status)
                || COMPONENT_TO_BE_UNBLOCKED.equals(status)
                || COMPONENT_TO_BE_BLOCKED.equals(status)
                || COMPONENT_TO_BE_BLOCKED_IFW.equals(status)
                || COMPONENT_TO_BE_ENABLED.equals(status);
    }

    @Nullable
    public static Type parseType(@Nullable String raw) {
        if (raw == null) {
            return null;
        }
        switch (raw.trim().toUpperCase(java.util.Locale.ROOT)) {
            case "ACTIVITY":
                return Type.ACTIVITY;
            case "RECEIVER":
                return Type.RECEIVER;
            case "SERVICE":
                return Type.SERVICE;
            case "PROVIDER":
                return Type.PROVIDER;
            default:
                return null;
        }
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof ComponentRule)) return false;
        ComponentRule that = (ComponentRule) o;
        return packageName.equals(that.packageName)
                && name.equals(that.name)
                && type == that.type
                && ruleStatus.equals(that.ruleStatus);
    }

    @Override
    public int hashCode() {
        return Objects.hash(packageName, name, type, ruleStatus);
    }
}
