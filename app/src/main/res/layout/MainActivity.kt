package id.lac.voice

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.Button
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {

    private lateinit var actionButton: Button
    private lateinit var unpairButton: Button
    private lateinit var statusText: TextView
    private lateinit var pairCodeText: TextView
    private var pairJob: Job? = null

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { afterPermissions() }

    private val overlayLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { startVoice() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        actionButton = findViewById(R.id.actionButton)
        unpairButton = findViewById(R.id.unpairButton)
        statusText = findViewById(R.id.statusText)
        pairCodeText = findViewById(R.id.pairCodeText)

        actionButton.setOnClickListener {
            when {
                pairJob?.isActive == true -> cancelPairing()
                Store.deviceToken(this) == null -> beginPairing()
                VoiceState.running.value -> stopService(Intent(this, VoiceService::class.java))
                else -> requestPermissionsThenStart()
            }
        }
        unpairButton.setOnClickListener { unpair() }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { VoiceState.status.collect { statusText.text = it } }
                launch { VoiceState.running.collect { refreshUi() } }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        val paired = Store.deviceToken(this) != null
        if (!paired && pairJob?.isActive != true) {
            if (Store.pending(this) != null) {
                beginPairing()      // lanjutkan pairing yang tadi tertunda (app sempat ditutup / dimatikan sistem)
            } else if (!VoiceState.running.value) {
                VoiceState.status.value = "Belum dipasangkan. Tekan Pasangkan."
            }
        }
        refreshUi()
    }

    // ---- pairing ----

    private fun beginPairing() {
        pairJob?.cancel()
        val job = lifecycleScope.launch { runPairing() }
        pairJob = job
        job.invokeOnCompletion { runOnUiThread { if (!isDestroyed) refreshUi() } }
        refreshUi()
    }

    private fun cancelPairing() {
        pairJob?.cancel()
        Store.clearPending(this)
        VoiceState.status.value = "Pairing dibatalkan."
        refreshUi()
    }

    private suspend fun CoroutineScope.runPairing() {
        while (isActive) {
            val saved = Store.pending(this@MainActivity)
            val current: Pending = if (saved != null && saved.expiresAt > System.currentTimeMillis()) {
                saved
            } else {
                Store.clearPending(this@MainActivity)
                when (val r = withContext(Dispatchers.IO) { Api.pairStart() }) {
                    is PairStart.Ok -> Pending(r.pairId, r.code, System.currentTimeMillis() + r.expiresIn * 1000L)
                        .also { Store.savePending(this@MainActivity, it) }
                    is PairStart.Error -> {
                        VoiceState.status.value = r.message
                        delay(3000)
                        continue
                    }
                }
            }
            showPairing(current.code)

            while (isActive && System.currentTimeMillis() < current.expiresAt) {
                val status = withContext(Dispatchers.IO) { Api.pairStatus(current.pairId) }
                if (status is PairStatus.Paired) {
                    Store.savePairing(this@MainActivity, status.deviceToken, status.identity)
                    Store.clearPending(this@MainActivity)
                    if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                        VoiceState.status.value = "Terpasang sebagai ${status.identity}."
                        requestPermissionsThenStart()
                    } else {
                        VoiceState.status.value = "Terpasang sebagai ${status.identity}. Buka app ini lalu tekan Mulai."
                    }
                    return
                }
                if (status is PairStatus.Expired) break
                delay(2000)
            }
            Store.clearPending(this@MainActivity)   // kode habis -> putaran berikutnya membuat kode baru
        }
    }

    private fun showPairing(code: String) {
        pairCodeText.text = code.chunked(3).joinToString(" ")
        pairCodeText.visibility = View.VISIBLE
        actionButton.text = "Batal"
        VoiceState.status.value =
            "Di game, ketik: ${Config.PAIR_COMMAND} $code\nKode berlaku beberapa menit; kalau habis, kode baru dibuat otomatis."
    }

    private fun unpair() {
        val token = Store.deviceToken(this)
        Store.clearPairing(this)
        VoiceState.status.value = "Pairing dilepas."
        refreshUi()
        if (token != null) {
            lifecycleScope.launch { withContext(Dispatchers.IO) { Api.unpair(token) } }
        }
    }

    private fun refreshUi() {
        val paired = Store.deviceToken(this) != null
        val pairing = pairJob?.isActive == true
        val running = VoiceState.running.value
        pairCodeText.visibility = if (pairing) View.VISIBLE else View.GONE
        unpairButton.visibility = if (paired && !running && !pairing) View.VISIBLE else View.GONE
        actionButton.text = when {
            pairing -> "Batal"
            !paired -> "Pasangkan"
            running -> "Berhenti"
            else -> "Mulai"
        }
    }

    // ---- izin & mulai suara ----

    private fun hasMicPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun requestPermissionsThenStart() {
        val needed = ArrayList<String>()
        if (!hasMicPermission()) needed.add(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            needed.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (needed.isEmpty()) afterPermissions() else permissionLauncher.launch(needed.toTypedArray())
    }

    private fun afterPermissions() {
        if (!hasMicPermission()) {
            VoiceState.status.value = "Izin mikrofon diperlukan supaya suaramu bisa terkirim."
            return
        }
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        if (!Settings.canDrawOverlays(this) && !prefs.getBoolean(KEY_ASKED_OVERLAY, false)) {
            prefs.edit().putBoolean(KEY_ASKED_OVERLAY, true).apply()
            VoiceState.status.value = "Izinkan \"Tampil di atas aplikasi lain\" supaya tombol melayang muncul, lalu kembali ke app ini."
            overlayLauncher.launch(
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
            )
        } else {
            startVoice()
        }
    }

    private fun startVoice() {
        if (!hasMicPermission()) return
        ContextCompat.startForegroundService(this, Intent(this, VoiceService::class.java))
    }

    companion object {
        private const val PREFS = "lac"
        private const val KEY_ASKED_OVERLAY = "asked_overlay"
    }
}
