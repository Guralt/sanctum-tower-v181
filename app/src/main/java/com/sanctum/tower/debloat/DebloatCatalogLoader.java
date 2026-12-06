package com.sanctum.tower.debloat;

import android.content.Context;
import android.os.Build;
import android.util.JsonReader;
import android.util.JsonToken;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Offline streaming JSON loader and OEM matcher for {@code assets/debloat.json}
 * and {@code assets/suggestions.json}. Uses built-in {@link JsonReader} (no Gson)
 * and strips all external URLs from display text.
 */
public final class DebloatCatalogLoader {

    public static final String PROFILE_ALL_ID = "ALL";

    private static final String ASSET_DEBLOAT = "debloat.json";
    private static final String ASSET_SUGGESTIONS = "suggestions.json";
    private static final Pattern URL_PATTERN = Pattern.compile("https?://\\S+");

    public static final class ManufacturerProfile {
        @NonNull
        public final String id;
        @NonNull
        public final String displayName;
        @NonNull
        public final String[] matchTokens;

        public ManufacturerProfile(
                @NonNull String id,
                @NonNull String displayName,
                @NonNull String[] matchTokens
        ) {
            this.id = id;
            this.displayName = displayName;
            this.matchTokens = matchTokens;
        }

        public boolean isAll() {
            return PROFILE_ALL_ID.equals(id);
        }
    }

    private static final List<ManufacturerProfile> BUILT_IN_PROFILES;

    static {
        List<ManufacturerProfile> list = new ArrayList<>();
        list.add(new ManufacturerProfile("SAMSUNG", "Samsung", new String[]{
                "samsung", "com.sec.", "knox", "bixby", "samsungapps", "samsungpass", "smartthings"
        }));
        list.add(new ManufacturerProfile("XIAOMI", "Xiaomi / MIUI / HyperOS", new String[]{
                "xiaomi", "miui", "com.mi.", "hyperos", "redmi", "poco", "mipay", "micloud"
        }));
        list.add(new ManufacturerProfile("GOOGLE", "Google / Pixel", new String[]{
                "pixel", "com.google.android.apps.pixel", "com.google.android.pixel",
                "com.google.android.as", "com.google.android.turbo", "dreamliner"
        }));
        list.add(new ManufacturerProfile("OPPO", "Oppo / Realme / ColorOS", new String[]{
                "oppo", "coloros", "com.oplus.", "heytap", "realme", "nearme", "finhell"
        }));
        list.add(new ManufacturerProfile("ONEPLUS", "OnePlus / OxygenOS", new String[]{
                "oneplus", "com.oplus.", "heytap", "oxygen", "oemif"
        }));
        list.add(new ManufacturerProfile("VIVO", "Vivo / iQOO / BBK", new String[]{
                "vivo", "com.bbk.", "iqoo", "funtouch", "originos"
        }));
        list.add(new ManufacturerProfile("HUAWEI", "Huawei / Honor", new String[]{
                "huawei", "honor", "hicloud", "hisuite", "emui", "hihonor"
        }));
        list.add(new ManufacturerProfile("MOTOROLA", "Motorola", new String[]{
                "motorola", "com.lenovo.lsf.user", "moto"
        }));
        list.add(new ManufacturerProfile("LG", "LG", new String[]{
                "com.lge.", "lgmobile", "lge"
        }));
        list.add(new ManufacturerProfile("ASUS", "ASUS", new String[]{
                "com.asus.", "asus"
        }));
        list.add(new ManufacturerProfile("SONY", "Sony", new String[]{
                "com.sony", "sonymobile", "sonyericsson", "xperia"
        }));
        list.add(new ManufacturerProfile("NOTHING", "Nothing", new String[]{
                "com.nothing.", "nothing"
        }));
        list.add(new ManufacturerProfile("ZTE", "ZTE / Nubia", new String[]{
                "com.zte.", "nubia", "zteremote"
        }));
        list.add(new ManufacturerProfile("LENOVO", "Lenovo / ZUI", new String[]{
                "lenovo", "com.zui."
        }));
        list.add(new ManufacturerProfile("TCL", "TCL / Alcatel", new String[]{
                "com.tcl.", "com.tct.", "alcatel"
        }));
        list.add(new ManufacturerProfile("MEIZU", "Meizu / Flyme", new String[]{
                "meizu", "flyme"
        }));
        list.add(new ManufacturerProfile("TRANSSION", "Transsion (Tecno / Infinix)", new String[]{
                "transsion", "tecno", "infinix", "itel"
        }));
        BUILT_IN_PROFILES = Collections.unmodifiableList(list);
    }

