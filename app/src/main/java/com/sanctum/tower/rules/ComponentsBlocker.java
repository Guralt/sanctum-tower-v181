package com.sanctum.tower.rules;

import android.content.Context;
import android.content.pm.PackageManager;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Per-package component blocking and rule orchestration engine,
 * adapted from AppManager's {@code ComponentsBlocker.java}.
 * <p>
 * Guarantees that Sanctum Tower never blocks its own components and never freezes
 * the target application when blocking or resetting components.
 */
public final class ComponentsBlocker {

    public static final File SYSTEM_RULES_PATH = new File(ComponentUtils.SYSTEM_RULES_DIR);

    private static final Map<String, ComponentsBlocker> INSTANCE_CACHE = new HashMap<>();

    @NonNull
    private final Context appContext;
    @NonNull
    private final String packageName;
    private final int userId;
    @NonNull
    private final Map<String, ComponentRule> ruleMap = new LinkedHashMap<>();

    private ComponentsBlocker(@NonNull Context context, @NonNull String packageName, int userId) {
        this.appContext = context.getApplicationContext();
        this.packageName = packageName;
        this.userId = userId;
        reloadFromDisk();
    }

    @NonNull
    private static String cacheKey(@NonNull String packageName, int userId) {
        return userId + ":" + packageName;
    }

    @NonNull
    public static synchronized ComponentsBlocker getInstance(
            @NonNull Context context,
            @NonNull String packageName,
            int userId
    ) {
        String key = cacheKey(packageName, userId);
        ComponentsBlocker existing = INSTANCE_CACHE.get(key);
        if (existing != null) {
            return existing;
        }
        ComponentsBlocker created = new ComponentsBlocker(context, packageName, userId);
        INSTANCE_CACHE.put(key, created);
        return created;
    }

    @NonNull
    public static synchronized ComponentsBlocker getMutableInstance(
            @NonNull Context context,
            @NonNull String packageName,
            int userId
    ) {
        ComponentsBlocker blocker = getInstance(context, packageName, userId);
        blocker.reloadFromDisk();
        return blocker;
    }

    public synchronized void reloadFromDisk() {
        ruleMap.clear();
        List<ComponentRule> loaded = RulesRepository.loadRules(appContext, userId, packageName);
        for (ComponentRule rule : loaded) {
            ruleMap.put(rule.name, rule);
        }
    }

    @NonNull
    public String getPackageName() {
        return packageName;
    }

    public int getUserId() {
        return userId;
    }

    public synchronized void addComponent(
            @NonNull String componentName,
            @NonNull ComponentRule.Type type,
            @NonNull String status
    ) {
        if (appContext.getPackageName().equals(packageName)) {
            return;
        }
        if (!ComponentUtils.isValidComponentName(componentName)) {
            return;
        }
        if (ComponentRule.COMPONENT_TO_BE_UNBLOCKED.equals(status)) {
            removeComponent(componentName, type);
            return;
        }
        ruleMap.put(componentName, new ComponentRule(packageName, componentName, type, status));
    }

    public synchronized void removeComponent(@NonNull String componentName) {
        ComponentRule existing = ruleMap.get(componentName);
        if (existing != null) {
            existing.setRuleStatus(ComponentRule.COMPONENT_TO_BE_UNBLOCKED);
        }
    }

    public synchronized void removeComponent(
            @NonNull String componentName,
            @NonNull ComponentRule.Type type
    ) {
        ComponentRule existing = ruleMap.get(componentName);
        if (existing != null) {
            existing.setRuleStatus(ComponentRule.COMPONENT_TO_BE_UNBLOCKED);
        } else {
            ruleMap.put(
                    componentName,
                    new ComponentRule(packageName, componentName, type, ComponentRule.COMPONENT_TO_BE_UNBLOCKED)
            );
        }
    }

    public synchronized void deleteComponent(@NonNull String componentName) {
        ruleMap.remove(componentName);
    }

    public synchronized boolean isComponentBlocked(@NonNull String componentName) {
        ComponentRule rule = ruleMap.get(componentName);
        return rule != null && rule.isBlocked();
    }

    @Nullable
    public synchronized ComponentRule getRule(@NonNull String componentName) {
        return ruleMap.get(componentName);
    }

