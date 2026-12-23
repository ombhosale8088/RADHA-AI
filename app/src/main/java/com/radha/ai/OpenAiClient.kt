package com.radha.ai

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class ToolEvent(val name: String, val summary: String)

data class AiResponse(val reply: String, val toolEvents: List<ToolEvent>)

object OpenAiClient {
    const val DEFAULT_MODEL = "gpt-4o-mini"
    val SUPPORTED_MODELS = arrayOf("gpt-4o-mini", "gpt-4o")

    private val historyLock = Any()
    private val history = JSONArray()

    private const val MAX_HISTORY_MESSAGES = 20
    private const val MAX_TOOL_ROUNDS = 6

    private val tools by lazy {
        JSONArray(
            """[
{"type":"function","function":{"name":"open_app","description":"Open an installed Android app by name (English, Marathi, or Hindi common name).","parameters":{"type":"object","properties":{"name":{"type":"string"}},"required":["name"]}}},
{"type":"function","function":{"name":"list_installed_apps","description":"List installed launchable apps on the phone so you can pick the exact app name.","parameters":{"type":"object","properties":{"filter":{"type":"string","description":"Optional substring filter"}},"required":[]}}},
{"type":"function","function":{"name":"call_contact","description":"Prepare a phone call to a contact name or phone number. Shows a confirmation dialog on screen.","parameters":{"type":"object","properties":{"name_or_number":{"type":"string"}},"required":["name_or_number"]}}},
{"type":"function","function":{"name":"whatsapp_message","description":"Open a WhatsApp chat with a contact name or number and a drafted message. The user presses Send.","parameters":{"type":"object","properties":{"contact":{"type":"string"},"message":{"type":"string"}},"required":["contact","message"]}}},
{"type":"function","function":{"name":"send_sms","description":"Open the SMS app with a recipient and drafted message. The user presses Send.","parameters":{"type":"object","properties":{"contact":{"type":"string"},"message":{"type":"string"}},"required":["contact","message"]}}},
{"type":"function","function":{"name":"send_email","description":"Open the email app with a drafted email. The user presses Send.","parameters":{"type":"object","properties":{"to":{"type":"string"},"subject":{"type":"string"},"body":{"type":"string"}},"required":["to"]}}},
{"type":"function","function":{"name":"set_alarm","description":"Set an alarm on the phone using 24-hour clock format.","parameters":{"type":"object","properties":{"hour":{"type":"integer","minimum":0,"maximum":23},"minute":{"type":"integer","minimum":0,"maximum":59},"label":{"type":"string"}},"required":["hour","minute"]}}},
{"type":"function","function":{"name":"set_timer","description":"Start a countdown timer.","parameters":{"type":"object","properties":{"seconds":{"type":"integer","minimum":1},"label":{"type":"string"}},"required":["seconds"]}}},
{"type":"function","function":{"name":"create_calendar_event","description":"Open the Calendar app pre-filled with a reminder or event for the user to confirm and save.","parameters":{"type":"object","properties":{"title":{"type":"string"},"description":{"type":"string"},"minutes_from_now":{"type":"integer","minimum":1},"duration_minutes":{"type":"integer","minimum":5}},"required":["title"]}}},
{"type":"function","function":{"name":"open_url","description":"Open a website URL in the browser.","parameters":{"type":"object","properties":{"url":{"type":"string"}},"required":["url"]}}},
{"type":"function","function":{"name":"web_search","description":"Search Google in the browser.","parameters":{"type":"object","properties":{"query":{"type":"string"}},"required":["query"]}}},
{"type":"function","function":{"name":"youtube_search","description":"Search or play videos on YouTube.","parameters":{"type":"object","properties":{"query":{"type":"string"}},"required":["query"]}}},
{"type":"function","function":{"name":"navigate_maps","description":"Open Google Maps navigation or place search.","parameters":{"type":"object","properties":{"destination":{"type":"string"},"mode":{"type":"string","enum":["driving","walking","transit","search"]}},"required":["destination"]}}},
{"type":"function","function":{"name":"play_media","description":"Search and play music or control media playback.","parameters":{"type":"object","properties":{"action":{"type":"string","enum":["search","play_pause","next","previous"]},"query":{"type":"string"}},"required":["action"]}}},
{"type":"function","function":{"name":"flashlight","description":"Turn the phone flashlight on or off.","parameters":{"type":"object","properties":{"on":{"type":"boolean"}},"required":["on"]}}},
{"type":"function","function":{"name":"set_volume","description":"Adjust device volume. Use stream=media|ring|alarm|call and either percent (0-100) or direction (up|down|mute).","parameters":{"type":"object","properties":{"stream":{"type":"string","enum":["media","ring","alarm","call"]},"percent":{"type":"integer","minimum":0,"maximum":100},"direction":{"type":"string","enum":["up","down","mute"]}},"required":["stream"]}}},
{"type":"function","function":{"name":"set_brightness","description":"Set screen brightness percentage (0-100). Requires Modify System Settings permission.","parameters":{"type":"object","properties":{"percent":{"type":"integer","minimum":0,"maximum":100}},"required":["percent"]}}},
{"type":"function","function":{"name":"set_ringer_mode","description":"Set phone ringer mode to normal, vibrate, or silent.","parameters":{"type":"object","properties":{"mode":{"type":"string","enum":["normal","vibrate","silent"]}},"required":["mode"]}}},
{"type":"function","function":{"name":"battery_status","description":"Get the current battery percentage and charging status.","parameters":{"type":"object","properties":{}}}},
{"type":"function","function":{"name":"device_status","description":"Get current time, date, battery, network, volume, and ringer status.","parameters":{"type":"object","properties":{}}}},
{"type":"function","function":{"name":"open_settings","description":"Open a specific Android Settings page or floating quick panel.","parameters":{"type":"object","properties":{"section":{"type":"string","enum":["general","wifi","internet_panel","bluetooth","airplane","display","sound","volume_panel","battery","location","apps","notifications","voice_assistant","accessibility","dnd","write_settings"]}},"required":["section"]}}},
{"type":"function","function":{"name":"take_photo","description":"Open the camera app to take a photo.","parameters":{"type":"object","properties":{}}}},
{"type":"function","function":{"name":"system_action","description":"Perform a global system action via the optional RADHA Accessibility Service: back, home, recents, notifications, quick_settings, lock_screen, or screenshot.","parameters":{"type":"object","properties":{"action":{"type":"string","enum":["back","home","recents","notifications","quick_settings","lock_screen","screenshot"]}},"required":["action"]}}},
{"type":"function","function":{"name":"save_note","description":"Save a short personal note or memory locally on the phone.","parameters":{"type":"object","properties":{"text":{"type":"string"}},"required":["text"]}}},
{"type":"function","function":{"name":"get_notes","description":"Read all saved local personal notes.","parameters":{"type":"object","properties":{}}}},
{"type":"function","function":{"name":"delete_note","description":"Delete a saved note by 1-based index or clear all with index=0.","parameters":{"type":"object","properties":{"index":{"type":"integer","minimum":0}},"required":["index"]}}}
]"""
        )
    }

