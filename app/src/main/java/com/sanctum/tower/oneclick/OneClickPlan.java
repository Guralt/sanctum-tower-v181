package com.sanctum.tower.oneclick;

import androidx.annotation.NonNull;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public final class OneClickPlan {

    @NonNull
    private final OneClickMacroType macroType;
    @NonNull
    private final List<OneClickCandidate> targets;
    private final int excludedWhitelistCount;
    private final int excludedCriticalCount;
    private final int excludedForegroundCount;
    private final int excludedSystemCount;
    private final int excludedSelfCount;
    private final int excludedAlreadyDoneCount;

    public OneClickPlan(
            @NonNull OneClickMacroType macroType,
            @NonNull List<OneClickCandidate> targets,
            int excludedWhitelistCount,
            int excludedCriticalCount,
            int excludedForegroundCount,
            int excludedSystemCount,
            int excludedSelfCount,
            int excludedAlreadyDoneCount
    ) {
        this.macroType = macroType;
        this.targets = Collections.unmodifiableList(new ArrayList<>(targets));
        this.excludedWhitelistCount = excludedWhitelistCount;
        this.excludedCriticalCount = excludedCriticalCount;
        this.excludedForegroundCount = excludedForegroundCount;
        this.excludedSystemCount = excludedSystemCount;
        this.excludedSelfCount = excludedSelfCount;
        this.excludedAlreadyDoneCount = excludedAlreadyDoneCount;
    }

    @NonNull
    public OneClickMacroType getMacroType() {
        return macroType;
    }

    @NonNull
    public List<OneClickCandidate> getTargets() {
        return targets;
    }

    public int getTargetCount() {
        return targets.size();
    }

    public int getExcludedWhitelistCount() {
        return excludedWhitelistCount;
    }

    public int getExcludedCriticalCount() {
        return excludedCriticalCount;
    }

    public int getExcludedForegroundCount() {
        return excludedForegroundCount;
    }

    public int getExcludedSystemCount() {
        return excludedSystemCount;
    }

    public int getExcludedSelfCount() {
        return excludedSelfCount;
    }

    public int getExcludedAlreadyDoneCount() {
        return excludedAlreadyDoneCount;
    }

    public int getOtherExcludedCount() {
        return excludedSystemCount + excludedAlreadyDoneCount;
    }
}
