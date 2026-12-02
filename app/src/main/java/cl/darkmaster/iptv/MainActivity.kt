package cl.darkmaster.iptv

import android.app.Activity
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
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
                panel.visibility = View.VISIBLE
                urlField.requestFocus()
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
        if (panel.visibility != View.VISIBLE && event.keyCode != KeyEvent.KEYCODE_BACK) {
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
        if (panel.visibility == View.VISIBLE && player != null) panel.visibility = View.GONE
        else super.onBackPressed()
    }

    private companion object {
        const val SHARPNESS = 0.25f
        const val MAX_DROPPED = 15
        const val COOLDOWN_MS = 180_000L
    }
}
