package com.radha.ai

import android.Manifest
import android.animation.ValueAnimator
import android.app.Activity
import android.app.AlertDialog
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService
import android.speech.RecognitionListener
import android.speech.RecognitionService
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.text.InputType
import android.util.Base64
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.animation.LinearInterpolator
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import java.util.Locale

// ---------------------------------------------------------------- ORB

class OrbView(c: Context) : View(c) {
    var state = 0 // 0 idle, 1 listening, 2 thinking, 3 speaking
    var level = 0f
    private var t = 0f
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private var avatar: Bitmap? = null
    private var avatarShader: BitmapShader? = null
    private val avatarPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val avatarMatrix = Matrix()

    fun setAvatar(b: Bitmap) {
        avatar = b
        avatarShader = BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        avatarPaint.shader = avatarShader
        invalidate()
    }

    private val anim = ValueAnimator.ofFloat(0f, 360f).apply {
        duration = 5000
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener { t = it.animatedValue as Float; invalidate() }
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); anim.start() }
    override fun onDetachedFromWindow() { anim.cancel(); super.onDetachedFromWindow() }

    override fun onDraw(cv: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val r = minOf(width, height) / 2f
        val accent = when (state) {
            1 -> 0xFF22D3EE.toInt()
            2 -> 0xFFA855F7.toInt()
            3 -> 0xFF34D399.toInt()
            else -> 0xFF3B82F6.toInt()
        }
        level *= 0.9f
        val rad = Math.toRadians(t.toDouble() * (if (state == 3) 12 else 3))
        val pulse = Math.sin(rad).toFloat() * (if (state == 3) 0.05f else 0.025f) +
            (level.coerceIn(0f, 10f) / 10f) * 0.1f

        // outer glow
        p.style = Paint.Style.FILL
        p.shader = RadialGradient(
            cx, cy, r,
            intArrayOf((accent and 0x00FFFFFF) or 0x66000000, accent and 0x00FFFFFF),
            null, Shader.TileMode.CLAMP
        )
        cv.drawCircle(cx, cy, r, p)

        // core
        val core = r * 0.58f * (1f + pulse)
        p.shader = RadialGradient(
            cx, cy - core * 0.3f, core * 1.2f,
            intArrayOf(0xFF1E3A8A.toInt(), 0xFF050B2E.toInt()),
            null, Shader.TileMode.CLAMP
        )
        cv.drawCircle(cx, cy, core, p)
        p.shader = null
        p.style = Paint.Style.STROKE
        p.strokeWidth = 3f
        p.color = accent
        cv.drawCircle(cx, cy, core, p)

        // rotating arcs
        val speed = if (state == 2) 4f else 1f
        p.strokeCap = Paint.Cap.ROUND
        p.strokeWidth = 7f
        p.color = Color.WHITE
        val r1 = r * 0.74f
        rect.set(cx - r1, cy - r1, cx + r1, cy + r1)
        cv.drawArc(rect, t * speed, 90f, false, p)
        p.color = accent
        p.strokeWidth = 5f
        val r2 = r * 0.84f
        rect.set(cx - r2, cy - r2, cx + r2, cy + r2)
        cv.drawArc(rect, -t * speed * 1.4f, 70f, false, p)
        cv.drawArc(rect, -t * speed * 1.4f + 180f, 40f, false, p)

        // avatar (or text label if image missing)
        val av = avatar
        if (av != null && av.width > 0 && av.height > 0) {
            val inner = core * 0.94f
            val scale = maxOf((inner * 2f) / av.width, (inner * 2f) / av.height)
            avatarMatrix.reset()
            avatarMatrix.setScale(scale, scale)
            avatarMatrix.postTranslate(cx - (av.width * scale) / 2f, cy - (av.height * scale) / 2f)
            avatarShader?.setLocalMatrix(avatarMatrix)
            cv.drawCircle(cx, cy, inner, avatarPaint)
        } else {
            p.style = Paint.Style.FILL
            p.color = Color.WHITE
            p.textAlign = Paint.Align.CENTER
            p.typeface = Typeface.DEFAULT_BOLD
            p.textSize = core * 0.34f
            cv.drawText("RADHA", cx, cy + p.textSize * 0.35f, p)
        }
    }
}

// ---------------------------------------------------------------- ACTIVITY

