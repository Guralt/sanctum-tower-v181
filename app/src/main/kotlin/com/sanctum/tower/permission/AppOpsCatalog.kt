package com.sanctum.tower.permission

import android.app.AppOpsManager
import android.os.Build
import com.sanctum.tower.utils.HTarget
import org.lsposed.hiddenapibypass.HiddenApiBypass

object AppOpsCatalog {

    private data class StaticOpMeta(
        val defaultCode: Int,
        val cliName: String,
        val opStr: String,
        val description: String,
        val minSdk: Int = Build.VERSION_CODES.M,
        val isDangerous: Boolean = false
    )

    private val staticOps: List<StaticOpMeta> = listOf(
        StaticOpMeta(0, "COARSE_LOCATION", "android:coarse_location", "Access approximate network-based location", 23, true),
        StaticOpMeta(1, "FINE_LOCATION", "android:fine_location", "Access precise GPS and network location", 23, true),
        StaticOpMeta(2, "GPS", "android:gps", "Use device GPS hardware for location", 23, true),
        StaticOpMeta(3, "VIBRATE", "android:vibrate", "Control device vibration", 23, false),
        StaticOpMeta(4, "READ_CONTACTS", "android:read_contacts", "Read user contacts", 23, true),
        StaticOpMeta(5, "WRITE_CONTACTS", "android:write_contacts", "Modify or add contacts", 23, true),
        StaticOpMeta(6, "READ_CALL_LOG", "android:read_call_log", "Read phone call history", 23, true),
        StaticOpMeta(7, "WRITE_CALL_LOG", "android:write_call_log", "Modify phone call history", 23, true),
        StaticOpMeta(8, "READ_CALENDAR", "android:read_calendar", "Read calendar events and details", 23, true),
        StaticOpMeta(9, "WRITE_CALENDAR", "android:write_calendar", "Create or modify calendar events", 23, true),
        StaticOpMeta(10, "WIFI_SCAN", "android:wifi_scan", "Scan nearby Wi-Fi networks", 23, true),
        StaticOpMeta(11, "POST_NOTIFICATION", "android:post_notification", "Post notifications", 23, false),
        StaticOpMeta(12, "NEIGHBORING_CELLS", "android:neighboring_cells", "Query neighboring cellular towers", 23, true),
        StaticOpMeta(13, "CALL_PHONE", "android:call_phone", "Initiate phone calls directly", 23, true),
        StaticOpMeta(14, "READ_SMS", "android:read_sms", "Read SMS text messages", 23, true),
        StaticOpMeta(15, "WRITE_SMS", "android:write_sms", "Write or modify SMS messages", 23, true),
        StaticOpMeta(16, "RECEIVE_SMS", "android:receive_sms", "Receive incoming SMS messages", 23, true),
        StaticOpMeta(17, "RECEIVE_EMERGECY_SMS", "android:receive_emergency_broadcast", "Receive emergency SMS broadcasts", 23, false),
        StaticOpMeta(18, "RECEIVE_MMS", "android:receive_mms", "Receive incoming MMS messages", 23, true),
        StaticOpMeta(19, "RECEIVE_WAP_PUSH", "android:receive_wap_push", "Receive WAP push messages", 23, false),
        StaticOpMeta(20, "SEND_SMS", "android:send_sms", "Send SMS text messages", 23, true),
        StaticOpMeta(21, "READ_ICC_SMS", "android:read_icc_sms", "Read SMS stored on SIM card", 23, true),
        StaticOpMeta(22, "WRITE_ICC_SMS", "android:write_icc_sms", "Write SMS stored on SIM card", 23, true),
        StaticOpMeta(23, "WRITE_SETTINGS", "android:write_settings", "Modify global system settings", 23, true),
        StaticOpMeta(24, "SYSTEM_ALERT_WINDOW", "android:system_alert_window", "Display overlays on top of other apps", 23, true),
        StaticOpMeta(25, "ACCESS_NOTIFICATIONS", "android:access_notifications", "Read active status bar notifications", 23, true),
        StaticOpMeta(26, "CAMERA", "android:camera", "Take pictures and record video with camera", 23, true),
        StaticOpMeta(27, "RECORD_AUDIO", "android:record_audio", "Record audio using microphone", 23, true),
        StaticOpMeta(28, "PLAY_AUDIO", "android:play_audio", "Play audio streams", 23, false),
        StaticOpMeta(29, "READ_CLIPBOARD", "android:read_clipboard", "Read system clipboard contents", 23, true),
        StaticOpMeta(30, "WRITE_CLIPBOARD", "android:write_clipboard", "Modify system clipboard contents", 23, false),
        StaticOpMeta(31, "TAKE_MEDIA_BUTTONS", "android:take_media_buttons", "Intercept hardware media button events", 23, false),
        StaticOpMeta(32, "TAKE_AUDIO_FOCUS", "android:take_audio_focus", "Request system audio playback focus", 23, false),
        StaticOpMeta(33, "AUDIO_MASTER_VOLUME", "android:audio_master_volume", "Adjust master device volume", 23, false),
        StaticOpMeta(34, "AUDIO_VOICE_VOLUME", "android:audio_voice_volume", "Adjust voice call volume", 23, false),
        StaticOpMeta(35, "AUDIO_RING_VOLUME", "android:audio_ring_volume", "Adjust ringtone volume", 23, false),
        StaticOpMeta(36, "AUDIO_MEDIA_VOLUME", "android:audio_media_volume", "Adjust media playback volume", 23, false),
        StaticOpMeta(37, "AUDIO_ALARM_VOLUME", "android:audio_alarm_volume", "Adjust alarm volume", 23, false),
        StaticOpMeta(38, "AUDIO_NOTIFICATION_VOLUME", "android:audio_notification_volume", "Adjust notification volume", 23, false),
        StaticOpMeta(39, "AUDIO_BLUETOOTH_VOLUME", "android:audio_bluetooth_volume", "Adjust Bluetooth audio volume", 23, false),
        StaticOpMeta(40, "WAKE_LOCK", "android:wake_lock", "Keep processor awake when screen is off", 23, false),
        StaticOpMeta(41, "MONITOR_LOCATION", "android:monitor_location", "Monitor passive location updates", 23, true),
        StaticOpMeta(42, "MONITOR_HIGH_POWER_LOCATION", "android:monitor_location_high_power", "Use high-power GPS location updates", 23, true),
        StaticOpMeta(43, "GET_USAGE_STATS", "android:get_usage_stats", "Inspect app usage history statistics", 23, true),
        StaticOpMeta(44, "MUTE_MICROPHONE", "android:mute_microphone", "Control global microphone mute state", 23, false),
        StaticOpMeta(45, "TOAST_WINDOW", "android:toast_window", "Display toast popup windows", 23, false),
        StaticOpMeta(46, "PROJECT_MEDIA", "android:project_media", "Capture screen and media output", 23, true),
        StaticOpMeta(47, "ACTIVATE_VPN", "android:activate_vpn", "Establish and control device VPN tunnels", 23, true),
        StaticOpMeta(48, "WRITE_WALLPAPER", "android:write_wallpaper", "Change system wallpaper", 23, false),
        StaticOpMeta(49, "ASSIST_STRUCTURE", "android:assist_structure", "Read screen view hierarchy for assistant", 23, true),
        StaticOpMeta(50, "ASSIST_SCREENSHOT", "android:assist_screenshot", "Capture assistant screen image", 23, true),
        StaticOpMeta(51, "READ_PHONE_STATE", "android:read_phone_state", "Read phone state and telephony info", 23, true),
        StaticOpMeta(52, "ADD_VOICEMAIL", "android:add_voicemail", "Add voicemail entries", 23, true),
        StaticOpMeta(53, "USE_SIP", "android:use_sip", "Make and receive SIP internet calls", 23, true),
        StaticOpMeta(54, "PROCESS_OUTGOING_CALLS", "android:process_outgoing_calls", "Intercept or redirect outgoing calls", 23, true),
        StaticOpMeta(55, "USE_FINGERPRINT", "android:use_fingerprint", "Authenticate using fingerprint sensor", 23, false),
        StaticOpMeta(56, "BODY_SENSORS", "android:body_sensors", "Access wearable/body biometric sensors", 23, true),
        StaticOpMeta(57, "READ_CELL_BROADCASTS", "android:read_cell_broadcasts", "Read carrier cell broadcast alerts", 23, true),
        StaticOpMeta(58, "MOCK_LOCATION", "android:mock_location", "Inject mock GPS location coordinates", 23, false),
        StaticOpMeta(59, "READ_EXTERNAL_STORAGE", "android:read_external_storage", "Read files from shared storage", 23, true),
        StaticOpMeta(60, "WRITE_EXTERNAL_STORAGE", "android:write_external_storage", "Write files to shared storage", 23, true),
        StaticOpMeta(61, "TURN_SCREEN_ON", "android:turn_screen_on", "Wake and turn on the display", 23, false),
        StaticOpMeta(62, "GET_ACCOUNTS", "android:get_accounts", "List registered user accounts on device", 23, true),
        StaticOpMeta(63, "RUN_IN_BACKGROUND", "android:run_in_background", "Run background services and scheduled jobs", 24, true),
        StaticOpMeta(64, "AUDIO_ACCESSIBILITY_VOLUME", "android:audio_accessibility_volume", "Adjust accessibility audio stream volume", 26, false),
        StaticOpMeta(65, "READ_PHONE_NUMBERS", "android:read_phone_numbers", "Read device SIM phone numbers", 26, true),
        StaticOpMeta(66, "REQUEST_INSTALL_PACKAGES", "android:request_install_packages", "Prompt installation of APK packages", 26, true),
        StaticOpMeta(67, "PICTURE_IN_PICTURE", "android:picture_in_picture", "Enter Picture-in-Picture overlay mode", 26, false),
        StaticOpMeta(68, "INSTANT_APP_START_FOREGROUND", "android:instant_app_start_foreground", "Start foreground services from instant apps", 26, false),
        StaticOpMeta(69, "ANSWER_PHONE_CALLS", "android:answer_phone_calls", "Answer incoming phone calls programmatically", 26, true),
        StaticOpMeta(70, "RUN_ANY_IN_BACKGROUND", "android:run_any_in_background", "Allow unrestricted background execution", 28, true),
        StaticOpMeta(71, "CHANGE_WIFI_STATE", "android:change_wifi_state", "Connect, disconnect, or change Wi-Fi state", 28, false),
        StaticOpMeta(72, "REQUEST_DELETE_PACKAGES", "android:request_delete_packages", "Request uninstallation of packages", 28, false),
        StaticOpMeta(73, "BIND_ACCESSIBILITY_SERVICE", "android:bind_accessibility_service", "Bind as a system accessibility service", 28, true),
        StaticOpMeta(74, "ACCEPT_HANDOVER", "android:accept_handover", "Continue calls handed over from another app", 28, true),
        StaticOpMeta(75, "MANAGE_IPSEC_TUNNELS", "android:manage_ipsec_tunnels", "Create and manage IPsec network tunnels", 28, false),
        StaticOpMeta(76, "START_FOREGROUND", "android:start_foreground", "Run foreground services", 28, false),
        StaticOpMeta(77, "BLUETOOTH_SCAN", "android:bluetooth_scan", "Discover nearby Bluetooth devices", 28, true),
        StaticOpMeta(78, "USE_BIOMETRIC", "android:use_biometric", "Authenticate using device biometric hardware", 28, false),
        StaticOpMeta(79, "ACTIVITY_RECOGNITION", "android:activity_recognition", "Detect physical motion and step activity", 29, true),
        StaticOpMeta(80, "SMS_FINANCIAL_TRANSACTIONS", "android:sms_financial_transactions", "Read financial app verification SMS messages", 29, true),
        StaticOpMeta(81, "READ_MEDIA_AUDIO", "android:read_media_audio", "Read audio media files from storage", 29, true),
        StaticOpMeta(82, "WRITE_MEDIA_AUDIO", "android:write_media_audio", "Modify audio media files in storage", 29, true),
        StaticOpMeta(83, "READ_MEDIA_VIDEO", "android:read_media_video", "Read video media files from storage", 29, true),
        StaticOpMeta(84, "WRITE_MEDIA_VIDEO", "android:write_media_video", "Modify video media files in storage", 29, true),
        StaticOpMeta(85, "READ_MEDIA_IMAGES", "android:read_media_images", "Read image files from storage", 29, true),
        StaticOpMeta(86, "WRITE_MEDIA_IMAGES", "android:write_media_images", "Modify image files in storage", 29, true),
        StaticOpMeta(87, "LEGACY_STORAGE", "android:legacy_storage", "Use legacy shared storage access model", 29, false),
        StaticOpMeta(88, "ACCESS_ACCESSIBILITY", "android:access_accessibility", "Access accessibility event stream", 29, true),
        StaticOpMeta(89, "READ_DEVICE_IDENTIFIERS", "android:read_device_identifiers", "Read hardware IMEI and serial identifiers", 29, true),
        StaticOpMeta(90, "ACCESS_MEDIA_LOCATION", "android:access_media_location", "Read embedded EXIF location from media", 29, true),
        StaticOpMeta(91, "QUERY_ALL_PACKAGES", "android:query_all_packages", "Query full list of installed applications", 30, false),
        StaticOpMeta(92, "MANAGE_EXTERNAL_STORAGE", "android:manage_external_storage", "Manage all files across shared external storage", 30, true),
        StaticOpMeta(93, "INTERACT_ACROSS_PROFILES", "android:interact_across_profiles", "Communicate across personal and work profiles", 30, true),
        StaticOpMeta(94, "ACTIVATE_PLATFORM_VPN", "android:activate_platform_vpn", "Activate built-in platform IKEv2 VPN", 30, true),
        StaticOpMeta(95, "LOADER_USAGE_STATS", "android:loader_usage_stats", "Access APK data loader telemetry", 30, false),
        StaticOpMeta(96, "DEPRECATED_1", "android:deprecated_1", "Legacy deprecated operation slot", 30, false),
        StaticOpMeta(97, "AUTO_REVOKE_PERMISSIONS_IF_UNUSED", "android:auto_revoke_permissions_if_unused", "Auto-revoke unused runtime permissions", 30, false),
        StaticOpMeta(98, "AUTO_REVOKE_MANAGED_BY_INSTALLER", "android:auto_revoke_managed_by_installer", "Allow installer to manage permission auto-revoke", 30, false),
        StaticOpMeta(99, "NO_ISOLATED_STORAGE", "android:no_isolated_storage", "Disable scoped storage isolation", 30, false),
        StaticOpMeta(100, "PHONE_CALL_MICROPHONE", "android:phone_call_microphone", "Use microphone during ongoing phone calls", 31, true),
        StaticOpMeta(101, "PHONE_CALL_CAMERA", "android:phone_call_camera", "Use camera during ongoing phone calls", 31, true),
        StaticOpMeta(102, "RECORD_AUDIO_HOTWORD", "android:record_audio_hotword", "Listen for wake-word voice detection", 31, true),
        StaticOpMeta(103, "MANAGE_ONGOING_CALLS", "android:manage_ongoing_calls", "Display and manage active call state", 31, true),
        StaticOpMeta(104, "MANAGE_CREDENTIALS", "android:manage_credentials", "Select user security certificates and credentials", 31, true),
        StaticOpMeta(105, "USE_ICC_AUTH_WITH_DEVICE_IDENTIFIER", "android:use_icc_auth_with_device_identifier", "Use SIM carrier auth and device IDs", 31, true),
        StaticOpMeta(106, "RECORD_AUDIO_OUTPUT", "android:record_audio_output", "Capture system audio playback output", 31, true),
        StaticOpMeta(107, "SCHEDULE_EXACT_ALARM", "android:schedule_exact_alarm", "Schedule exact time-critical alarms", 31, false),
        StaticOpMeta(108, "FINE_LOCATION_SOURCE", "android:fine_location_source", "Provide precise location through system source", 31, true),
        StaticOpMeta(109, "COARSE_LOCATION_SOURCE", "android:coarse_location_source", "Provide coarse location through system source", 31, true),
        StaticOpMeta(110, "MANAGE_MEDIA", "android:manage_media", "Edit or delete media collections without prompt", 31, true),
        StaticOpMeta(111, "BLUETOOTH_CONNECT", "android:bluetooth_connect", "Connect to paired Bluetooth devices", 31, true),
        StaticOpMeta(112, "UWB_RANGING", "android:uwb_ranging", "Measure precision UWB distance to devices", 31, true),
        StaticOpMeta(113, "ACTIVITY_RECOGNITION_SOURCE", "android:activity_recognition_source", "Track physical activity source data", 31, true),
        StaticOpMeta(114, "BLUETOOTH_ADVERTISE", "android:bluetooth_advertise", "Broadcast Bluetooth Low Energy advertisements", 31, false),
        StaticOpMeta(115, "RECORD_INCOMING_PHONE_AUDIO", "android:record_incoming_phone_audio", "Record incoming telephony audio stream", 31, true),
        StaticOpMeta(116, "NEARBY_WIFI_DEVICES", "android:nearby_wifi_devices", "Discover and connect to nearby Wi-Fi devices", 33, true),
        StaticOpMeta(117, "ESTABLISH_VPN_SERVICE", "android:establish_vpn_service", "Start an app-based VpnService session", 33, true),
        StaticOpMeta(118, "ESTABLISH_VPN_MANAGER", "android:establish_vpn_manager", "Configure platform VPN manager profiles", 33, true),
        StaticOpMeta(119, "ACCESS_RESTRICTED_SETTINGS", "android:access_restricted_settings", "Allow enabling Accessibility & Notification Listener", 33, true),
        StaticOpMeta(120, "RECEIVE_AMBIENT_TRIGGER_AUDIO", "android:receive_ambient_trigger_audio", "Receive ambient sound trigger audio", 33, true),
        StaticOpMeta(121, "RECEIVE_EXPLICIT_USER_INTERACTION_AUDIO", "android:receive_explicit_user_interaction_audio", "Receive explicit voice-trigger audio", 33, true),
        StaticOpMeta(122, "RUN_USER_INITIATED_JOBS", "android:run_user_initiated_jobs", "Run user-initiated long data transfer jobs", 34, false),
        StaticOpMeta(123, "READ_MEDIA_VISUAL_USER_SELECTED", "android:read_media_visual_user_selected", "Access user-selected photos and videos", 34, true),
        StaticOpMeta(124, "SYSTEM_EXEMPT_FROM_SUSPENSION", "android:system_exempt_from_suspension", "Exempt package from app suspension", 34, false),
        StaticOpMeta(125, "SYSTEM_EXEMPT_FROM_DISMISSIBLE_NOTIFICATIONS", "android:system_exempt_from_dismissible_notifications", "Keep non-dismissible system notifications", 34, false),
        StaticOpMeta(126, "READ_WRITE_HEALTH_DATA", "android:read_write_health_data", "Read and write Health Connect wellness records", 34, true),
        StaticOpMeta(127, "FOREGROUND_SERVICE_SPECIAL_USE", "android:foreground_service_special_use", "Start special-use foreground services", 34, false),
        StaticOpMeta(128, "SYSTEM_EXEMPT_FROM_POWER_RESTRICTIONS", "android:system_exempt_from_power_restrictions", "Exempt app from battery background limits", 34, false),
        StaticOpMeta(129, "SYSTEM_EXEMPT_FROM_HIBERNATION", "android:system_exempt_from_hibernation", "Exempt app from unused app hibernation", 34, false),
        StaticOpMeta(130, "SYSTEM_EXEMPT_FROM_ACTIVITY_BG_START_RESTRICTION", "android:system_exempt_from_activity_bg_start_restriction", "Allow background activity launches", 34, true),
        StaticOpMeta(131, "CAPTURE_CONSENTLESS_BUGREPORT_ON_USERDEBUG_BUILD", "android:capture_consentless_bugreport_on_userdebug_build", "Capture automated debug bugreports", 34, false),
        StaticOpMeta(132, "BODY_SENSORS_WRIST_TEMPERATURE", "android:body_sensors_wrist_temperature", "Read wrist skin temperature sensor", 34, true),
        StaticOpMeta(133, "USE_FULL_SCREEN_INTENT", "android:use_full_screen_intent", "Show full-screen urgent alert intents", 34, false),
        StaticOpMeta(134, "CAMERA_SANDBOXED", "android:camera_sandboxed", "Access camera inside Privacy Sandbox runtime", 34, true),
        StaticOpMeta(135, "RECORD_AUDIO_SANDBOXED", "android:record_audio_sandboxed", "Record audio inside Privacy Sandbox runtime", 34, true),
        StaticOpMeta(136, "RECEIVE_SANDBOX_TRIGGER_AUDIO", "android:receive_sandbox_trigger_audio", "Receive trigger audio in sandboxed runtime", 34, true),
        StaticOpMeta(137, "CREATE_VIRTUAL_DEVICE", "android:create_virtual_device", "Create virtual companion display/audio devices", 35, true),
        StaticOpMeta(138, "MEDIA_ROUTING_CONTROL", "android:media_routing_control", "Manage global media output routing", 35, true),
        StaticOpMeta(139, "ENABLE_MOBILE_DATA_BY_USER", "android:enable_mobile_data_by_user", "Prompt user to enable mobile data", 35, false),
        StaticOpMeta(140, "RESERVED_FOR_TESTING", "android:reserved_for_testing", "Reserved internal CTS test operation", 35, false),
        StaticOpMeta(141, "RAPID_CLEAR_NOTIFICATIONS_BY_LISTENER", "android:rapid_clear_notifications_by_listener", "Allow notification listener bulk clear", 35, false),
        StaticOpMeta(142, "READ_SYSTEM_GRAMMATICAL_GENDER", "android:read_system_grammatical_gender", "Read system grammatical gender preference", 35, false),
        StaticOpMeta(143, "ARCHIVE_ICON_OVERLAY", "android:archive_icon_overlay", "Apply archived badge overlay on app icons", 35, false),
        StaticOpMeta(144, "UNARCHIVAL_CONFIRMATION", "android:unarchival_confirmation", "Confirm app unarchival prompts", 35, false),
        StaticOpMeta(145, "EMERGENCY_LOCATION", "android:emergency_location", "Access location during emergency services calls", 35, true),
        StaticOpMeta(146, "RECEIVE_SENSITIVE_NOTIFICATIONS", "android:receive_sensitive_notifications", "Read sensitive OTP notifications via listener", 35, true),
        StaticOpMeta(147, "READ_HEART_RATE", "android:read_heart_rate", "Read heart rate sensor and fitness data", 36, true),
        StaticOpMeta(148, "READ_SKIN_TEMPERATURE", "android:read_skin_temperature", "Read skin temperature sensor measurements", 36, true),
        StaticOpMeta(149, "READ_OXYGEN_SATURATION", "android:read_oxygen_saturation", "Read blood oxygen saturation data", 36, true),
        StaticOpMeta(150, "READ_SLEEP", "android:read_sleep", "Read user sleep session metrics", 36, true),
        StaticOpMeta(151, "READ_ACTIVE_CALORIES_BURNED", "android:read_active_calories_burned", "Read burned active calories metrics", 36, true),
        StaticOpMeta(152, "RANGING", "android:ranging", "Perform cross-technology peer ranging", 36, true),
        StaticOpMeta(153, "WRITE_SYSTEM_PREFERENCES", "android:write_system_preferences", "Modify exposed system preference toggles", 36, true)
    )