    private static List<DebloatObject> cachedCatalog;
    private static final Object CACHE_LOCK = new Object();

    private DebloatCatalogLoader() {
    }

    @NonNull
    public static List<ManufacturerProfile> getAvailableProfiles(@NonNull String allLabel) {
        List<ManufacturerProfile> profiles = new ArrayList<>(BUILT_IN_PROFILES.size() + 2);
        profiles.add(new ManufacturerProfile(PROFILE_ALL_ID, allLabel, new String[0]));

        String deviceManufacturer = Build.MANUFACTURER == null ? "" : Build.MANUFACTURER.trim();
        ManufacturerProfile matchedDevice = resolveDeviceProfile(deviceManufacturer);
        if (!deviceManufacturer.isEmpty() && matchedDevice == null) {
            String token = deviceManufacturer.toLowerCase(Locale.ROOT);
            profiles.add(new ManufacturerProfile(
                    "DEVICE_" + deviceManufacturer.toUpperCase(Locale.ROOT),
                    deviceManufacturer,
                    new String[]{token}
            ));
        }

        profiles.addAll(BUILT_IN_PROFILES);
        return profiles;
    }

    @NonNull
    public static String getDefaultProfileId() {
        String raw = Build.MANUFACTURER == null ? "" : Build.MANUFACTURER.trim();
        if (raw.isEmpty()) {
            return PROFILE_ALL_ID;
        }
        ManufacturerProfile matched = resolveDeviceProfile(raw);
        if (matched != null) {
            return matched.id;
        }
        return "DEVICE_" + raw.toUpperCase(Locale.ROOT);
    }

    @Nullable
    public static ManufacturerProfile resolveDeviceProfile(@Nullable String manufacturer) {
        if (manufacturer == null || manufacturer.trim().isEmpty()) {
            return null;
        }
        String m = manufacturer.trim().toLowerCase(Locale.ROOT);
        if (m.contains("samsung")) return findBuiltIn("SAMSUNG");
        if (m.contains("xiaomi") || m.contains("redmi") || m.contains("poco")) return findBuiltIn("XIAOMI");
        if (m.contains("google")) return findBuiltIn("GOOGLE");
        if (m.contains("oppo") || m.contains("realme")) return findBuiltIn("OPPO");
        if (m.contains("oneplus")) return findBuiltIn("ONEPLUS");
        if (m.contains("vivo") || m.contains("iqoo") || m.contains("bbk")) return findBuiltIn("VIVO");
        if (m.contains("huawei") || m.contains("honor")) return findBuiltIn("HUAWEI");
        if (m.contains("motorola") || m.equals("moto")) return findBuiltIn("MOTOROLA");
        if (m.equals("lge") || m.equals("lg")) return findBuiltIn("LG");
        if (m.contains("asus")) return findBuiltIn("ASUS");
        if (m.contains("sony")) return findBuiltIn("SONY");
        if (m.contains("nothing")) return findBuiltIn("NOTHING");
        if (m.contains("zte") || m.contains("nubia")) return findBuiltIn("ZTE");
        if (m.contains("lenovo")) return findBuiltIn("LENOVO");
        if (m.contains("tcl") || m.contains("alcatel")) return findBuiltIn("TCL");
        if (m.contains("meizu")) return findBuiltIn("MEIZU");
        if (m.contains("transsion") || m.contains("tecno") || m.contains("infinix") || m.contains("itel")) {
            return findBuiltIn("TRANSSION");
        }
        return null;
    }

