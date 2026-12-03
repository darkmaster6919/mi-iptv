package cl.darkmaster.iptv

import android.app.Activity
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.text.Editable
import android.text.TextWatcher
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.ListView
import android.widget.TextView
import androidx.media3.common.ColorInfo
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView

class MainActivity : Activity() {

    private enum class Mode(val label: String) { ORIGINAL("Original"), SHARP("Nítido"), AUTO("Auto") }

    private lateinit var playerView: PlayerView
    private lateinit var info: TextView
    private lateinit var panel: View
    private lateinit var urlField: EditText
    private lateinit var modeButton: Button
    private lateinit var power: PowerManager

    private lateinit var xtreamPanel: View
    private lateinit var xServer: EditText
    private lateinit var xUser: EditText
    private lateinit var xPass: EditText
    private lateinit var xFilter: EditText
    private lateinit var xStatus: TextView
    private lateinit var xCategoryButton: Button
    private lateinit var xList: ListView
    private lateinit var xAdapter: ArrayAdapter<String>
    private var xClient: XtreamClient? = null
    private var xExt = "ts"
    private var xCategories = emptyList<XtreamClient.Category>()
    private var xChannels = emptyList<XtreamClient.Channel>()
    private var xShown = emptyList<XtreamClient.Channel>()
    private var xCategoryIndex = -1

    private val handler = Handler(Looper.getMainLooper())
    private val prefs by lazy { getSharedPreferences("proto", MODE_PRIVATE) }

    private var player: ExoPlayer? = null
    private var currentUrl = ""
    private var mode = Mode.ORIGINAL
    private var filterOn = false

    private var format: Format? = null
    private var decoder = "-"
    private var dropped = 0
    private var recentDropped = 0
    private var startedAt = 0L
    private var blockedUntil = 0L
    private var status = ""