    @NonNull
    public synchronized List<ComponentRule> getAllRules() {
        return Collections.unmodifiableList(new ArrayList<>(ruleMap.values()));
    }

    public synchronized int ruleCount() {
        int count = 0;
        for (ComponentRule rule : ruleMap.values()) {
            if (!rule.isUnblocked()) {
                count++;
            }
        }
        return count;
    }

    /**
     * Merges live OS IFW rules into the local store when rules were placed externally or synced.
     */
    public synchronized void syncWithLiveIfw(@NonNull Map<String, ComponentRule.Type> liveIfwRules) {
        if (liveIfwRules.isEmpty()) {
            return;
        }
        boolean changed = false;
        for (Map.Entry<String, ComponentRule.Type> entry : liveIfwRules.entrySet()) {
            ComponentRule existing = ruleMap.get(entry.getKey());
            if (existing == null) {
                ruleMap.put(
                        entry.getKey(),
                        new ComponentRule(packageName, entry.getKey(), entry.getValue(), ComponentRule.COMPONENT_BLOCKED_IFW)
                );
                changed = true;
            }
        }
        if (changed) {
            RulesRepository.saveRules(appContext, userId, packageName, new ArrayList<>(ruleMap.values()));
        }
    }

    public synchronized void commitToDisk() {
        RulesRepository.saveRules(appContext, userId, packageName, new ArrayList<>(ruleMap.values()));
    }

    /**
     * Applies a single component state change FIRST through the active backend, verifies read-back,
     * and persists the rule ONLY if application succeeded. On failure, nothing is persisted and
     * existing rules remain untouched.
     */
    public synchronized boolean applySingleComponentRule(
            @NonNull String componentName,
            @NonNull ComponentRule.Type type,
            @NonNull String targetOrPendingStatus,
            boolean isRoot,
            @NonNull RulesBackend backend
    ) {
        if (appContext.getPackageName().equals(packageName)
                || !ComponentUtils.isValidComponentName(componentName)) {
            return false;
        }

        if (ComponentRule.COMPONENT_TO_BE_UNBLOCKED.equals(targetOrPendingStatus)) {
            return restoreComponentToDefault(componentName, isRoot, backend);
        }

        if (!backend.canModifyComponentType(type)) {
            return false;
        }

        String normalized = targetOrPendingStatus;
        if (ComponentRule.COMPONENT_BLOCKED_IFW.equals(normalized)) {
            normalized = ComponentRule.COMPONENT_TO_BE_BLOCKED_IFW;
        } else if (ComponentRule.COMPONENT_BLOCKED.equals(normalized)) {
            normalized = ComponentRule.COMPONENT_TO_BE_BLOCKED;
        } else if (ComponentRule.COMPONENT_ENABLED.equals(normalized)) {
            normalized = ComponentRule.COMPONENT_TO_BE_ENABLED;
        }

        if (ComponentRule.COMPONENT_TO_BE_BLOCKED_IFW.equals(normalized)) {
            if (type == ComponentRule.Type.PROVIDER) {
                normalized = ComponentRule.COMPONENT_TO_BE_BLOCKED;
            } else {
                if (!isRoot || !backend.canUseIfw()) {
                    return false;
                }
                if (!applySingleIfwRule(componentName, type, backend)) {
                    return false;
                }
                int pmState = backend.getPmComponentState(packageName, componentName);
                if ((pmState == PackageManager.COMPONENT_ENABLED_STATE_DISABLED
                        || pmState == PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER)
                        && backend.canUsePm()) {
                    backend.setPmComponentState(
                            packageName,
                            componentName,
                            PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
                    );
                }
                ruleMap.put(
                        componentName,
                        new ComponentRule(packageName, componentName, type, ComponentRule.COMPONENT_BLOCKED_IFW)
                );
                RulesRepository.saveRules(appContext, userId, packageName, new ArrayList<>(ruleMap.values()));
                return true;
            }
        }

        if (ComponentRule.COMPONENT_TO_BE_BLOCKED.equals(normalized)) {
            if (!backend.canUsePm() || !setPmDisabled(componentName, backend)) {
                return false;
            }
            int actualState = backend.getPmComponentState(packageName, componentName);
            boolean verifiedDisabled = actualState == PackageManager.COMPONENT_ENABLED_STATE_DISABLED
                    || actualState == PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER;
            if (!verifiedDisabled) {
                return false;
            }
            if (isRoot && backend.canUseIfw()) {
                removeComponentFromIfwIfPresent(componentName, backend);
            }
            ruleMap.put(
                    componentName,
                    new ComponentRule(packageName, componentName, type, ComponentRule.COMPONENT_BLOCKED)
            );
            RulesRepository.saveRules(appContext, userId, packageName, new ArrayList<>(ruleMap.values()));
            return true;
        }

        if (ComponentRule.COMPONENT_TO_BE_ENABLED.equals(normalized)) {
            if (!backend.canUsePm()
                    || !backend.setPmComponentState(
                            packageName,
                            componentName,
                            PackageManager.COMPONENT_ENABLED_STATE_ENABLED)) {
                return false;
            }
            if (backend.getPmComponentState(packageName, componentName)
                    != PackageManager.COMPONENT_ENABLED_STATE_ENABLED) {
                return false;
            }
            if (isRoot && backend.canUseIfw()) {
                removeComponentFromIfwIfPresent(componentName, backend);
            }
            ruleMap.put(
                    componentName,
                    new ComponentRule(packageName, componentName, type, ComponentRule.COMPONENT_ENABLED)
            );
            RulesRepository.saveRules(appContext, userId, packageName, new ArrayList<>(ruleMap.values()));
            return true;
        }

        return false;
    }