class MainActivity : Activity(), TextToSpeech.OnInitListener {
    private lateinit var orb: OrbView
    private lateinit var status: TextView
    private lateinit var chatScroll: ScrollView
    private lateinit var chatContainer: LinearLayout
    private lateinit var wakeChip: TextView
    private lateinit var inputBox: EditText
    private lateinit var controller: DeviceController

    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var recognizer: SpeechRecognizer? = null
    private val ui = Handler(Looper.getMainLooper())
    private var busy = false
    private var relisten = false
    private var pendingCommand: String? = null

    private val prefs by lazy { getSharedPreferences("radha", MODE_PRIVATE) }
    private val langs = arrayOf("en-IN" to "English", "mr-IN" to "मराठी", "hi-IN" to "हिन्दी")

    private fun dp(v: Int) =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    private fun key() = prefs.getString("key", "") ?: ""
    private fun model() = prefs.getString("model", OpenAiClient.DEFAULT_MODEL) ?: OpenAiClient.DEFAULT_MODEL
    private fun wakeEnabled() = prefs.getBoolean("wake_enabled", false)
    private fun langIdx() = prefs.getInt("lang", 1).coerceIn(0, langs.size - 1) // default Marathi
    private fun langTag() = langs[langIdx()].first
    private fun langName() = langs[langIdx()].second