    private val byCliName: Map<String, StaticOpMeta> = staticOps.associateBy { it.cliName }
    private val byOpCode: Map<Int, StaticOpMeta> = staticOps.associateBy { it.defaultCode }

    @Volatile
    private var cachedCatalog: List<AppOpDefinition>? = null

    fun supportedOps(sdkInt: Int = Build.VERSION.SDK_INT): List<AppOpDefinition> {
        cachedCatalog?.let { return it }
        val built = buildDeviceCatalog(sdkInt)
        cachedCatalog = built
        return built
    }

    fun findByOpCode(opCode: Int): AppOpDefinition? {
        if (opCode < 0) return null
        supportedOps().firstOrNull { it.opCode == opCode }?.let { return it }
        val meta = byOpCode[opCode] ?: return null
        return AppOpDefinition(
            opCode = meta.defaultCode,
            opName = meta.opStr,
            cliName = meta.cliName,
            description = meta.description,
            minSdk = meta.minSdk,
            isDangerous = meta.isDangerous
        )
    }

    private fun buildDeviceCatalog(sdkInt: Int): List<AppOpDefinition> {
        val dynamicList = discoverRuntimeOps()
        if (dynamicList.isNotEmpty()) {
            return dynamicList.sortedBy { it.opCode }
        }
        return staticOps
            .filter { sdkInt >= it.minSdk }
            .map { meta ->
                AppOpDefinition(
                    opCode = meta.defaultCode,
                    opName = meta.opStr,
                    cliName = meta.cliName,
                    description = meta.description,
                    minSdk = meta.minSdk,
                    isDangerous = meta.isDangerous
                )
            }
            .sortedBy { it.opCode }
    }