    private boolean restoreComponentToDefault(
            @NonNull String componentName,
            boolean isRoot,
            @NonNull RulesBackend backend
    ) {
        ComponentRule existing = ruleMap.get(componentName);
        if (isRoot && backend.canUseIfw()) {
            if (!removeComponentFromIfwIfPresent(componentName, backend)) {
                return false;
            }
        } else if (existing != null && ComponentRule.COMPONENT_BLOCKED_IFW.equals(existing.getRuleStatus())) {
            // Live IFW block cannot be removed without root/IFW access
            return false;
        }

        int currentPm = backend.getPmComponentState(packageName, componentName);
        if (currentPm != PackageManager.COMPONENT_ENABLED_STATE_DEFAULT) {
            if (!backend.canUsePm()
                    || !backend.setPmComponentState(
                            packageName,
                            componentName,
                            PackageManager.COMPONENT_ENABLED_STATE_DEFAULT)) {
                return false;
            }
            if (backend.getPmComponentState(packageName, componentName)
                    != PackageManager.COMPONENT_ENABLED_STATE_DEFAULT) {
                return false;
            }
        }

        ruleMap.remove(componentName);
        RulesRepository.saveRules(appContext, userId, packageName, new ArrayList<>(ruleMap.values()));
        return true;
    }

    public synchronized boolean deleteStaleRule(@NonNull String componentName) {
        if (ruleMap.remove(componentName) != null) {
            RulesRepository.saveRules(appContext, userId, packageName, new ArrayList<>(ruleMap.values()));
            return true;
        }
        return false;
    }

    private boolean applySingleIfwRule(
            @NonNull String componentName,
            @NonNull ComponentRule.Type type,
            @NonNull RulesBackend backend
    ) {
        Map<String, ComponentRule.Type> desiredIfw =
                new LinkedHashMap<>(ComponentUtils.getIFWRulesForPackage(packageName, backend));
        for (ComponentRule rule : ruleMap.values()) {
            if (ComponentRule.COMPONENT_BLOCKED_IFW.equals(rule.getRuleStatus())
                    && rule.type != ComponentRule.Type.PROVIDER
                    && !desiredIfw.containsKey(rule.name)) {
                desiredIfw.put(rule.name, rule.type);
            }
        }
        desiredIfw.put(componentName, type);
        List<ComponentRule> ifwList = new ArrayList<>(desiredIfw.size());
        for (Map.Entry<String, ComponentRule.Type> e : desiredIfw.entrySet()) {
            ifwList.add(new ComponentRule(packageName, e.getKey(), e.getValue(), ComponentRule.COMPONENT_BLOCKED_IFW));
        }
        String ifwPath = ComponentUtils.getIfwFilePath(packageName);
        String xml = ComponentUtils.buildIFWRulesXml(packageName, ifwList);
        if (!backend.writeIfwFile(ifwPath, xml)) {
            return false;
        }
        Map<String, ComponentRule.Type> verified = ComponentUtils.getIFWRulesForPackage(packageName, backend);
        return verified.containsKey(componentName);
    }

