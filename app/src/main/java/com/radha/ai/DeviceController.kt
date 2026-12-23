package com.radha.ai

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.provider.ContactsContract
import android.provider.MediaStore
import android.provider.Settings
import android.view.KeyEvent
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class DeviceController(
    private val activity: Activity,
    private val onStatusUpdate: (String) -> Unit
) {
    private val notesPrefs by lazy { activity.getSharedPreferences("radha_notes", Context.MODE_PRIVATE) }

    private val appAliases = mapOf(
        "व्हाट्सअ‍ॅप" to "whatsapp",
        "व्हाट्सएप" to "whatsapp",
        "यूट्यूब" to "youtube",
        "यु ट्युब" to "youtube",
        "कॅमेरा" to "camera",
        "कैमरा" to "camera",
        "गॅलरी" to "gallery",
        "गैलरी" to "gallery",
        "सेटिंग्ज" to "settings",
        "सेटिंग" to "settings",
        "सेटिंग्स" to "settings",
        "नकाशे" to "maps",
        "मॅप्स" to "maps",
        "फोन" to "phone",
        "डायलर" to "phone",
        "क्रोम" to "chrome",
        "इंस्टाग्राम" to "instagram",
        "कॅल्क्युलेटर" to "calculator",
        "कैलकुलेटर" to "calculator",
        "अलार्म" to "clock",
        "घड्याळ" to "clock",
        "कॅलेंडर" to "calendar",
        "कैलेंडर" to "calendar",
        "म्युझिक" to "music",
        "स्पॉटिफाय" to "spotify",
        "जीमेल" to "gmail"
    )

    private fun safeStart(intent: Intent): Boolean {
        return try {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            activity.startActivity(intent)
            true
        } catch (e: Exception) {
            false
        }
    }

    private fun findNumber(query: String): String? {
        val clean = query.trim()
        if (clean.count { it.isDigit() } >= 6) {
            return clean.filter { it.isDigit() || it == '+' }
        }
        if (activity.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            return null
        }
        activity.contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            arrayOf(ContactsContract.CommonDataKinds.Phone.NUMBER),
            "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ?",
            arrayOf("%$clean%"),
            null
        )?.use { cursor ->
            if (cursor.moveToFirst()) return cursor.getString(0)
        }
        return null
    }

    private fun isHttpUrl(url: String): Boolean {
        return try {
            val scheme = Uri.parse(url).scheme?.lowercase(Locale.ENGLISH)
            scheme == "http" || scheme == "https"
        } catch (e: Exception) {
            false
        }
    }

    private fun normalizeAppQuery(raw: String): String {
        val trimmed = raw.trim()
        return appAliases[trimmed] ?: appAliases[trimmed.lowercase(Locale.ENGLISH)] ?: trimmed
    }

    private fun batterySummary(): String {
        val bm = activity.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        val pct = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val intent = activity.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val status = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
        return "Battery is $pct percent${if (charging) " and charging" else ""}."
    }

    private fun networkSummary(): String {
        val cm = activity.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = cm.activeNetwork ?: return "Offline"
        val caps = cm.getNetworkCapabilities(network) ?: return "Offline"
        return when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi connected"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Mobile data connected"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet connected"
            else -> "Connected"
        }
    }

    private fun ringerSummary(): String {
        val am = activity.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        return when (am.ringerMode) {
            AudioManager.RINGER_MODE_SILENT -> "Silent"
            AudioManager.RINGER_MODE_VIBRATE -> "Vibrate"
            else -> "Normal"
        }
    }

    private fun setTorch(on: Boolean): String {
        val cm = activity.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val cameraId = cm.cameraIdList.firstOrNull { id ->
            try {
                cm.getCameraCharacteristics(id).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            } catch (e: Exception) {
                false
            }
        } ?: return "No flashlight is available on this device."
        return try {
            cm.setTorchMode(cameraId, on)
            "Flashlight turned ${if (on) "on" else "off"}."
        } catch (e: SecurityException) {
            activity.runOnUiThread {
                if (!activity.isFinishing && !activity.isDestroyed) {
                    activity.requestPermissions(arrayOf(Manifest.permission.CAMERA), 2)
                }
            }
            "Camera permission is required for the flashlight on this device. Please grant it and try again."
        } catch (e: Exception) {
            "Could not toggle flashlight: ${e.message}"
        }
    }

    private fun adjustVolume(streamName: String, percent: Int?, direction: String?): String {
        val am = activity.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val stream = when (streamName.lowercase(Locale.ENGLISH)) {
            "ring" -> AudioManager.STREAM_RING
            "alarm" -> AudioManager.STREAM_ALARM
            "call" -> AudioManager.STREAM_VOICE_CALL
            else -> AudioManager.STREAM_MUSIC
        }
        val max = am.getStreamMaxVolume(stream).coerceAtLeast(1)
        return try {
            when {
                percent != null -> {
                    val target = ((percent.coerceIn(0, 100) / 100f) * max).toInt()
                    am.setStreamVolume(stream, target, AudioManager.FLAG_SHOW_UI)
                    "$streamName volume set to ${percent.coerceIn(0, 100)} percent."
                }
                direction == "up" -> {
                    am.adjustStreamVolume(stream, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
                    "$streamName volume turned up."
                }
                direction == "down" -> {
                    am.adjustStreamVolume(stream, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
                    "$streamName volume turned down."
                }
                direction == "mute" -> {
                    am.setStreamVolume(stream, 0, AudioManager.FLAG_SHOW_UI)
                    "$streamName volume muted."
                }
                else -> {
                    val curPct = (am.getStreamVolume(stream) * 100) / max
                    "$streamName volume is $curPct percent."
                }
            }
        } catch (e: SecurityException) {
            "Do Not Disturb permission is needed to change $streamName volume."
        }
    }

    private fun sendMediaKey(keyCode: Int): String {
        val am = activity.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        return try {
            am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
            am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
            "Media command sent."
        } catch (e: Exception) {
            "Could not control media: ${e.message}"
        }
    }

    private fun openSettingsSection(section: String): String {
        val intent = when (section.lowercase(Locale.ENGLISH)) {
            "wifi" -> Intent(Settings.ACTION_WIFI_SETTINGS)
            "internet_panel" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY)
            } else Intent(Settings.ACTION_WIFI_SETTINGS)
            "volume_panel" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                Intent(Settings.Panel.ACTION_VOLUME)
            } else Intent(Settings.ACTION_SOUND_SETTINGS)
            "bluetooth" -> Intent(Settings.ACTION_BLUETOOTH_SETTINGS)
            "airplane" -> Intent(Settings.ACTION_AIRPLANE_MODE_SETTINGS)
            "display" -> Intent(Settings.ACTION_DISPLAY_SETTINGS)
            "sound" -> Intent(Settings.ACTION_SOUND_SETTINGS)
            "battery" -> Intent(Intent.ACTION_POWER_USAGE_SUMMARY)
            "location" -> Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
            "apps" -> Intent(Settings.ACTION_APPLICATION_SETTINGS)
            "notifications" -> Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, activity.packageName)
            "voice_assistant" -> Intent(Settings.ACTION_VOICE_INPUT_SETTINGS)
            "accessibility" -> Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
            "dnd" -> Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)
            "write_settings" -> Intent(
                Settings.ACTION_MANAGE_WRITE_SETTINGS,
                Uri.parse("package:${activity.packageName}")
            )
            else -> Intent(Settings.ACTION_SETTINGS)
        }
        return if (safeStart(intent)) {
            "Opened $section settings."
        } else {
            if (safeStart(Intent(Settings.ACTION_SETTINGS))) {
                "Opened general settings ($section panel not available on this device)."
            } else {
                "Could not open settings."
            }
        }
    }

    private fun loadNotes(): JSONArray {
        return try {
            JSONArray(notesPrefs.getString("items", "[]") ?: "[]")
        } catch (e: Exception) {
            JSONArray()
        }
    }

    private fun saveNotes(arr: JSONArray) {
        notesPrefs.edit().putString("items", arr.toString()).apply()
    }

    /**
     * Handles instant local/offline commands without waiting for an OpenAI API round-trip.
     * Returns null when the input should be sent to OpenAI.
     */
    fun tryOfflineCommand(rawText: String): String? {
        val t = rawText.trim().lowercase(Locale.getDefault())
        return when {
            t in setOf("flashlight on", "torch on", "टॉर्च चालू कर", "टॉर्च ऑन", "फ्लॅशलाइट चालू कर", "टॉर्च जलाओ") ->
                setTorch(true)
            t in setOf("flashlight off", "torch off", "टॉर्च बंद कर", "टॉर्च ऑफ", "फ्लॅशलाइट बंद कर") ->
                setTorch(false)
            t in setOf("battery", "battery status", "बॅटरी", "बॅटरी किती आहे", "बैटरी") ->
                batterySummary()
            t in setOf("what time is it", "time", "वेळ काय झाली", "किती वाजले", "समय") -> {
                val now = SimpleDateFormat("hh:mm a, EEEE", Locale.ENGLISH).format(Date())
                "It is $now."
            }
            t in setOf("volume up", "आवाज वाढव", "आवाज बढ़ाओ") ->
                adjustVolume("media", null, "up")
            t in setOf("volume down", "आवाज कमी कर", "आवाज कम करो") ->
                adjustVolume("media", null, "down")
            t in setOf("home", "go home", "होम") ->
                RadhaAccessibilityService.perform("home")
            t in setOf("go back", "back", "मागे जा") ->
                RadhaAccessibilityService.perform("back")
            t in setOf("take screenshot", "screenshot", "स्क्रीनशॉट घे", "स्क्रीनशॉट") ->
                RadhaAccessibilityService.perform("screenshot")
            else -> null
        }
    }

    fun executeTool(name: String, a: JSONObject): String {
        return when (name) {
            "open_app" -> {
                val raw = a.optString("name").trim()
                if (raw.isBlank()) return "App name is empty."
                val q = normalizeAppQuery(raw)
                val pm = activity.packageManager
                val apps = pm.queryIntentActivities(
                    Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0
                )
                val match = apps.firstOrNull { it.loadLabel(pm).toString().equals(q, true) }
                    ?: apps.firstOrNull { it.loadLabel(pm).toString().contains(q, true) }
                    ?: apps.firstOrNull { it.activityInfo.packageName.contains(q, true) }
                    ?: return "No installed app found named $raw."
                val launch = pm.getLaunchIntentForPackage(match.activityInfo.packageName)
                    ?: return "Cannot launch $raw."
                if (safeStart(launch)) "Opened ${match.loadLabel(pm)}." else "Failed to open $raw."
            }

            "list_installed_apps" -> {
                val filter = a.optString("filter").trim()
                val pm = activity.packageManager
                val apps = pm.queryIntentActivities(
                    Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0
                ).map { it.loadLabel(pm).toString().trim() }
                    .distinct()
                    .filter { filter.isBlank() || it.contains(filter, true) }
                    .sorted()
                if (apps.isEmpty()) "No matching apps found."
                else "Installed apps: ${apps.take(40).joinToString(", ")}"
            }

            "call_contact" -> {
                val q = a.optString("name_or_number").trim()
                if (q.isBlank()) return "Please specify a contact name or phone number."
                val num = findNumber(q) ?: return "No number found for $q (check Contacts permission)."
                activity.runOnUiThread {
                    if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                    AlertDialog.Builder(activity)
                        .setTitle("Call $q?")
                        .setMessage(num)
                        .setPositiveButton("Call") { _, _ ->
                            val uri = Uri.parse("tel:" + Uri.encode(num))
                            val ok = if (activity.checkSelfPermission(Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED) {
                                safeStart(Intent(Intent.ACTION_CALL, uri))
                            } else {
                                safeStart(Intent(Intent.ACTION_DIAL, uri))
                            }
                            if (!ok) onStatusUpdate("Unable to open phone dialer.")
                        }
                        .setNegativeButton("Cancel", null)
                        .show()
                }
                "Confirmation dialog shown to call $q ($num). Call has not been placed yet."
            }

            "whatsapp_message" -> {
                val c = a.optString("contact").trim()
                val msg = a.optString("message")
                val rawNum = findNumber(c) ?: return "No number found for $c (check Contacts permission)."
                var digits = rawNum.filter { it.isDigit() }
                if (digits.length == 10) digits = "91$digits"
                val uri = Uri.parse("https://wa.me/$digits?text=" + Uri.encode(msg))
                return if (safeStart(Intent(Intent.ACTION_VIEW, uri))) {
                    "WhatsApp chat opened for $c with drafted message. User must press Send."
                } else {
                    "Could not open WhatsApp. Check if WhatsApp is installed."
                }
            }

            "send_sms" -> {
                val c = a.optString("contact").trim()
                val msg = a.optString("message")
                val num = findNumber(c) ?: return "No number found for $c (check Contacts permission)."
                val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:${Uri.encode(num)}"))
                    .putExtra("sms_body", msg)
                return if (safeStart(intent)) {
                    "SMS app opened with drafted message to $c. User must press Send."
                } else {
                    "Could not open SMS app."
                }
            }

            "send_email" -> {
                val to = a.optString("to").trim()
                if (to.isBlank() || !to.contains("@")) return "Please provide a valid email address."
                val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:"))
                    .putExtra(Intent.EXTRA_EMAIL, arrayOf(to))
                    .putExtra(Intent.EXTRA_SUBJECT, a.optString("subject"))
                    .putExtra(Intent.EXTRA_TEXT, a.optString("body"))
                return if (safeStart(intent)) {
                    "Email app opened with draft to $to. User must press Send."
                } else {
                    "No email app available on this phone."
                }
            }

            "set_alarm" -> {
                val hour = a.optInt("hour", -1)
                val minute = a.optInt("minute", -1)
                if (hour !in 0..23 || minute !in 0..59) {
                    return "Invalid alarm time. Hour must be 0-23 and minute 0-59."
                }
                val label = a.optString("label", "RADHA AI").ifBlank { "RADHA AI" }
                val intent = Intent(AlarmClock.ACTION_SET_ALARM)
                    .putExtra(AlarmClock.EXTRA_HOUR, hour)
                    .putExtra(AlarmClock.EXTRA_MINUTES, minute)
                    .putExtra(AlarmClock.EXTRA_MESSAGE, label)
                    .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                return if (safeStart(intent)) {
                    "Alarm request sent for %02d:%02d (%s).".format(hour, minute, label)
                } else {
                    "No clock app available to set an alarm."
                }
            }

            "set_timer" -> {
                val seconds = a.optInt("seconds", -1)
                if (seconds < 1) return "Timer duration must be at least 1 second."
                val label = a.optString("label", "RADHA AI").ifBlank { "RADHA AI" }
                val intent = Intent(AlarmClock.ACTION_SET_TIMER)
                    .putExtra(AlarmClock.EXTRA_LENGTH, seconds)
                    .putExtra(AlarmClock.EXTRA_MESSAGE, label)
                    .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                return if (safeStart(intent)) {
                    "Timer request sent for $seconds seconds ($label)."
                } else {
                    "No clock app available to set a timer."
                }
            }

            "create_calendar_event" -> {
                val title = a.optString("title").trim()
                if (title.isBlank()) return "Event title is required."
                val offsetMin = a.optInt("minutes_from_now", 60).coerceAtLeast(1)
                val durMin = a.optInt("duration_minutes", 30).coerceIn(5, 1440)
                val startMs = System.currentTimeMillis() + offsetMin * 60_000L
                val endMs = startMs + durMin * 60_000L
                val intent = Intent(Intent.ACTION_INSERT)
                    .setData(CalendarContract.Events.CONTENT_URI)
                    .putExtra(CalendarContract.Events.TITLE, title)
                    .putExtra(CalendarContract.Events.DESCRIPTION, a.optString("description"))
                    .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, startMs)
                    .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, endMs)
                return if (safeStart(intent)) {
                    "Calendar opened with event '$title' ready for confirmation."
                } else {
                    "No calendar app available on this phone."
                }
            }

            "open_url" -> {
                var u = a.optString("url").trim()
                if (u.isBlank()) return "URL is empty."
                if (!u.contains("://")) u = "https://$u"
                if (!isHttpUrl(u)) return "Only http and https URLs are allowed."
                return if (safeStart(Intent(Intent.ACTION_VIEW, Uri.parse(u)))) "Opened $u."
                else "No browser available to open $u."
            }

            "web_search" -> {
                val q = a.optString("query").trim()
                if (q.isBlank()) return "Search query is empty."
                val uri = Uri.parse("https://www.google.com/search?q=" + Uri.encode(q))
                return if (safeStart(Intent(Intent.ACTION_VIEW, uri))) "Opened Google search for $q."
                else "No browser available."
            }

            "youtube_search" -> {
                val q = a.optString("query").trim()
                if (q.isBlank()) return "YouTube query is empty."
                val appIntent = Intent(Intent.ACTION_SEARCH).apply {
                    setPackage("com.google.android.youtube")
                    putExtra("query", q)
                }
                if (safeStart(appIntent)) return "Opened YouTube search for $q."
                val webUri = Uri.parse("https://www.youtube.com/results?search_query=" + Uri.encode(q))
                return if (safeStart(Intent(Intent.ACTION_VIEW, webUri))) "Opened YouTube in browser for $q."
                else "Could not open YouTube."
            }

            "navigate_maps" -> {
                val dest = a.optString("destination").trim()
                if (dest.isBlank()) return "Destination is empty."
                val mode = a.optString("mode", "driving").lowercase(Locale.ENGLISH)
                val uri = if (mode == "search") {
                    Uri.parse("geo:0,0?q=" + Uri.encode(dest))
                } else {
                    val m = when (mode) {
                        "walking" -> "w"
                        "transit" -> "r"
                        else -> "d"
                    }
                    Uri.parse("google.navigation:q=" + Uri.encode(dest) + "&mode=$m")
                }
                val mapsIntent = Intent(Intent.ACTION_VIEW, uri).setPackage("com.google.android.apps.maps")
                if (safeStart(mapsIntent)) return "Opened Google Maps for $dest."
                val fallback = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/maps/search/?api=1&query=" + Uri.encode(dest)))
                return if (safeStart(fallback)) "Opened Maps in browser for $dest." else "Could not open Maps."
            }

            "play_media" -> {
                when (a.optString("action").lowercase(Locale.ENGLISH)) {
                    "play_pause" -> sendMediaKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
                    "next" -> sendMediaKey(KeyEvent.KEYCODE_MEDIA_NEXT)
                    "previous" -> sendMediaKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS)
                    else -> {
                        val q = a.optString("query").trim()
                        val intent = Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH).apply {
                            putExtra(MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/*")
                            putExtra(android.app.SearchManager.QUERY, q)
                        }
                        if (safeStart(intent)) "Requested music playback for $q."
                        else executeTool("youtube_search", JSONObject().put("query", q))
                    }
                }
            }

            "flashlight" -> setTorch(a.optBoolean("on", true))

            "set_volume" -> {
                val stream = a.optString("stream", "media")
                val percent = if (a.has("percent") && !a.isNull("percent")) a.optInt("percent") else null
                val direction = if (a.has("direction") && !a.isNull("direction")) a.optString("direction") else null
                adjustVolume(stream, percent, direction)
            }

            "set_brightness" -> {
                val pct = a.optInt("percent", -1)
                if (pct !in 0..100) return "Brightness must be between 0 and 100."
                if (!Settings.System.canWrite(activity)) {
                    safeStart(
                        Intent(
                            Settings.ACTION_MANAGE_WRITE_SETTINGS,
                            Uri.parse("package:${activity.packageName}")
                        )
                    )
                    return "Modify System Settings permission is required for brightness. Opened the settings screen so the user can allow it."
                }
                return try {
                    val value = ((pct / 100f) * 255).toInt().coerceIn(5, 255)
                    Settings.System.putInt(
                        activity.contentResolver,
                        Settings.System.SCREEN_BRIGHTNESS_MODE,
                        Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL
                    )
                    Settings.System.putInt(
                        activity.contentResolver,
                        Settings.System.SCREEN_BRIGHTNESS,
                        value
                    )
                    "Screen brightness set to $pct percent."
                } catch (e: Exception) {
                    "Could not change brightness: ${e.message}"
                }
            }

            "set_ringer_mode" -> {
                val mode = a.optString("mode", "normal").lowercase(Locale.ENGLISH)
                val am = activity.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                val nm = activity.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                if (mode == "silent" && !nm.isNotificationPolicyAccessGranted) {
                    safeStart(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
                    return "Do Not Disturb access is needed for silent mode. Opened settings so the user can allow it."
                }
                return try {
                    am.ringerMode = when (mode) {
                        "silent" -> AudioManager.RINGER_MODE_SILENT
                        "vibrate" -> AudioManager.RINGER_MODE_VIBRATE
                        else -> AudioManager.RINGER_MODE_NORMAL
                    }
                    "Ringer mode set to $mode."
                } catch (e: Exception) {
                    "Could not change ringer mode: ${e.message}"
                }
            }

            "battery_status" -> batterySummary()

            "device_status" -> {
                val am = activity.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                val mediaPct = (am.getStreamVolume(AudioManager.STREAM_MUSIC) * 100) /
                    am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                val ringPct = (am.getStreamVolume(AudioManager.STREAM_RING) * 100) /
                    am.getStreamMaxVolume(AudioManager.STREAM_RING).coerceAtLeast(1)
                val now = SimpleDateFormat("EEEE, dd MMM yyyy hh:mm a", Locale.ENGLISH).format(Date())
                "$now. ${batterySummary()} Network: ${networkSummary()}. Ringer: ${ringerSummary()}. " +
                    "Media volume: $mediaPct%. Ring volume: $ringPct%."
            }

            "open_settings" -> openSettingsSection(a.optString("section", "general"))

            "take_photo" -> {
                if (safeStart(Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA))) "Camera opened."
                else if (safeStart(Intent(MediaStore.ACTION_IMAGE_CAPTURE))) "Camera opened."
                else "No camera app found."
            }

            "system_action" -> RadhaAccessibilityService.perform(a.optString("action"))

            "save_note" -> {
                val txt = a.optString("text").trim()
                if (txt.isBlank()) return "Note text is empty."
                val arr = loadNotes()
                val stamp = SimpleDateFormat("dd MMM HH:mm", Locale.ENGLISH).format(Date())
                arr.put(JSONObject().put("text", txt).put("time", stamp))
                saveNotes(arr)
                "Saved note #${arr.length()}: $txt"
            }

            "get_notes" -> {
                val arr = loadNotes()
                if (arr.length() == 0) return "No notes saved yet."
                buildString {
                    for (i in 0 until arr.length()) {
                        val o = arr.getJSONObject(i)
                        append("${i + 1}. ${o.optString("text")} (${o.optString("time")})")
                        if (i < arr.length() - 1) append("; ")
                    }
                }
            }

            "delete_note" -> {
                val idx = a.optInt("index", -1)
                if (idx == 0) {
                    saveNotes(JSONArray())
                    return "All saved notes cleared."
                }
                val arr = loadNotes()
                if (idx !in 1..arr.length()) return "Invalid note number. Total notes: ${arr.length()}."
                val updated = JSONArray()
                for (i in 0 until arr.length()) {
                    if (i != idx - 1) updated.put(arr.get(i))
                }
                saveNotes(updated)
                "Deleted note #$idx."
            }

            else -> "Unknown tool: $name"
        }
    }
}
