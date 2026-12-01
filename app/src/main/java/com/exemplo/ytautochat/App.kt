package com.exemplo.ytautochat

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.MutableContextWrapper
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import kotlin.random.Random

// ======================= BOT (guarda tudo e roda o timer) =======================
object Bot {
    private const val DESKTOP_UA =
        "Mozilla/5.0 (X11; Linux x86_64; rv:125.0) Gecko/20100101 Firefox/125.0"

    private val DEFAULT_PHRASES = listOf(
        "!tapa", "!gf", "!hetero", "!burro", "!gado", "!cm", "!capa", "!peito",
        "bah", "mas bah", "m...", "...", "ryque pro", "mary chica", "a", "m....",
        "GTA", "like like", "desliga o auto, rz", "."
    )

    private lateinit var app: Context
    private lateinit var prefs: SharedPreferences
    lateinit var ctx: MutableContextWrapper
    lateinit var web: WebView

    private val handler = Handler(Looper.getMainLooper())
    private var inited = false
    private var nextAt = 0L
    private var last = -1
    private var lastMsg = "-"
    private var overlayed = false

    var running = false
        private set
    var info = "Parado"
    var onStatus: (() -> Unit)? = null

    var liveId: String
        get() = prefs.getString("live", "") ?: ""
        set(v) { prefs.edit().putString("live", v).apply() }

    var phrases: List<String>
        get() {
            val s = prefs.getString("phrases", null)
            return if (s.isNullOrBlank()) DEFAULT_PHRASES
            else s.split("\n").map { it.trim() }.filter { it.isNotEmpty() }
        }
        set(v) { prefs.edit().putString("phrases", v.joinToString("\n")).apply() }

    var minS: Int
        get() = prefs.getInt("min", 10)
        set(v) { prefs.edit().putInt("min", v).apply() }

    var maxS: Int
        get() = prefs.getInt("max", 120)
        set(v) { prefs.edit().putInt("max", v).apply() }