    private fun discoverRuntimeOps(): List<AppOpDefinition> {
        val numOps = resolveNumOps()
        val maxProbe = numOps ?: 175
        val discovered = ArrayList<AppOpDefinition>(maxProbe)
        var consecutiveMisses = 0

        for (code in 0 until maxProbe) {
            val cliName = invokeOpToName(code)
            val validName = cliName != null &&
                cliName.isNotBlank() &&
                cliName != "NONE" &&
                cliName != "?" &&
                !cliName.startsWith("Unknown", ignoreCase = true)

            if (!validName) {
                consecutiveMisses++
                if (numOps == null && code >= 64 && consecutiveMisses >= 8) break
                continue
            }
            consecutiveMisses = 0

            val normalizedCli = cliName!!
            val meta = byCliName[normalizedCli] ?: byOpCode[code]
            val opStr = invokeOpToPublicName(code)
                ?.takeIf { it.isNotBlank() }
                ?: meta?.opStr
                ?: "android:${normalizedCli.lowercase()}"
            val desc = meta?.description ?: humanizeCliName(normalizedCli)
            val dangerous = meta?.isDangerous ?: inferDangerous(normalizedCli)

            discovered.add(
                AppOpDefinition(
                    opCode = code,
                    opName = opStr,
                    cliName = normalizedCli,
                    description = desc,
                    minSdk = Build.VERSION.SDK_INT,
                    isDangerous = dangerous
                )
            )
        }
        return discovered
    }