    private val tick = object : Runnable {
        private var seconds = 0
        override fun run() {
            seconds++
            // Cada 10 s: si se perdieron muchos cuadros, Auto descansa 3 minutos.
            if (seconds % 10 == 0) {
                if (filterOn && recentDropped > MAX_DROPPED) block()
                recentDropped = 0
            }
            if (power.currentThermalStatus >= PowerManager.THERMAL_STATUS_MODERATE) block()
            if (player != null && wantsFilter() != filterOn) startPlayer()
            showInfo()
            handler.postDelayed(this, 1000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_main)

        playerView = findViewById(R.id.playerView)
        info = findViewById(R.id.info)
        panel = findViewById(R.id.panel)
        urlField = findViewById(R.id.url)
        modeButton = findViewById(R.id.mode)
        power = getSystemService(POWER_SERVICE) as PowerManager

        urlField.setText(prefs.getString("url", ""))
        updateModeButton()

        findViewById<Button>(R.id.play).setOnClickListener {
            val url = urlField.text.toString().trim()
            if (url.isNotEmpty()) {
                currentUrl = url
                prefs.edit().putString("url", url).apply()
                format = null
                blockedUntil = 0L
                panel.visibility = View.GONE
                startPlayer()
            }
        }
        modeButton.setOnClickListener { nextMode() }
        setupXtream()
        urlField.requestFocus()
    }

    override fun onStart() {
        super.onStart()
        if (currentUrl.isNotEmpty()) startPlayer()
        handler.post(tick)
    }

    override fun onStop() {
        handler.removeCallbacks(tick)
        releasePlayer()
        super.onStop()
    }

    private fun nextMode() {
        mode = Mode.values()[(mode.ordinal + 1) % Mode.values().size]
        updateModeButton()
        if (player != null) startPlayer()
        showInfo()
    }

    private fun updateModeButton() {
        modeButton.text = "Modo: ${mode.label}"
    }

    private fun block() {
        blockedUntil = SystemClock.elapsedRealtime() + COOLDOWN_MS
    }

    /** El filtro nunca se aplica en video mayor que 1080p ni en HDR. */
    private fun wantsFilter(): Boolean {
        val f = format
        val heavy = f != null && (f.width > 1920 || f.height > 1080 || ColorInfo.isTransferHdr(f.colorInfo))
        return when (mode) {
            Mode.ORIGINAL -> false
            Mode.SHARP -> !heavy
            // Auto espera a conocer el formato antes de activar el filtro.
            Mode.AUTO -> f != null && !heavy && SystemClock.elapsedRealtime() >= blockedUntil
        }
    }

    /** Se crea un reproductor nuevo en cada cambio, para que "Original" no pase por la GPU. */
    private fun startPlayer() {
        releasePlayer()
        filterOn = wantsFilter()
        dropped = 0
        recentDropped = 0
        decoder = "-"
        status = "Cargando"
        startedAt = SystemClock.elapsedRealtime()

        val http = DefaultHttpDataSource.Factory().setAllowCrossProtocolRedirects(true)
        val newPlayer = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(this).setDataSourceFactory(http))
            .build()
        if (filterOn) newPlayer.setVideoEffects(listOf(SharpenEffect(SHARPNESS)))

        newPlayer.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                status = when (playbackState) {
                    Player.STATE_BUFFERING -> "Cargando"
                    Player.STATE_READY -> "Reproduciendo"
                    Player.STATE_ENDED -> "Finalizado"
                    else -> status
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                // El mensaje no incluye el enlace, para no exponer usuario ni clave.
                status = "Error: ${error.errorCodeName}"
                if (xtreamPanel.visibility != View.VISIBLE) {
                    panel.visibility = View.VISIBLE
                    urlField.requestFocus()
                }
            }
        })
        newPlayer.addAnalyticsListener(object : AnalyticsListener {
            override fun onVideoInputFormatChanged(
                eventTime: AnalyticsListener.EventTime,
                format: Format,
                decoderReuseEvaluation: DecoderReuseEvaluation?
            ) {
                this@MainActivity.format = format
            }

            override fun onVideoDecoderInitialized(
                eventTime: AnalyticsListener.EventTime,
                decoderName: String,
                initializedTimestampMs: Long,
                initializationDurationMs: Long
            ) {
                decoder = decoderName
            }

            override fun onDroppedVideoFrames(
                eventTime: AnalyticsListener.EventTime,
                droppedFrames: Int,
                elapsedMs: Long
            ) {
                dropped += droppedFrames
                recentDropped += droppedFrames
            }
        })

        playerView.player = newPlayer
        newPlayer.setMediaItem(MediaItem.fromUri(currentUrl))
        newPlayer.prepare()
        newPlayer.play()
        player = newPlayer
    }

    private fun setupXtream() {
        xtreamPanel = findViewById(R.id.xtreamPanel)
        xServer = findViewById(R.id.xServer)
        xUser = findViewById(R.id.xUser)
        xPass = findViewById(R.id.xPass)
        xFilter = findViewById(R.id.xFilter)
        xStatus = findViewById(R.id.xStatus)
        xCategoryButton = findViewById(R.id.xCategory)
        xList = findViewById(R.id.xList)

        xServer.setText(prefs.getString("xs", ""))
        xUser.setText(prefs.getString("xu", ""))
        xPass.setText(prefs.getString("xp", ""))

        xAdapter = ArrayAdapter<String>(this, android.R.layout.simple_list_item_1, mutableListOf<String>())
        xList.adapter = xAdapter
        updateCategoryButton()

        findViewById<Button>(R.id.xtream).setOnClickListener {
            panel.visibility = View.GONE
            xtreamPanel.visibility = View.VISIBLE
            xServer.requestFocus()
        }
        findViewById<Button>(R.id.xConnect).setOnClickListener { connectXtream() }
        xCategoryButton.setOnClickListener { nextCategory() }
        xFilter.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) = applyFilter()
        })
        xList.setOnItemClickListener { _, _, position, _ ->
            val channel = xShown.getOrNull(position)
            val client = xClient
            if (channel != null && client != null) {
                currentUrl = client.streamUrl(channel, xExt)
                format = null
                blockedUntil = 0L
                xtreamPanel.visibility = View.GONE
                panel.visibility = View.GONE
                startPlayer()
            }
        }
    }

    private fun connectXtream() {
        val server = xServer.text.toString().trim()
        val user = xUser.text.toString().trim()
        val pass = xPass.text.toString().trim()
        if (server.isEmpty() || user.isEmpty() || pass.isEmpty()) {
            xStatus.text = "Completa servidor, usuario y clave"
            return
        }
        prefs.edit().putString("xs", server).putString("xu", user).putString("xp", pass).apply()
        xStatus.text = "Conectando..."
        Thread {
            try {
                val client = XtreamClient(server, user, pass)
                val ext = client.login()
                val categories = client.categories()
                val channels = client.channels()
                runOnUiThread {
                    xClient = client
                    xExt = ext
                    xCategories = categories
                    xChannels = channels
                    xCategoryIndex = -1
                    xStatus.text = "${channels.size} canales"
                    updateCategoryButton()
                    applyFilter()
                    xList.requestFocus()
                }
            } catch (e: Exception) {
                val message = if (e is IllegalStateException) e.message else e.javaClass.simpleName
                runOnUiThread { xStatus.text = "Error: $message" }
            }
        }.start()
    }

    private fun nextCategory() {
        if (xCategories.isEmpty()) return
        xCategoryIndex = if (xCategoryIndex + 1 >= xCategories.size) -1 else xCategoryIndex + 1
        updateCategoryButton()
        applyFilter()
    }

    private fun updateCategoryButton() {
        xCategoryButton.text = "Categoría: ${xCategories.getOrNull(xCategoryIndex)?.name ?: "Todas"}"
    }

    private fun applyFilter() {
        val category = xCategories.getOrNull(xCategoryIndex)
        val query = xFilter.text.toString().trim()
        xShown = xChannels.filter {
            (category == null || it.categoryId == category.id) &&
                (query.isEmpty() || it.name.contains(query, ignoreCase = true))
        }
        xAdapter.clear()
        xAdapter.addAll(xShown.map { it.name })
    }

    private fun releasePlayer() {
        playerView.player = null
        player?.release()
        player = null
    }

    private fun showInfo() {
        val f = format
        val size = if (f != null && f.width > 0) "${f.width} x ${f.height}" else "-"
        val fps = if (f != null && f.frameRate > 0) "%.2f".format(f.frameRate) else "-"
        val minutes = if (player != null) (SystemClock.elapsedRealtime() - startedAt) / 1000 else 0
        info.text = listOf(
            "Modo: ${mode.label}  |  Filtro de la app: ${if (filterOn) "activo" else "apagado"}",
            "Estado: $status",
            "Resolución: $size  |  fps: $fps  |  Códec: ${f?.sampleMimeType ?: "-"}",
            "Decodificador: $decoder",
            "Cuadros perdidos: $dropped en ${minutes / 60} min ${minutes % 60} s",
            "Estado térmico: ${thermalLabel()}"
        ).joinToString("\n")
    }

    private fun thermalLabel() = when (power.currentThermalStatus) {
        PowerManager.THERMAL_STATUS_NONE -> "sin aviso (o el equipo no lo informa)"
        PowerManager.THERMAL_STATUS_LIGHT -> "leve"
        PowerManager.THERMAL_STATUS_MODERATE -> "moderado"
        PowerManager.THERMAL_STATUS_SEVERE -> "severo"
        else -> "crítico"
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (panel.visibility != View.VISIBLE && xtreamPanel.visibility != View.VISIBLE &&
            event.keyCode != KeyEvent.KEYCODE_BACK
        ) {
            val handled = when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN,
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> true
                else -> false
            }
            if (handled) {
                // Se actúa al soltar, para que OK no active también el botón del panel.
                if (event.action == KeyEvent.ACTION_UP) when (event.keyCode) {
                    KeyEvent.KEYCODE_DPAD_UP -> nextMode()
                    KeyEvent.KEYCODE_DPAD_DOWN ->
                        info.visibility = if (info.visibility == View.VISIBLE) View.GONE else View.VISIBLE
                    else -> {
                        panel.visibility = View.VISIBLE
                        modeButton.requestFocus()
                    }
                }
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (xtreamPanel.visibility == View.VISIBLE) {
            xtreamPanel.visibility = View.GONE
            panel.visibility = View.VISIBLE
            urlField.requestFocus()
        } else if (panel.visibility == View.VISIBLE && player != null) panel.visibility = View.GONE
        else super.onBackPressed()
    }

    private companion object {
        const val SHARPNESS = 0.25f
        const val MAX_DROPPED = 15
        const val COOLDOWN_MS = 180_000L
    }
}