    @Nullable
    private static ManufacturerProfile findBuiltIn(@NonNull String id) {
        for (ManufacturerProfile profile : BUILT_IN_PROFILES) {
            if (profile.id.equals(id)) {
                return profile;
            }
        }
        return null;
    }

    public static boolean matchesManufacturerProfile(
            @NonNull DebloatObject entry,
            @Nullable ManufacturerProfile profile
    ) {
        if (profile == null || profile.isAll()) {
            return true;
        }
        // Always include non-OEM catalog entries (aosp, google, carrier, misc) alongside matching OEMs.
        if (!"oem".equalsIgnoreCase(entry.type)) {
            return true;
        }
        String pkgLower = entry.packageName.toLowerCase(Locale.ROOT);
        String labelLower = entry.getLabel().toLowerCase(Locale.ROOT);
        String descLower = entry.description == null ? "" : entry.description.toLowerCase(Locale.ROOT);
        for (String token : profile.matchTokens) {
            if (token.isEmpty()) continue;
            if (pkgLower.contains(token) || labelLower.contains(token) || descLower.contains(token)) {
                return true;
            }
        }
        return false;
    }

    @NonNull
    public static List<DebloatObject> loadCatalog(@NonNull Context context) throws IOException {
        synchronized (CACHE_LOCK) {
            if (cachedCatalog != null) {
                return cachedCatalog;
            }
        }

        Context appContext = context.getApplicationContext();
        Map<String, List<SuggestionObject>> suggestionsMap = loadSuggestionsMap(appContext);
        List<DebloatObject> entries = loadDebloatObjects(appContext, suggestionsMap);

        Collections.sort(entries, new Comparator<DebloatObject>() {
            @Override
            public int compare(DebloatObject o1, DebloatObject o2) {
                return o1.packageName.compareToIgnoreCase(o2.packageName);
            }
        });

        List<DebloatObject> immutable = Collections.unmodifiableList(entries);
        synchronized (CACHE_LOCK) {
            if (cachedCatalog == null) {
                cachedCatalog = immutable;
            }
            return cachedCatalog;
        }
    }

    @NonNull
    private static Map<String, List<SuggestionObject>> loadSuggestionsMap(@NonNull Context context)
            throws IOException {
        Map<String, List<SuggestionObject>> map = new HashMap<>();
        try (InputStream is = context.getAssets().open(ASSET_SUGGESTIONS);
             JsonReader reader = new JsonReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
            reader.beginArray();
            while (reader.hasNext()) {
                SuggestionObject obj = readSuggestion(reader);
                if (obj != null) {
                    List<SuggestionObject> list = map.get(obj.id);
                    if (list == null) {
                        list = new ArrayList<>(2);
                        map.put(obj.id, list);
                    }
                    list.add(obj);
                }
            }
            reader.endArray();
        }
        return map;
    }

    @Nullable
    private static SuggestionObject readSuggestion(@NonNull JsonReader reader) throws IOException {
        String keyId = null;
        String pkgName = null;
        String label = null;
        String reason = null;

        reader.beginObject();
        while (reader.hasNext()) {
            String name = reader.nextName();
            if (reader.peek() == JsonToken.NULL) {
                reader.nextNull();
                continue;
            }
            switch (name) {
                case "_id":
                    keyId = reader.nextString();
                    break;
                case "id":
                    pkgName = reader.nextString();
                    break;
                case "label":
                    label = reader.nextString();
                    break;
                case "reason":
                    reason = sanitizeNoUrls(reader.nextString());
                    break;
                default:
                    reader.skipValue();
                    break;
            }
        }
        reader.endObject();

        if (keyId == null || keyId.trim().isEmpty() || label == null || label.trim().isEmpty()) {
            return null;
        }
        return new SuggestionObject(keyId.trim(), pkgName, label.trim(), reason);
    }