    private fun resolveNumOps(): Int? = runCatching {
        val field = if (HTarget.P) {
            HiddenApiBypass.getStaticFields(AppOpsManager::class.java)
                .firstOrNull { it.name == "_NUM_OP" }
        } else {
            AppOpsManager::class.java.getDeclaredField("_NUM_OP").apply { isAccessible = true }
        }
        (field?.get(null) as? Int)?.takeIf { it > 0 }
    }.getOrNull()

    private fun invokeOpToName(opCode: Int): String? = runCatching {
        if (HTarget.P) {
            HiddenApiBypass.invoke(AppOpsManager::class.java, null, "opToName", opCode) as? String
        } else {
            AppOpsManager::class.java.getMethod("opToName", Int::class.javaPrimitiveType)
                .invoke(null, opCode) as? String
        }
    }.getOrNull()

    private fun invokeOpToPublicName(opCode: Int): String? = runCatching {
        if (HTarget.P) {
            HiddenApiBypass.invoke(AppOpsManager::class.java, null, "opToPublicName", opCode) as? String
        } else {
            AppOpsManager::class.java.getMethod("opToPublicName", Int::class.javaPrimitiveType)
                .invoke(null, opCode) as? String
        }
    }.getOrNull()

    private fun humanizeCliName(cliName: String): String {
        val readable = cliName.lowercase().replace('_', ' ')
        return "Control $readable"
    }

    private fun inferDangerous(cliName: String): Boolean {
        return cliName.contains("LOCATION") ||
            cliName.contains("CAMERA") ||
            cliName.contains("AUDIO") && cliName.contains("RECORD") ||
            cliName.contains("CONTACTS") ||
            cliName.contains("CALL_LOG") ||
            cliName.contains("SMS") ||
            cliName.contains("STORAGE") ||
            cliName.contains("BACKGROUND") ||
            cliName.contains("INSTALL") ||
            cliName.contains("ACCESSIBILITY") ||
            cliName.contains("VPN")
    }
}