    @SuppressLint("SetJavaScriptEnabled")
    fun init(context: Context) {
        if (inited) return
        inited = true
        app = context.applicationContext
        prefs = app.getSharedPreferences("cfg", Context.MODE_PRIVATE)
        ctx = MutableContextWrapper(app)
        web = WebView(ctx).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.useWideViewPort = true
            settings.loadWithOverviewMode = true
            settings.setSupportZoom(true)
            settings.builtInZoomControls = true
            settings.displayZoomControls = false
            settings.userAgentString = DESKTOP_UA
            webViewClient = WebViewClient()
            setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
        }
        CookieManager.getInstance().apply {
            setAcceptCookie(true)
            setAcceptThirdPartyCookies(web, true)
        }
        if (liveId.isNotEmpty()) openChat()
    }

    // Janela invisivel por cima de tudo: mantem o navegador "visivel" para o Android
    fun attachOverlay(): Boolean {
        if (overlayed) return true
        if (!Settings.canDrawOverlays(app)) return false
        val lp = WindowManager.LayoutParams(
            360, 640,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT
        )
        lp.gravity = Gravity.TOP or Gravity.START
        lp.alpha = 0.01f
        return try {
            (app.getSystemService(Context.WINDOW_SERVICE) as WindowManager).addView(web, lp)
            overlayed = true
            true
        } catch (e: Exception) {
            false
        }
    }

    fun detachOverlay() {
        if (!overlayed) return
        try {
            (app.getSystemService(Context.WINDOW_SERVICE) as WindowManager).removeView(web)
        } catch (e: Exception) {
        }
        overlayed = false
    }

    fun extractId(input: String): String {
        val t = input.trim()
        Regex("(?:v=|/live/|youtu\\.be/|/embed/)([A-Za-z0-9_-]{11})").find(t)?.let {
            return it.groupValues[1]
        }
        return if (Regex("[A-Za-z0-9_-]{11}").matches(t)) t else ""
    }

    fun openChat() {
        if (liveId.isNotEmpty()) web.loadUrl("https://www.youtube.com/live_chat?v=$liveId")
    }

    fun openLogin() {
        web.loadUrl("https://accounts.google.com/ServiceLogin?service=youtube&continue=https%3A%2F%2Fwww.youtube.com%2F")
    }

    private fun js(text: String): String = """
        (function(){
          var input = document.querySelector('yt-live-chat-text-input-field-renderer #input');
          var send = document.querySelector('#send-button button');
          if (!input) return 'no-input';
          input.focus();
          input.textContent = ${JSONObject.quote(text)};
          input.dispatchEvent(new Event('input', {bubbles: true}));
          setTimeout(function(){
            if (send) send.click();
            else input.dispatchEvent(new KeyboardEvent('keydown', {key: 'Enter', keyCode: 13, bubbles: true}));
          }, 400);
          return 'ok';
        })();
    """.trimIndent()

    private fun sendNow() {
        val list = phrases
        var n: Int
        do { n = Random.nextInt(list.size) } while (n == last && list.size > 1)
        last = n
        lastMsg = list[n]
        web.resumeTimers()
        web.evaluateJavascript(js(list[n])) { r ->
            if (r != null && r.contains("no-input")) lastMsg = "(chat não carregado)"
        }
    }

    private val tick = Runnable {
        if (running) {
            sendNow()
            schedule()
        }
    }

    private fun schedule() {
        val lo = minS.coerceAtLeast(5)
        val hi = maxOf(maxS, lo)
        val ms = Random.nextLong(lo * 1000L, hi * 1000L + 1)
        nextAt = System.currentTimeMillis() + ms
        handler.postDelayed(tick, ms)
    }

    private val ui = object : Runnable {
        override fun run() {
            if (running) {
                val s = ((nextAt - System.currentTimeMillis()) / 1000).coerceAtLeast(0)
                info = "ON - próximo em ${s}s\nÚltimo: $lastMsg"
            }
            onStatus?.invoke()
            if (running) handler.postDelayed(this, 1000)
        }
    }

    fun start() {
        if (running) return
        if (liveId.isEmpty()) {
            info = "Defina a live em Config"
            onStatus?.invoke()
            return
        }
        running = true
        app.startForegroundService(Intent(app, KeepAliveService::class.java))
        web.resumeTimers()
        sendNow()
        schedule()
        handler.post(ui)
    }

    fun stop() {
        running = false
        handler.removeCallbacks(tick)
        handler.removeCallbacks(ui)
        detachOverlay()
        app.stopService(Intent(app, KeepAliveService::class.java))
        info = "Parado"
        onStatus?.invoke()
    }
}

// ======================= SERVIÇO (mantém o app vivo em segundo plano) =======================
class KeepAliveService : Service() {
    private var wl: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel("bot", "Auto chat", NotificationManager.IMPORTANCE_LOW)
        )
        val pi = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val n = Notification.Builder(this, "bot")
            .setContentTitle("YT Auto Chat")
            .setContentText("Rodando em segundo plano")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentIntent(pi)
            .setOngoing(true)
            .build()

        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(1, n)
        }

        if (wl == null) {
            val pm = getSystemService(PowerManager::class.java)
            wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ytautochat:wl").apply { acquire() }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        wl?.let { if (it.isHeld) it.release() }
        wl = null
        super.onDestroy()
    }
}

