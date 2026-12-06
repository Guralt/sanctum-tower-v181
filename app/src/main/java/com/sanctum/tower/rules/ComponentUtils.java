package com.sanctum.tower.rules;

import android.util.Xml;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.xmlpull.v1.XmlPullParser;

import java.io.StringReader;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Intent Firewall (IFW) XML generator/reader and identifier utilities
 * modeled after AppManager's ComponentUtils.java.
 */
public final class ComponentUtils {

    public static final String SYSTEM_RULES_DIR = "/data/system/ifw";

    private static final Pattern VALID_PACKAGE_PATTERN = Pattern.compile("^[a-zA-Z0-9._]+$");
    private static final Pattern VALID_COMPONENT_PATTERN = Pattern.compile("^[a-zA-Z0-9._$]+$");

    private ComponentUtils() {
    }

    public static boolean isValidPackageName(@Nullable String packageName) {
        return packageName != null
                && !packageName.isEmpty()
                && !packageName.contains("..")
                && VALID_PACKAGE_PATTERN.matcher(packageName).matches();
    }

    public static boolean isValidComponentName(@Nullable String className) {
        return className != null
                && !className.isEmpty()
                && !className.contains("..")
                && VALID_COMPONENT_PATTERN.matcher(className).matches();
    }

    @NonNull
    public static String getIfwFilePath(@NonNull String packageName) {
        if (!isValidPackageName(packageName)) {
            throw new IllegalArgumentException("Invalid package name: " + packageName);
        }
        return SYSTEM_RULES_DIR + "/" + packageName + ".xml";
    }

    /**
     * Reads active Intent Firewall rules from {@code /data/system/ifw/<packageName>.xml}.
     * Mirrors AppManager's {@code ComponentUtils.getIFWRulesForPackage}.
     */
    @NonNull
    public static Map<String, ComponentRule.Type> getIFWRulesForPackage(
            @NonNull String packageName,
            @NonNull RulesBackend backend
    ) {
        if (!isValidPackageName(packageName) || !backend.canUseIfw()) {
            return Collections.emptyMap();
        }
        String xml = backend.readIfwFile(getIfwFilePath(packageName));
        if (xml == null || xml.trim().isEmpty()) {
            return Collections.emptyMap();
        }
        return parseIFWRulesXml(packageName, xml);
    }

    @NonNull
    public static Map<String, ComponentRule.Type> parseIFWRulesXml(
            @NonNull String packageName,
            @NonNull String xmlContent
    ) {
        Map<String, ComponentRule.Type> result = new LinkedHashMap<>();
        try {
            XmlPullParser parser = Xml.newPullParser();
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false);
            parser.setInput(new StringReader(xmlContent));

            ComponentRule.Type activeType = null;
            int eventType = parser.getEventType();
            while (eventType != XmlPullParser.END_DOCUMENT) {
                if (eventType == XmlPullParser.START_TAG) {
                    String tag = parser.getName();
                    if ("activity".equals(tag)) {
                        activeType = isBlockingRuleTag(parser) ? ComponentRule.Type.ACTIVITY : null;
                    } else if ("broadcast".equals(tag)) {
                        activeType = isBlockingRuleTag(parser) ? ComponentRule.Type.RECEIVER : null;
                    } else if ("service".equals(tag)) {
                        activeType = isBlockingRuleTag(parser) ? ComponentRule.Type.SERVICE : null;
                    } else if ("component-filter".equals(tag) && activeType != null) {
                        String filterName = parser.getAttributeValue(null, "name");
                        if (filterName != null && !filterName.isEmpty()) {
                            String[] parts = filterName.split("/", 2);
                            if (parts.length == 2 && packageName.equals(parts[0])) {
                                String cls = parts[1];
                                if (cls.startsWith(".")) {
                                    cls = packageName + cls;
                                }
                                if (isValidComponentName(cls)) {
                                    result.put(cls, activeType);
                                }
                            }
                        }
                    }
                } else if (eventType == XmlPullParser.END_TAG) {
                    String tag = parser.getName();
                    if ("activity".equals(tag) || "broadcast".equals(tag) || "service".equals(tag)) {
                        activeType = null;
                    }
                }
                eventType = parser.next();
            }
        } catch (Throwable ignored) {
            return Collections.emptyMap();
        }
        return result;
    }

    private static boolean isBlockingRuleTag(@NonNull XmlPullParser parser) {
        String blockAttr = parser.getAttributeValue(null, "block");
        return blockAttr == null || !"false".equalsIgnoreCase(blockAttr.trim());
    }

    /**
     * Serializes IFW rules for a package into Android Intent Firewall {@code <rules>} XML.
     * ContentProviders are skipped because Android's IFW does not support providers.
     */
    @NonNull
    public static String buildIFWRulesXml(
            @NonNull String packageName,
            @NonNull List<ComponentRule> ifwRules
    ) {
        List<ComponentRule> activities = new ArrayList<>();
        List<ComponentRule> receivers = new ArrayList<>();
        List<ComponentRule> services = new ArrayList<>();

        for (ComponentRule rule : ifwRules) {
            if (!packageName.equals(rule.packageName) || !isValidComponentName(rule.name)) {
                continue;
            }
            switch (rule.type) {
                case ACTIVITY:
                    activities.add(rule);
                    break;
                case RECEIVER:
                    receivers.add(rule);
                    break;
                case SERVICE:
                    services.add(rule);
                    break;
                case PROVIDER:
                    break;
            }
        }

        Comparator<ComponentRule> byName = (a, b) -> a.name.compareTo(b.name);
        Collections.sort(activities, byName);
        Collections.sort(receivers, byName);
        Collections.sort(services, byName);

        StringBuilder sb = new StringBuilder();
        sb.append("<rules>\n");
        appendRuleSection(sb, "activity", packageName, activities);
        appendRuleSection(sb, "broadcast", packageName, receivers);
        appendRuleSection(sb, "service", packageName, services);
        sb.append("</rules>\n");
        return sb.toString();
    }

    private static void appendRuleSection(
            @NonNull StringBuilder sb,
            @NonNull String tagName,
            @NonNull String packageName,
            @NonNull List<ComponentRule> rules
    ) {
        if (rules.isEmpty()) {
            return;
        }
        sb.append("  <").append(tagName).append(" block=\"true\" log=\"false\">\n");
        for (ComponentRule rule : rules) {
            String filter = escapeXmlAttr(packageName + "/" + rule.name);
            sb.append("    <component-filter name=\"").append(filter).append("\" />\n");
        }
        sb.append("  </").append(tagName).append(">\n");
    }

    @NonNull
    private static String escapeXmlAttr(@NonNull String raw) {
        return raw.replace("&", "&amp;")
                .replace("\"", "&quot;")
                .replace("<", "&lt;")
                .replace(">", "&gt;");
    }
}