    private boolean removeComponentFromIfwIfPresent(
            @NonNull String componentName,
            @NonNull RulesBackend backend
    ) {
        Map<String, ComponentRule.Type> liveIfw = ComponentUtils.getIFWRulesForPackage(packageName, backend);
        if (!liveIfw.containsKey(componentName)) {
            return true;
        }
        String ifwPath = ComponentUtils.getIfwFilePath(packageName);
        Map<String, ComponentRule.Type> remaining = new LinkedHashMap<>(liveIfw);
        remaining.remove(componentName);
        if (remaining.isEmpty()) {
            if (!backend.deleteIfwFile(ifwPath)) {
                return false;
            }
            String afterDelete = backend.readIfwFile(ifwPath);
            return afterDelete == null || afterDelete.trim().isEmpty();
        }
        List<ComponentRule> ifwList = new ArrayList<>(remaining.size());
        for (Map.Entry<String, ComponentRule.Type> e : remaining.entrySet()) {
            ifwList.add(new ComponentRule(packageName, e.getKey(), e.getValue(), ComponentRule.COMPONENT_BLOCKED_IFW));
        }
        String xml = ComponentUtils.buildIFWRulesXml(packageName, ifwList);
        if (!backend.writeIfwFile(ifwPath, xml)) {
            return false;
        }
        Map<String, ComponentRule.Type> verified = ComponentUtils.getIFWRulesForPackage(packageName, backend);
        return !verified.containsKey(componentName);
    }