    private fun chip(txt: String, bgHex: String = "#14204A", borderHex: String = "#3B82F6", click: (TextView) -> Unit): TextView =
        TextView(this).apply {
            text = txt
            setTextColor(Color.WHITE)
            textSize = 13f
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(10), dp(10), dp(10))
            background = GradientDrawable().apply {
                cornerRadius = dp(20).toFloat()
                setColor(Color.parseColor(bgHex))
                setStroke(dp(1), Color.parseColor(borderHex))
            }
            setOnClickListener { click(this) }
        }

    private fun updateWakeChip() {
        val on = wakeEnabled()
        wakeChip.text = if (on) "हे राधा: ON" else "हे राधा: OFF"
        wakeChip.background = GradientDrawable().apply {
            cornerRadius = dp(20).toFloat()
            setColor(Color.parseColor(if (on) "#064E3B" else "#14204A"))
            setStroke(dp(1), Color.parseColor(if (on) "#34D399" else "#3B82F6"))
        }
    }

    private fun addBubble(text: String, isUser: Boolean, isBadge: Boolean = false) {
        val tv = TextView(this).apply {
            this.text = text
            textSize = if (isBadge) 12f else 15f
            setTextColor(
                when {
                    isBadge -> Color.parseColor("#A7F3D0")
                    isUser -> Color.WHITE
                    else -> Color.parseColor("#E5E7EB")
                }
            )
            setPadding(dp(if (isBadge) 10 else 14), dp(if (isBadge) 5 else 9), dp(if (isBadge) 10 else 14), dp(if (isBadge) 5 else 9))
            background = GradientDrawable().apply {
                cornerRadius = dp(if (isBadge) 12 else 16).toFloat()
                setColor(
                    Color.parseColor(
                        when {
                            isBadge -> "#064E3B"
                            isUser -> "#1D4ED8"
                            else -> "#111827"
                        }
                    )
                )
                if (!isUser && !isBadge) setStroke(dp(1), Color.parseColor("#1E3A8A"))
            }
        }
        val lp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = if (isUser) Gravity.END else Gravity.START
            topMargin = dp(if (isBadge) 3 else 7)
            bottomMargin = dp(2)
            if (isUser) leftMargin = dp(48) else rightMargin = dp(48)
        }
        chatContainer.addView(tv, lp)
        chatScroll.post { chatScroll.fullScroll(View.FOCUS_DOWN) }
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        controller = DeviceController(this) { msg ->
            ui.post { status.text = msg }
        }

        val bg = Color.parseColor("#05070F")
        window.statusBarColor = bg
        window.navigationBarColor = bg

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setBackgroundColor(bg)
            setPadding(dp(14), dp(28), dp(14), dp(14))
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val title = TextView(this).apply {
            text = "RADHA AI"
            setTextColor(Color.WHITE)
            textSize = 19f
            letterSpacing = 0.2f
            typeface = Typeface.DEFAULT_BOLD
        }
        val modelBadge = TextView(this).apply {
            text = "  • ${model()}"
            setTextColor(Color.parseColor("#60A5FA"))
            textSize = 12f
        }
        header.addView(title)
        header.addView(modelBadge)

        orb = OrbView(this).apply { setOnClickListener { listen() } }
        try {
            val bytes = Base64.decode(Avatar.B64, Base64.DEFAULT)
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.let { orb.setAvatar(it) }
        } catch (_: Exception) {
        }

        status = TextView(this).apply {
            text = "ऑर्बवर टॅप करा किंवा 'हे राधा' म्हणा"
            setTextColor(Color.parseColor("#7DD3FC"))
            textSize = 14f
            gravity = Gravity.CENTER
            setPadding(0, dp(4), 0, dp(6))
        }

        chatContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(4), dp(4), dp(4), dp(8))
        }
        chatScroll = ScrollView(this).apply { addView(chatContainer) }
        addBubble("नमस्कार! मी राधा. फोन कॉल, WhatsApp, SMS, अलार्म, टायमर, Maps, YouTube, व्हॉल्यूम, फ्लॅशलाइट, नोट्स — काहीही सांगा!", false)

        // Text input bar
        val inputRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(6), 0, dp(8))
        }
        inputBox = EditText(this).apply {
            hint = "इथे टाईप करा..."
            setHintTextColor(Color.parseColor("#64748B"))
            setTextColor(Color.WHITE)
            textSize = 14f
            setSingleLine()
            imeOptions = EditorInfo.IME_ACTION_SEND
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = GradientDrawable().apply {
                cornerRadius = dp(22).toFloat()
                setColor(Color.parseColor("#0F172A"))
                setStroke(dp(1), Color.parseColor("#334155"))
            }
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEND) {
                    sendTypedText(); true
                } else false
            }
        }
        val sendBtn = chip("पाठवा", "#2563EB", "#60A5FA") { sendTypedText() }
        inputRow.addView(inputBox, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            rightMargin = dp(8)
        })
        inputRow.addView(sendBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        // Quick controls row
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        val talk = chip("🎤 बोला") { listen() }
        val lang = chip(langName()) { v ->
            prefs.edit().putInt("lang", (langIdx() + 1) % langs.size).apply()
            v.text = langName()
            applyTtsLang()
        }
        wakeChip = chip("हे राधा") { toggleWakeMode() }
        updateWakeChip()
        val set = chip("⚙") { showSettings(modelBadge) }

        val lp = { w: Float ->
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, w).apply {
                setMargins(dp(3), 0, dp(3), 0)
            }
        }
        row.addView(talk, lp(1.1f))
        row.addView(lang, lp(1.0f))
        row.addView(wakeChip, lp(1.25f))
        row.addView(set, lp(0.6f))

        root.addView(header)
        root.addView(orb, LinearLayout.LayoutParams(dp(205), dp(205)).apply { topMargin = dp(8) })
        root.addView(status)
        root.addView(chatScroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(inputRow)
        root.addView(row)
        setContentView(root)

        tts = TextToSpeech(this, this)

        if (key().isBlank()) showSettings(modelBadge)
        else if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) askPerms()

        handleIntent(intent)
    }

    private fun sendTypedText() {
        val txt = inputBox.text.toString().trim()
        if (txt.isBlank()) return
        inputBox.setText("")
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(inputBox.windowToken, 0)
        handle(txt, speakReply = true, allowRelisten = false)
    }

    override fun onResume() {
        super.onResume()
        RadhaWakeService.pause(this)
        updateWakeChip()
        pendingCommand?.let { cmd ->
            pendingCommand = null
            ui.postDelayed({ handle(cmd, speakReply = true, allowRelisten = false) }, 300)
        }
    }

    override fun onPause() {
        super.onPause()
        if (wakeEnabled() && checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            if (RadhaWakeService.isRunning) RadhaWakeService.resume(this)
            else try { RadhaWakeService.start(this) } catch (_: Exception) {}
        }
    }

    override fun onNewIntent(i: Intent) {
        super.onNewIntent(i)
        setIntent(i)
        handleIntent(i)
    }

    private fun handleIntent(i: Intent?) {
        if (i == null) return
        val cmd = i.getStringExtra(RadhaWakeService.EXTRA_COMMAND)
        if (!cmd.isNullOrBlank()) {
            i.removeExtra(RadhaWakeService.EXTRA_COMMAND)
            pendingCommand = cmd
            return
        }
        if (i.getBooleanExtra("listen", false) || i.action == Intent.ACTION_ASSIST) {
            i.removeExtra("listen")
            ui.postDelayed({ listen() }, 650)
        }
    }

    override fun onDestroy() {
        ui.removeCallbacksAndMessages(null)
        recognizer?.destroy()
        tts?.shutdown()
        super.onDestroy()
    }

    // ----- Wake word toggle
    private fun toggleWakeMode() {
        val enable = !wakeEnabled()
        if (enable && checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            askPerms()
            status.text = "मायक्रोफोन परमिशन दिल्यावर पुन्हा चालू करा."
            return
        }
        prefs.edit().putBoolean("wake_enabled", enable).apply()
        if (enable) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) {
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 3)
            }
            try {
                RadhaWakeService.start(this)
                status.text = "'हे राधा' बॅकग्राउंडमध्ये तयार राहील."
            } catch (e: Exception) {
                prefs.edit().putBoolean("wake_enabled", false).apply()
                status.text = "वेक सर्व्हिस सुरू झाली नाही: ${e.message}"
            }
        } else {
            RadhaWakeService.stop(this)
            status.text = "'हे राधा' वेक मोड बंद केला."
        }
        updateWakeChip()
    }

    // ----- TTS
    override fun onInit(s: Int) {
        ttsReady = s == TextToSpeech.SUCCESS
        if (!ttsReady) return
        applyTtsLang()
        tts?.setPitch(1.08f)
        tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) { ui.post { orb.state = 3 } }
            override fun onDone(id: String?) { ui.post { finishSpeak() } }
            @Deprecated("Deprecated in Java")
            override fun onError(id: String?) { ui.post { finishSpeak() } }
        })
    }

    private fun applyTtsLang() {
        val r = tts?.setLanguage(Locale.forLanguageTag(langTag()))
        if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) {
            tts?.language = Locale.getDefault()
        }
    }

    private fun speak(text: String, again: Boolean) {
        relisten = again
        busy = true
        if (!ttsReady) { finishSpeak(); return }
        val r = tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "radha")
        if (r == null || r == TextToSpeech.ERROR) {
            relisten = false
            finishSpeak()
        }
    }

    private fun finishSpeak() {
        orb.state = 0
        busy = false
        status.text = "ऑर्बवर टॅप करा किंवा 'हे राधा' म्हणा"
        if (relisten) { relisten = false; listen() }
    }

    // ----- Speech recognition
    private fun listen() {
        if (busy) return
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            askPerms(); return
        }
        if (key().isBlank()) {
            status.text = "कृपया आधी तुमची OpenAI API key जोडा."
            showSettings(null); return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            status.text = "या फोनवर Speech Recognition उपलब्ध नाही."; return
        }
        RadhaWakeService.pause(this)
        tts?.stop()
        recognizer?.destroy()
        val r = SpeechRecognizer.createSpeechRecognizer(this)
        recognizer = r
        r.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(p: Bundle?) { status.text = "ऐकत आहे…" }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rms: Float) { orb.level = maxOf(orb.level, rms) }
            override fun onBufferReceived(b: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onEvent(t: Int, p: Bundle?) {}
            override fun onPartialResults(p: Bundle?) {
                val t = p?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                if (!t.isNullOrBlank()) status.text = t
            }
            override fun onError(e: Int) {
                orb.state = 0
                status.text = when (e) {
                    SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT ->
                        "काही ऐकू आले नाही. पुन्हा टॅप करा."
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "मायक्रोफोन परमिशन नाही."
                    SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "इंटरनेट समस्या."
                    else -> "स्पीच एरर ($e). पुन्हा प्रयत्न करा."
                }
            }
            override fun onResults(res: Bundle?) {
                val t = res?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                if (t.isNullOrBlank()) {
                    orb.state = 0
                    status.text = "ऑर्बवर टॅप करा किंवा 'हे राधा' म्हणा"
                } else handle(t, speakReply = true, allowRelisten = true)
            }
        })
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, langTag())
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        orb.state = 1
        status.text = "ऐकत आहे…"
        r.startListening(i)
    }

    private fun handle(text: String, speakReply: Boolean, allowRelisten: Boolean) {
        val low = text.lowercase(Locale.getDefault())
        addBubble(text, isUser = true)

        if (low.contains("goodbye") || low.contains("good bye") || low == "stop" ||
            low.contains("बाय") || low.contains("थांब")
        ) {
            val bye = if (langTag() == "mr-IN") "ठीक आहे, बाय!" else "Goodbye."
            addBubble(bye, isUser = false)
            if (speakReply) speak(bye, false)
            return
        }

        // Fast local offline command check (battery, torch, time, volume, home/back/screenshot)
        val offline = controller.tryOfflineCommand(text)
        if (offline != null) {
            addBubble("⚡ Local: $offline", isUser = false, isBadge = true)
            addBubble(offline, isUser = false)
            if (speakReply) speak(offline, allowRelisten)
            return
        }

        if (key().isBlank()) {
            status.text = "कृपया आधी Settings मध्ये OpenAI API key टाका."
            showSettings(null)
            return
        }

        busy = true
        orb.state = 2
        status.text = "विचार करत आहे…"
        Thread {
            var res: AiResponse? = null
            var err: String? = null
            try {
                res = OpenAiClient.chat(key(), model(), langName(), text) { n, a ->
                    controller.executeTool(n, a)
                }
            } catch (e: Exception) {
                err = e.message ?: "Unknown error"
            }
            ui.post {
                if (isFinishing || isDestroyed) return@post
                if (err != null) {
                    val msg = "माफ करा, उत्तर मिळाले नाही: $err"
                    addBubble(msg, isUser = false)
                    if (speakReply) speak(msg, false) else finishSpeak()
                } else {
                    val r = res!!
                    for (ev in r.toolEvents) {
                        addBubble("✓ ${ev.name}: ${ev.summary}", isUser = false, isBadge = true)
                    }
                    val answer = r.reply.ifBlank { "झाले." }
                    addBubble(answer, isUser = false)
                    if (speakReply) speak(answer, allowRelisten) else finishSpeak()
                }
            }
        }.start()
    }

    // ----- Permissions & Settings
    private fun askPerms() {
        val perms = mutableListOf(
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.READ_CONTACTS,
            Manifest.permission.CALL_PHONE
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        requestPermissions(perms.toTypedArray(), 1)
    }

    private fun safeOpenSettings(intent: Intent) {
        try {
            startActivity(intent)
        } catch (_: Exception) {
            status.text = "ही सेटिंग या फोनवर उपलब्ध नाही."
        }
    }

    private fun showSettings(modelBadge: TextView?) {
        val sv = ScrollView(this)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(8))
        }
        sv.addView(box)

        box.addView(TextView(this).apply {
            text = "OpenAI API Key (फोनवर एकदाच सेव्ह होते)"
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
        })
        val et = EditText(this).apply {
            hint = "sk-..."
            setText(key())
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setSingleLine()
        }
        box.addView(et)

        val keyStatus = TextView(this).apply {
            text = if (key().isBlank()) "अजून Key टाकलेली नाही." else "Key सेव्ह आहे. 'तपासा' वर क्लिक करून खात्री करा."
            textSize = 12f
            setTextColor(Color.parseColor("#93C5FD"))
            setPadding(0, dp(2), 0, dp(4))
        }
        box.addView(keyStatus)

        val keyBtnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        val pasteBtn = Button(this).apply {
            text = "📋 Paste Key"
            setOnClickListener {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                val clip = cm.primaryClip?.getItemAt(0)?.text?.toString()?.trim()
                if (!clip.isNullOrBlank()) {
                    et.setText(clip)
                    keyStatus.text = "Key पेस्ट झाली! आता 'तपासा' किंवा 'सेव्ह करा' दाबा."
                } else {
                    keyStatus.text = "क्लिपबोर्डवर काहीही सापडले नाही."
                }
            }
        }
        val testBtn = Button(this).apply {
            text = "✓ Key तपासा"
            setOnClickListener {
                val k = et.text.toString().trim()
                if (k.isBlank()) {
                    keyStatus.text = "आधी Key पेस्ट करा."
                    return@setOnClickListener
                }
                keyStatus.text = "तपासत आहे…"
                Thread {
                    val err = OpenAiClient.verifyKey(k)
                    ui.post {
                        if (isFinishing || isDestroyed) return@post
                        keyStatus.text = if (err == null) {
                            "✓ Key चालू आहे! आता 'सेव्ह करा' दाबा."
                        } else {
                            "✗ Key एरर: $err"
                        }
                    }
                }.start()
            }
        }
        keyBtnRow.addView(pasteBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        keyBtnRow.addView(testBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        box.addView(keyBtnRow)

        box.addView(TextView(this).apply {
            text = "\nAI मॉडल निवडा"
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
        })
        val rg = RadioGroup(this)
        val rbMini = RadioButton(this).apply {
            id = View.generateViewId()
            text = "gpt-4o-mini (फास्ट व स्वस्त — शिफारस)"
        }
        val rb4o = RadioButton(this).apply {
            id = View.generateViewId()
            text = "gpt-4o (अधिक स्मार्ट)"
        }
        rg.addView(rbMini)
        rg.addView(rb4o)
        if (model() == "gpt-4o") rb4o.isChecked = true else rbMini.isChecked = true
        box.addView(rg)

        val wakeSwitch = Switch(this).apply {
            text = "'हे राधा' सतत ऐका (Foreground)"
            isChecked = wakeEnabled()
            setPadding(0, dp(10), 0, dp(10))
        }
        box.addView(wakeSwitch)

        box.addView(Button(this).apply {
            text = "1. सर्व परवानग्या द्या (Mic / Contacts / Call)"
            setOnClickListener { askPerms() }
        })
        box.addView(Button(this).apply {
            text = "2. Default Assistant निवडा (Power button)"
            setOnClickListener { safeOpenSettings(Intent(Settings.ACTION_VOICE_INPUT_SETTINGS)) }
        })
        val a11yStatus = if (RadhaAccessibilityService.isEnabled()) "ON" else "OFF"
        box.addView(Button(this).apply {
            text = "3. Accessibility सुरू करा ($a11yStatus — Home/Back/Lock/Screenshot)"
            setOnClickListener { safeOpenSettings(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        })
        box.addView(Button(this).apply {
            text = "4. Brightness परवानगी द्या"
            setOnClickListener {
                safeOpenSettings(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:$packageName")))
            }
        })
        box.addView(Button(this).apply {
            text = "5. Silent / DND परवानगी द्या"
            setOnClickListener { safeOpenSettings(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)) }
        })
        box.addView(Button(this).apply {
            text = "चॅट इतिहास साफ करा"
            setOnClickListener {
                OpenAiClient.clearHistory()
                chatContainer.removeAllViews()
                addBubble("चॅट इतिहास साफ केला.", false)
            }
        })

        AlertDialog.Builder(this)
            .setTitle("RADHA AI सेटिंग्ज")
            .setView(sv)
            .setPositiveButton("सेव्ह करा") { _, _ ->
                val newKey = et.text.toString().trim()
                val newModel = if (rb4o.isChecked) "gpt-4o" else "gpt-4o-mini"
                val wantWake = wakeSwitch.isChecked
                prefs.edit()
                    .putString("key", newKey)
                    .putString("model", newModel)
                    .putBoolean("wake_enabled", wantWake)
                    .apply()
                modelBadge?.text = "  • $newModel"
                if (wantWake) {
                    if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                        try { RadhaWakeService.start(this) } catch (_: Exception) {}
                    }
                } else {
                    RadhaWakeService.stop(this)
                }
                updateWakeChip()
                status.text = "सेटिंग्ज सेव्ह झाल्या."
            }
            .setNegativeButton("रद्द करा", null)
            .show()
    }
}

// ---------------------------------------------------------------- ASSISTANT SERVICES

class RadhaInteractionService : VoiceInteractionService()

class RadhaSessionService : VoiceInteractionSessionService() {
    override fun onNewSession(args: Bundle?): VoiceInteractionSession = RadhaSession(this)
}

class RadhaSession(ctx: Context) : VoiceInteractionSession(ctx) {
    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        val i = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .putExtra("listen", true)
        context.startActivity(i)
        hide()
    }
}

class RadhaRecognitionService : RecognitionService() {
    override fun onStartListening(intent: Intent?, cb: Callback?) {}
    override fun onCancel(cb: Callback?) {}
    override fun onStopListening(cb: Callback?) {}
}
