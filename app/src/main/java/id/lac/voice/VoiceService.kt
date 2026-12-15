package id.lac.voice

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.twilio.audioswitch.AudioDevice
import io.livekit.android.AudioOptions
import io.livekit.android.LiveKit
import io.livekit.android.LiveKitOverrides
import io.livekit.android.audio.AudioSwitchHandler
import io.livekit.android.events.RoomEvent
import io.livekit.android.events.collect
import io.livekit.android.room.Room
import io.livekit.android.room.participant.RemoteParticipant
import io.livekit.android.room.track.RemoteAudioTrack
import io.livekit.android.room.track.Track
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

/**
 * Layanan latar depan, otomatis tanpa input:
 *  1. Menunggu: tiap beberapa detik bertanya ke server "pemain di IP ini sudah masuk game belum?"
 *  2. Begitu ya: masuk room LiveKit, kirim mikrofon, atur volume tiap pemain sesuai jarak (/nearby).
 *  3. Saat server bilang pemain sudah keluar dari game: putus, kembali menunggu.
 */
class VoiceService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var mainJob: Job? = null
    private var room: Room? = null
    private var bubble: FloatingBubble? = null
    private var pad: PairPad? = null
    private var autoOpenedPad = false

    @Volatile
    private var volumes: Map<String, Double> = emptyMap()

    // volume yang terakhir benar-benar dipasang per pemain (supaya setVolume tidak dipanggil berulang tanpa perubahan)
    private val appliedVolumes = HashMap<String, Double>()

    // keadaan bubble terakhir; bubble hanya digambar ulang kalau berubah (hemat kerja di thread utama saat main game)
    private var lastBubbleKey: String? = null

    @Volatile
    private var micEnabled = true

    @Volatile
    private var connected = false

    private var stopMessage: String? = null

    @Volatile
    private var nearbyCount = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        startForegroundCompat()   // wajib segera setelah startForegroundService
        if (mainJob?.isActive == true) return START_NOT_STICKY
        VoiceState.running.value = true
        showBubble()
        mainJob = scope.launch { mainLoop() }
        return START_NOT_STICKY
    }

    private suspend fun mainLoop() {
        while (scope.isActive) {
            val token = waitForToken() ?: return
            runVoice(token)          // selesai kalau pemain keluar game / terputus; lalu menunggu lagi
        }
    }

    private suspend fun waitForToken(): TokenResult.Ok? {
        setConnected(false)
        while (scope.isActive) {
            val device = Store.deviceToken(applicationContext)
            if (device == null) {
                // belum dipasangkan: tetap hidup, tombol melayang jadi oranye "KODE" untuk input kode di atas game
                VoiceState.status.value =
                    "Belum dipasangkan. Ketuk tombol melayang untuk memasukkan kode (ketik ${Config.PAIR_COMMAND} di game)."
                updateBubble()
                if (!autoOpenedPad) {
                    autoOpenedPad = true
                    openPad()
                }
                delay(Config.WAIT_POLL_MS)
                continue
            }
            when (val result = withContext(Dispatchers.IO) { Api.fetchToken(device) }) {
                is TokenResult.Ok -> return result
                is TokenResult.Waiting -> VoiceState.status.value = "Menunggu kamu masuk game…"
                is TokenResult.Unpaired -> {
                    Store.clearPairing(applicationContext)    // putaran berikutnya: minta kode baru lewat papan angka
                    autoOpenedPad = false
                    VoiceState.status.value = "Pairing dicabut. Masukkan kode baru lewat tombol melayang."
                    updateBubble()
                }
                is TokenResult.Error -> VoiceState.status.value = result.message
            }
            delay(Config.WAIT_POLL_MS)
        }
        return null
    }

    // ---- papan angka kode pairing di atas game ----

    private fun togglePad() {
        if (pad?.isShowing() == true) closePad() else openPad()
    }

    private fun openPad() {
        val p = pad ?: PairPad(this, onSubmit = { code -> submitPairCode(code) }, onClose = { closePad() }).also { pad = it }
        if (!p.show()) {
            VoiceState.status.value = "Izinkan \"Tampil di atas aplikasi lain\" untuk papan kode, atau isi kode di app."
        }
    }

    private fun closePad() {
        pad?.hide()
    }

    private fun submitPairCode(code: String) {
        scope.launch {
            when (val r = withContext(Dispatchers.IO) { Api.pairClaim(code) }) {
                is PairClaim.Ok -> {
                    Store.savePairing(applicationContext, r.deviceToken, r.identity)
                    VoiceState.status.value = "Terpasang sebagai ${r.identity}."
                    pad?.showMessage("Terpasang sebagai ${r.identity}.")
                    updateBubble()
                    delay(1500)
                    closePad()
                }
                is PairClaim.Error -> {
                    pad?.showMessage(r.message)
                    pad?.reset()
                }
            }
        }
    }

    private suspend fun runVoice(t: TokenResult.Ok) {
        // Bawaan LiveKit mengutamakan earpiece (speaker telinga) -> suara pemain nyaris tak terdengar.
        // Urutan di bawah: headset Bluetooth/kabel dulu, lalu speaker HP, earpiece paling akhir.
        val audioHandler = AudioSwitchHandler(applicationContext).apply {
            preferredDeviceList = listOf(
                AudioDevice.BluetoothHeadset::class.java,
                AudioDevice.WiredHeadset::class.java,
                AudioDevice.Speakerphone::class.java,
                AudioDevice.Earpiece::class.java,
            )
        }
        appliedVolumes.clear()
        val r = LiveKit.create(
            applicationContext,
            overrides = LiveKitOverrides(audioOptions = AudioOptions(audioHandler = audioHandler)),
        )
        room = r
        var endReason: String? = null

        val eventsJob = scope.launch {
            r.events.collect { event ->
                when (event) {
                    is RoomEvent.TrackSubscribed -> applyVolumeTo(event.participant, force = true)
                    is RoomEvent.Disconnected -> {
                        if (endReason == null) endReason = "Terputus dari server."
                    }
                    else -> {}
                }
            }
        }

        // menggeser volume tiap pemain pelan-pelan menuju target dari server (tanpa lonjakan yang terdengar putus-putus)
        val smoothJob = scope.launch {
            while (isActive) {
                var moving = false
                for (participant in r.remoteParticipants.values) {
                    if (applyVolumeTo(participant)) moving = true
                }
                delay(if (moving) Config.SMOOTH_TICK_MS else Config.POLL_MS)
            }
        }

        try {
            VoiceState.status.value = "Menyambung ke room…"
            r.connect(t.url, t.token)
            micEnabled = true
            r.localParticipant.setMicrophoneEnabled(true)
            setConnected(true)
            VoiceState.status.value = "Tersambung sebagai ${t.identity}. Bicara saja."

            var session = t.session
            var lastOkAt = System.currentTimeMillis()
            var problem: String? = null
            while (scope.isActive && endReason == null) {
                when (val res = withContext(Dispatchers.IO) { Api.fetchNearby(session) }) {
                    is NearbyResult.Ok -> {
                        if (!res.active) {
                            endReason = "Kamu keluar dari game."
                        } else {
                            volumes = res.volumes
                            nearbyCount = res.volumes.size
                            lastOkAt = System.currentTimeMillis()
                            problem = null
                        }
                    }
                    NearbyResult.SessionExpired -> {
                        // server dimulai ulang: minta sesi baru untuk pemain yang sama
                        val device = Store.deviceToken(applicationContext)
                        val again = if (device != null) withContext(Dispatchers.IO) { Api.fetchToken(device) } else null
                        if (again is TokenResult.Ok && again.identity == t.identity) {
                            session = again.session
                        } else {
                            endReason = "Sesi berakhir."
                        }
                    }
                    is NearbyResult.Unavailable -> {
                        problem = res.reason
                        // gagal sesaat: pertahankan volume terakhir; baru bisu kalau gagal terus (KEEP_VOLUME_MS)
                        if (System.currentTimeMillis() - lastOkAt > Config.KEEP_VOLUME_MS) {
                            volumes = emptyMap()
                            nearbyCount = 0
                        }
                    }
                }
                if (endReason == null) {
                    val text = statusText(t.identity, r, problem)
                    if (VoiceState.status.value != text) VoiceState.status.value = text
                    updateBubble()
                }
                // tidak ada pemain di sekitar: poll lebih jarang (hemat baterai dan data)
                delay(if (volumes.isEmpty()) Config.POLL_IDLE_MS else Config.POLL_MS)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            endReason = "Gagal menyambung: ${e.message}"
        } finally {
            eventsJob.cancel()
            smoothJob.cancel()
            volumes = emptyMap()
            appliedVolumes.clear()
            try {
                r.disconnect()
            } catch (e: Exception) {
                // abaikan
            }
            try {
                r.release()
            } catch (e: Exception) {
                // abaikan
            }
            room = null
            setConnected(false)
        }

        VoiceState.status.value = endReason ?: "Selesai."
        delay(2000)   // beri waktu pesan terbaca sebelum kembali menunggu
    }

    /** Status yang menunjukkan siapa yang terdengar dan kenapa belum (belum di room / belum ada audio). */
    private fun statusText(identity: String, r: Room, problem: String?): String {
        val head = "Tersambung sebagai $identity."
        if (problem != null) return "$head Server nearby gagal ($problem)."
        val audible = volumes.filter { it.value > 0.0 }
        if (audible.isEmpty()) return "$head Tidak ada pemain terdengar."
        val remotes = r.remoteParticipants.values
        val lines = audible.entries.joinToString(", ") { (name, v) ->
            val p = remotes.firstOrNull { it.identity?.value?.lowercase() == name }
            val hasAudio = p?.getTrackPublication(Track.Source.MICROPHONE)?.track != null
            val note = when {
                p == null -> " (belum di room)"
                !hasAudio -> " (belum ada audio)"
                else -> ""
            }
            "$name ${(v * 100).toInt()}%$note"
        }
        return "$head Terdengar: $lines"
    }

    /** Geser volume pemain ini menuju target. Return true kalau masih bergerak (belum sampai target). */
    private fun applyVolumeTo(participant: RemoteParticipant, force: Boolean = false): Boolean {
        val id = participant.identity?.value ?: return false
        val key = id.lowercase()
        val target = volumes[key] ?: 0.0     // yang tidak ada di daftar = diam
        val track = participant.getTrackPublication(Track.Source.MICROPHONE)?.track as? RemoteAudioTrack ?: return false
        val last: Double? = appliedVolumes[key]
        val base: Double = last ?: target
        val next = when {
            force || last == null -> target                                   // track baru: langsung ke target
            abs(target - base) < 0.02 -> target                               // sudah dekat: tempel ke target
            else -> base + (target - base) * Config.SMOOTH_FACTOR             // geser sebagian saja
        }
        if (last == null || next != last) {
            track.setVolume(next)
            appliedVolumes[key] = next
        }
        return next != target
    }

    // ---- tombol melayang ----

    private fun showBubble() {
        if (bubble != null) return
        val b = FloatingBubble(
            this,
            onTap = { if (Store.deviceToken(applicationContext) == null) togglePad() else toggleMic() },
            onLongPress = { openApp() },
        )
        if (b.show()) {
            bubble = b
            lastBubbleKey = null
            updateBubble()
        }
    }

    private fun setConnected(value: Boolean) {
        connected = value
        if (!value) nearbyCount = 0
        updateBubble()
    }

    private fun updateBubble() {
        val unpaired = Store.deviceToken(applicationContext) == null
        val key = "$connected|$micEnabled|$nearbyCount|$unpaired"
        if (key == lastBubbleKey) return
        lastBubbleKey = key
        bubble?.update(connected, micEnabled, nearbyCount, unpaired)
    }

    private fun toggleMic() {
        val r = room ?: return
        if (!connected) return
        micEnabled = !micEnabled
        updateBubble()
        scope.launch {
            try {
                r.localParticipant.setMicrophoneEnabled(micEnabled)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // abaikan
            }
        }
    }

    private fun openApp() {
        val intent = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
        try {
            startActivity(intent)
        } catch (e: Exception) {
            // abaikan
        }
    }

    override fun onDestroy() {
        scope.cancel()
        pad?.hide()
        pad = null
        bubble?.hide()
        bubble = null
        try {
            room?.disconnect()
        } catch (e: Exception) {
            // abaikan
        }
        VoiceState.status.value = stopMessage ?: "Dihentikan."
        VoiceState.running.value = false
        super.onDestroy()
    }

    private fun startForegroundCompat() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "LAC Voice", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val openApp = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopIntent = PendingIntent.getService(
            this, 1, Intent(this, VoiceService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("LAC Voice aktif")
            .setContentText("Tersambung otomatis saat kamu masuk game")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(openApp)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Berhenti", stopIntent)
            .setOngoing(true)
            .build()
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
    }

    companion object {
        const val ACTION_STOP = "id.lac.voice.STOP"
        private const val CHANNEL_ID = "lac_voice"
        private const val NOTIFICATION_ID = 1
    }
}