    /**
     * Applies pending and active rules to the system via Tier 1 (PM) and/or Tier 2 (IFW),
     * verifies IFW and PM read-back, and persists ONLY successfully committed rules.
     */
    public synchronized boolean applyRules(boolean isRoot, @NonNull RulesBackend backend) {
        if (appContext.getPackageName().equals(packageName)) {
            return false;
        }
        boolean allSucceeded = true;
        List<ComponentRule> ifwRulesToWrite = new ArrayList<>();
        List<String> keysToRemove = new ArrayList<>();
        Set<String> expectedIfwNames = new LinkedHashSet<>();

        for (Map.Entry<String, ComponentRule> entry : ruleMap.entrySet()) {
            String componentName = entry.getKey();
            ComponentRule rule = entry.getValue();
            String status = rule.getRuleStatus();

            if (ComponentRule.COMPONENT_TO_BE_BLOCKED_IFW.equals(status)
                    || ComponentRule.COMPONENT_BLOCKED_IFW.equals(status)) {
                if (rule.type == ComponentRule.Type.PROVIDER) {
                    // Android IFW does not support ContentProviders; enforce via Tier 1 PM disable.
                    if (backend.canUsePm()
                            && backend.canModifyComponentType(rule.type)
                            && setPmDisabled(componentName, backend)
                            && isPmDisabledState(backend.getPmComponentState(packageName, componentName))) {
                        rule.setRuleStatus(ComponentRule.COMPONENT_BLOCKED);
                    } else {
                        allSucceeded = false;
                        if (ComponentRule.COMPONENT_TO_BE_BLOCKED_IFW.equals(status)) {
                            keysToRemove.add(componentName);
                        }
                    }
                } else if (isRoot && backend.canUseIfw() && backend.canModifyComponentType(rule.type)) {
                    // Ensure PM is not conflicting when moving to IFW stealth block.
                    int pmState = backend.getPmComponentState(packageName, componentName);
                    if (pmState == PackageManager.COMPONENT_ENABLED_STATE_DISABLED
                            || pmState == PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER) {
                        if (backend.canUsePm()) {
                            backend.setPmComponentState(
                                    packageName,
                                    componentName,
                                    PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
                            );
                        }
                    }
                    ifwRulesToWrite.add(rule);
                    expectedIfwNames.add(componentName);
                } else {
                    allSucceeded = false;
                    if (ComponentRule.COMPONENT_TO_BE_BLOCKED_IFW.equals(status)) {
                        keysToRemove.add(componentName);
                    }
                }
            } else if (ComponentRule.COMPONENT_TO_BE_BLOCKED.equals(status)
                    || ComponentRule.COMPONENT_BLOCKED.equals(status)) {
                if (backend.canUsePm()
                        && backend.canModifyComponentType(rule.type)
                        && setPmDisabled(componentName, backend)
                        && isPmDisabledState(backend.getPmComponentState(packageName, componentName))) {
                    rule.setRuleStatus(ComponentRule.COMPONENT_BLOCKED);
                } else {
                    allSucceeded = false;
                    if (ComponentRule.COMPONENT_TO_BE_BLOCKED.equals(status)) {
                        keysToRemove.add(componentName);
                    }
                }
            } else if (ComponentRule.COMPONENT_TO_BE_ENABLED.equals(status)
                    || ComponentRule.COMPONENT_ENABLED.equals(status)) {
                if (backend.canUsePm()
                        && backend.canModifyComponentType(rule.type)
                        && backend.setPmComponentState(
                                packageName,
                                componentName,
                                PackageManager.COMPONENT_ENABLED_STATE_ENABLED)
                        && backend.getPmComponentState(packageName, componentName)
                                == PackageManager.COMPONENT_ENABLED_STATE_ENABLED) {
                    rule.setRuleStatus(ComponentRule.COMPONENT_ENABLED);
                } else {
                    allSucceeded = false;
                    if (ComponentRule.COMPONENT_TO_BE_ENABLED.equals(status)) {
                        keysToRemove.add(componentName);
                    }
                }
            } else if (ComponentRule.COMPONENT_TO_BE_UNBLOCKED.equals(status)) {
                int currentPm = backend.getPmComponentState(packageName, componentName);
                boolean pmResetOk = true;
                if (currentPm != PackageManager.COMPONENT_ENABLED_STATE_DEFAULT) {
                    pmResetOk = backend.canUsePm()
                            && backend.setPmComponentState(
                                    packageName,
                                    componentName,
                                    PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
                            )
                            && backend.getPmComponentState(packageName, componentName)
                                    == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT;
                }
                if (pmResetOk) {
                    keysToRemove.add(componentName);
                } else {
                    allSucceeded = false;
                }
            }
        }

        if (isRoot && backend.canUseIfw()) {
            String ifwPath = ComponentUtils.getIfwFilePath(packageName);
            if (!ifwRulesToWrite.isEmpty()) {
                String xml = ComponentUtils.buildIFWRulesXml(packageName, ifwRulesToWrite);
                if (backend.writeIfwFile(ifwPath, xml)) {
                    // Read-back confirmation
                    Map<String, ComponentRule.Type> verified =
                            ComponentUtils.getIFWRulesForPackage(packageName, backend);
                    for (ComponentRule ifwRule : ifwRulesToWrite) {
                        if (verified.containsKey(ifwRule.name)) {
                            ifwRule.setRuleStatus(ComponentRule.COMPONENT_BLOCKED_IFW);
                        } else {
                            allSucceeded = false;
                            if (ComponentRule.COMPONENT_TO_BE_BLOCKED_IFW.equals(ifwRule.getRuleStatus())) {
                                keysToRemove.add(ifwRule.name);
                            }
                        }
                    }
                    for (String name : expectedIfwNames) {
                        if (!verified.containsKey(name)) {
                            allSucceeded = false;
                        }
                    }
                } else {
                    allSucceeded = false;
                    for (ComponentRule ifwRule : ifwRulesToWrite) {
                        if (ComponentRule.COMPONENT_TO_BE_BLOCKED_IFW.equals(ifwRule.getRuleStatus())) {
                            keysToRemove.add(ifwRule.name);
                        }
                    }
                }
            } else {
                String existingXml = backend.readIfwFile(ifwPath);
                if (existingXml != null) {
                    if (backend.deleteIfwFile(ifwPath)) {
                        String afterDelete = backend.readIfwFile(ifwPath);
                        if (afterDelete != null && !afterDelete.trim().isEmpty()) {
                            allSucceeded = false;
                        }
                    } else {
                        allSucceeded = false;
                    }
                }
            }
        }

        for (String removed : keysToRemove) {
            if (isRoot && backend.canUseIfw()) {
                Map<String, ComponentRule.Type> verified =
                        ComponentUtils.getIFWRulesForPackage(packageName, backend);
                if (!verified.containsKey(removed)) {
                    ruleMap.remove(removed);
                } else {
                    allSucceeded = false;
                }
            } else {
                ruleMap.remove(removed);
            }
        }

        RulesRepository.saveRules(appContext, userId, packageName, new ArrayList<>(ruleMap.values()));
        return allSucceeded;
    }