    fun clearHistory() {
        synchronized(historyLock) {
            while (history.length() > 0) history.remove(0)
        }
    }

    fun verifyKey(key: String): String? {
        val c = URL("https://api.openai.com/v1/models").openConnection() as HttpURLConnection
        return try {
            c.requestMethod = "GET"
            c.connectTimeout = 12000
            c.readTimeout = 12000
            c.setRequestProperty("Authorization", "Bearer $key")
            val code = c.responseCode
            if (code in 200..299) null
            else {
                val text = c.errorStream?.bufferedReader()?.use { it.readText() } ?: ""
                val msg = try {
                    JSONObject(text).getJSONObject("error").getString("message")
                } catch (_: Exception) {
                    "HTTP $code"
                }
                msg.take(120)
            }
        } catch (e: Exception) {
            e.message ?: "Network error"
        } finally {
            c.disconnect()
        }
    }

    private fun post(key: String, body: JSONObject): JSONObject {
        val c = URL("https://api.openai.com/v1/chat/completions").openConnection() as HttpURLConnection
        try {
            c.requestMethod = "POST"
            c.connectTimeout = 20000
            c.readTimeout = 60000
            c.setRequestProperty("Authorization", "Bearer $key")
            c.setRequestProperty("Content-Type", "application/json")
            c.doOutput = true
            c.outputStream.use { it.write(body.toString().toByteArray()) }
            val code = c.responseCode
            val stream = if (code in 200..299) c.inputStream else c.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() } ?: ""
            if (code !in 200..299) {
                val msg = try {
                    JSONObject(text).getJSONObject("error").getString("message")
                } catch (e: Exception) {
                    text.take(150).ifBlank { "Empty error response" }
                }
                throw Exception("HTTP $code: $msg")
            }
            return JSONObject(text)
        } finally {
            c.disconnect()
        }
    }

    fun chat(
        key: String,
        model: String,
        langName: String,
        userText: String,
        exec: (String, JSONObject) -> String
    ): AiResponse {
        val now = SimpleDateFormat("EEEE, dd MMM yyyy HH:mm", Locale.ENGLISH).format(Date())
        val systemPrompt =
            "You are RADHA AI, a fast, warm, and highly capable female personal voice assistant on the user's " +
                "Android phone — similar to Siri on iPhone or Bixby on Samsung. " +
                "Always reply naturally in $langName. Keep spoken replies concise (1-3 short sentences), " +
                "no markdown, no asterisks, no emojis. " +
                "You can manage the phone using the available tools: calls, WhatsApp/SMS/email drafts, alarms, " +
                "timers, calendar events, apps, YouTube, Google Maps, music playback, flashlight, volume, " +
                "brightness, ringer mode, battery/device status, settings panels, camera, notes, and system actions. " +
                "If a user asks for multiple tasks in one sentence, call multiple tools in sequence. " +
                "Important safety rules: Calls show a confirmation dialog; WhatsApp, SMS, and email open pre-filled " +
                "drafts so the user presses Send. Never claim a call was placed or a message was sent unless the tool " +
                "result confirms it. Never claim an action succeeded if the tool returned an error or permission request. " +
                "If a permission or Accessibility toggle is needed, clearly tell the user what to enable. " +
                "Current local date & time: $now."

        val msgs = JSONArray()
        msgs.put(JSONObject().put("role", "system").put("content", systemPrompt))
        synchronized(historyLock) {
            for (i in 0 until history.length()) msgs.put(history.get(i))
        }
        msgs.put(JSONObject().put("role", "user").put("content", userText))

        val events = mutableListOf<ToolEvent>()
        var reply = ""
        val chosenModel = if (model in SUPPORTED_MODELS) model else DEFAULT_MODEL

        for (round in 0 until MAX_TOOL_ROUNDS) {
            val body = JSONObject()
                .put("model", chosenModel)
                .put("messages", msgs)
                .put("tools", tools)
                .put("temperature", 0.4)
            val msg = post(key, body)
                .getJSONArray("choices")
                .getJSONObject(0)
                .getJSONObject("message")
            msgs.put(msg)

            val calls = msg.optJSONArray("tool_calls")
            if (calls == null || calls.length() == 0) {
                reply = if (msg.isNull("content")) "" else msg.getString("content").trim()
                break
            }

            for (i in 0 until calls.length()) {
                val call = calls.getJSONObject(i)
                val f = call.getJSONObject("function")
                val fnName = f.getString("name")
                val args = try {
                    JSONObject(f.getString("arguments"))
                } catch (e: Exception) {
                    JSONObject()
                }
                val result = try {
                    exec(fnName, args)
                } catch (e: Exception) {
                    "Failed: ${e.message ?: "Unknown error"}"
                }
                events.add(ToolEvent(fnName, result.take(90)))
                msgs.put(
                    JSONObject()
                        .put("role", "tool")
                        .put("tool_call_id", call.getString("id"))
                        .put("content", result)
                )
            }
        }

        if (reply.isBlank()) {
            reply = if (events.isNotEmpty()) events.last().summary else "Done."
        }

        synchronized(historyLock) {
            history.put(JSONObject().put("role", "user").put("content", userText))
            history.put(JSONObject().put("role", "assistant").put("content", reply))
            while (history.length() > MAX_HISTORY_MESSAGES) history.remove(0)
        }
        return AiResponse(reply, events)
    }
}