    @NonNull
    private static List<DebloatObject> loadDebloatObjects(
            @NonNull Context context,
            @NonNull Map<String, List<SuggestionObject>> suggestionsMap
    ) throws IOException {
        List<DebloatObject> list = new ArrayList<>(4850);
        try (InputStream is = context.getAssets().open(ASSET_DEBLOAT);
             JsonReader reader = new JsonReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
            reader.beginArray();
            while (reader.hasNext()) {
                DebloatObject obj = readDebloatObject(reader);
                if (obj != null) {
                    if (obj.suggestionId != null) {
                        List<SuggestionObject> matched = suggestionsMap.get(obj.suggestionId);
                        if (matched != null && !matched.isEmpty()) {
                            obj.setSuggestions(Collections.unmodifiableList(new ArrayList<>(matched)));
                        }
                    }
                    list.add(obj);
                }
            }
            reader.endArray();
        }
        return list;
    }

    @Nullable
    private static DebloatObject readDebloatObject(@NonNull JsonReader reader) throws IOException {
        String id = null;
        String label = null;
        String type = "misc";
        String description = null;
        String removalRaw = null;
        String warning = null;
        String suggestionId = null;
        String[] dependencies = null;
        String[] requiredBy = null;

        reader.beginObject();
        while (reader.hasNext()) {
            String name = reader.nextName();
            if (reader.peek() == JsonToken.NULL) {
                reader.nextNull();
                continue;
            }
            switch (name) {
                case "id":
                    id = reader.nextString();
                    break;
                case "label":
                    label = reader.nextString();
                    break;
                case "type":
                    type = reader.nextString();
                    break;
                case "description":
                    description = sanitizeNoUrls(reader.nextString());
                    break;
                case "removal":
                    removalRaw = reader.nextString();
                    break;
                case "warning":
                    warning = sanitizeNoUrls(reader.nextString());
                    break;
                case "suggestions":
                    suggestionId = reader.nextString();
                    break;
                case "dependencies":
                    dependencies = readStringArray(reader);
                    break;
                case "required_by":
                    requiredBy = readStringArray(reader);
                    break;
                default:
                    // Skip "web" and any unexpected metadata cleanly (zero external links).
                    reader.skipValue();
                    break;
            }
        }
        reader.endObject();

        if (id == null || id.trim().isEmpty()) {
            return null;
        }
        String pkg = id.trim();
        String safeLabel = (label == null || label.trim().isEmpty()) ? pkg : label.trim();
        String safeType = (type == null || type.trim().isEmpty()) ? "misc" : type.trim();
        int removal = DebloatObject.parseRemoval(removalRaw);
        return new DebloatObject(
                pkg,
                safeLabel,
                safeType,
                description,
                removal,
                warning,
                suggestionId != null && !suggestionId.trim().isEmpty() ? suggestionId.trim() : null,
                dependencies,
                requiredBy
        );
    }

    @Nullable
    private static String[] readStringArray(@NonNull JsonReader reader) throws IOException {
        if (reader.peek() != JsonToken.BEGIN_ARRAY) {
            reader.skipValue();
            return null;
        }
        List<String> items = new ArrayList<>();
        reader.beginArray();
        while (reader.hasNext()) {
            if (reader.peek() == JsonToken.NULL) {
                reader.nextNull();
            } else {
                String val = reader.nextString();
                if (val != null && !val.trim().isEmpty()) {
                    items.add(val.trim());
                }
            }
        }
        reader.endArray();
        return items.isEmpty() ? null : items.toArray(new String[0]);
    }

    @Nullable
    private static String sanitizeNoUrls(@Nullable String input) {
        if (input == null) {
            return null;
        }
        String cleaned = URL_PATTERN.matcher(input).replaceAll("");
        cleaned = cleaned.replaceAll("[ \\t]+\\n", "\n").replaceAll("\\n{2,}", "\n").trim();
        return cleaned.isEmpty() ? null : cleaned;
    }
}