    private static boolean isPmDisabledState(int pmState) {
        return pmState == PackageManager.COMPONENT_ENABLED_STATE_DISABLED
                || pmState == PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER;
    }

    private boolean setPmDisabled(@NonNull String componentName, @NonNull RulesBackend backend) {
        if (backend.setPmComponentState(
                packageName,
                componentName,
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED)) {
            return true;
        }
        if (!backend.isRoot()) {
            return backend.setPmComponentState(
                    packageName,
                    componentName,
                    PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER
            );
        }
        return false;
    }

    /**
     * Unconditional recovery path: restores every modified/disabled component of the package
     * back to {@code COMPONENT_ENABLED_STATE_DEFAULT} via PackageManager, deletes the package's
     * Intent Firewall XML file if root is active, and clears all persisted rules.
     * Safe to invoke even if the target application crashes immediately on launch.
     */
    public synchronized boolean resetAllComponents(
            @NonNull List<ComponentRule> allPackageComponents,
            @NonNull RulesBackend backend
    ) {
        if (appContext.getPackageName().equals(packageName)) {
            return false;
        }
        boolean allSucceeded = true;

        Set<String> candidateComponents = new LinkedHashSet<>(ruleMap.keySet());
        for (ComponentRule entry : allPackageComponents) {
            if (ComponentUtils.isValidComponentName(entry.name)) {
                candidateComponents.add(entry.name);
            }
        }

        for (String componentName : candidateComponents) {
            int state = backend.getPmComponentState(packageName, componentName);
            ComponentRule rule = ruleMap.get(componentName);
            boolean needsPmReset = state != PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
                    || (rule != null && (rule.isPmDisabled() || rule.isEnabledOverride()));
            if (needsPmReset) {
                if (!backend.canUsePm()
                        || !backend.setPmComponentState(
                                packageName,
                                componentName,
                                PackageManager.COMPONENT_ENABLED_STATE_DEFAULT)) {
                    allSucceeded = false;
                }
            }
        }

        if (backend.canUseIfw()) {
            String ifwPath = ComponentUtils.getIfwFilePath(packageName);
            String existingXml = backend.readIfwFile(ifwPath);
            if (existingXml != null) {
                if (backend.deleteIfwFile(ifwPath)) {
                    String verifyGone = backend.readIfwFile(ifwPath);
                    if (verifyGone != null && !verifyGone.trim().isEmpty()) {
                        allSucceeded = false;
                    }
                } else {
                    allSucceeded = false;
                }
            }
        }

        if (allSucceeded) {
            ruleMap.clear();
            RulesRepository.deleteRules(appContext, userId, packageName);
        } else {
            // Re-sync remaining state so failed entries are not forgotten
            reloadFromDisk();
        }
        return allSucceeded;
    }

    /**
     * Re-applies all persisted rules across all packages for the given user.
     * Returns the number of packages that had failures (0 means every package succeeded).
     */
    public static int applyAllRules(
            @NonNull Context context,
            int userId,
            boolean isRoot,
            @NonNull RulesBackend backend
    ) {
        List<String> packages = RulesRepository.listPackagesWithRules(context, userId);
        int failures = 0;
        for (String pkg : packages) {
            if (context.getPackageName().equals(pkg)) {
                continue;
            }
            ComponentsBlocker blocker = getMutableInstance(context, pkg, userId);
            if (blocker.ruleCount() == 0) {
                continue;
            }
            for (ComponentRule rule : blocker.getAllRules()) {
                rule.setRuleStatus(rule.toPendingStatus());
            }
            if (!blocker.applyRules(isRoot, backend)) {
                failures++;
            }
        }
        return failures;
    }
}