// ======================= TELA =======================
class MainActivity : Activity() {
    private lateinit var box: FrameLayout
    private lateinit var status: TextView
    private lateinit var toggle: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Bot.init(this)

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }

        toggle = Button(this).apply {
            setOnClickListener {
                if (Bot.running) {
                    Bot.stop()
                } else {
                    askBatteryOnce()
                    askOverlayOnce()
                    Bot.start()
                }
            }
        }
        val cfg = Button(this).apply { text = "Config"; setOnClickListener { showConfig() } }
        val login = Button(this).apply { text = "Login"; setOnClickListener { Bot.openLogin() } }
        val chat = Button(this).apply { text = "Chat"; setOnClickListener { Bot.openChat() } }
        listOf(toggle, cfg, login, chat).forEach {
            bar.addView(it, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }

        status = TextView(this).apply { setPadding(24, 8, 24, 8) }
        box = FrameLayout(this)

        root.addView(bar)
        root.addView(status)
        root.addView(box, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)

        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
    }

    override fun onStart() {
        super.onStart()
        Bot.detachOverlay()
        Bot.ctx.baseContext = this
        (Bot.web.parent as? ViewGroup)?.removeView(Bot.web)
        box.addView(
            Bot.web,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )
        Bot.web.onResume()
        Bot.onStatus = { render() }
        render()
    }

    override fun onStop() {
        Bot.onStatus = null
        box.removeView(Bot.web)
        Bot.ctx.baseContext = applicationContext
        if (Bot.running) Bot.attachOverlay()
        super.onStop()
    }

    private fun render() {
        toggle.text = if (Bot.running) "Parar" else "Iniciar"
        status.text = Bot.info
    }

    private fun askBatteryOnce() {
        val pm = getSystemService(PowerManager::class.java)
        val sp = getSharedPreferences("cfg", MODE_PRIVATE)
        if (!pm.isIgnoringBatteryOptimizations(packageName) && !sp.getBoolean("askedBat", false)) {
            sp.edit().putBoolean("askedBat", true).apply()
            try {
                startActivity(
                    Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))
                )
            } catch (e: Exception) {
            }
        }
    }

    private fun askOverlayOnce() {
        val sp = getSharedPreferences("cfg", MODE_PRIVATE)
        if (!Settings.canDrawOverlays(this) && !sp.getBoolean("askedOverlay", false)) {
            sp.edit().putBoolean("askedOverlay", true).apply()
            Toast.makeText(this, "Ative 'Exibir sobre outros apps' para o YT Auto Chat", Toast.LENGTH_LONG).show()
            try {
                startActivity(
                    Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
                )
            } catch (e: Exception) {
            }
        }
    }

    private fun showConfig() {
        fun field(hintText: String, value: String, multi: Boolean = false, num: Boolean = false) =
            EditText(this@MainActivity).apply {
                hint = hintText
                setText(value)
                if (multi) {
                    minLines = 6
                    gravity = Gravity.TOP
                    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
                }
                if (num) inputType = InputType.TYPE_CLASS_NUMBER
            }

        val link = field("Link ou ID da live", Bot.liveId)
        val frases = field("Frases (uma por linha)", Bot.phrases.joinToString("\n"), multi = true)
        val min = field("Mínimo (segundos)", Bot.minS.toString(), num = true)
        val max = field("Máximo (segundos)", Bot.maxS.toString(), num = true)

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 20, 40, 0)
            listOf(link, frases, min, max).forEach { addView(it) }
        }
        val scroll = ScrollView(this).apply { addView(col) }

        AlertDialog.Builder(this)
            .setTitle("Configuração")
            .setView(scroll)
            .setPositiveButton("Salvar") { _, _ ->
                val raw = link.text.toString()
                val id = Bot.extractId(raw)
                if (id.isNotEmpty()) {
                    if (id != Bot.liveId) {
                        Bot.liveId = id
                        Bot.openChat()
                    }
                } else if (raw.isNotBlank()) {
                    Toast.makeText(this, "Link ou ID inválido", Toast.LENGTH_LONG).show()
                }
                Bot.phrases = frases.text.toString().split("\n").map { it.trim() }.filter { it.isNotEmpty() }
                Bot.minS = min.text.toString().toIntOrNull() ?: 10
                Bot.maxS = max.text.toString().toIntOrNull() ?: 120
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }
}
