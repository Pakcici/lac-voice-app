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
import android.widget.EditText
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {

    private lateinit var actionButton: Button
    private lateinit var unpairButton: Button
    private lateinit var bubbleButton: Button
    private lateinit var statusText: TextView
    private lateinit var codeInput: EditText
    private var claiming = false

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { afterPermissions() }

    private val overlayLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { startVoice() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        actionButton = findViewById(R.id.actionButton)
        unpairButton = findViewById(R.id.unpairButton)
        bubbleButton = findViewById(R.id.bubbleButton)
        statusText = findViewById(R.id.statusText)
        codeInput = findViewById(R.id.codeInput)

        actionButton.setOnClickListener {
            when {
                Store.deviceToken(this) == null -> claimCode()
                VoiceState.running.value -> stopService(Intent(this, VoiceService::class.java))
                else -> requestPermissionsThenStart()
            }
        }
        unpairButton.setOnClickListener { unpair() }
        bubbleButton.setOnClickListener {
            if (VoiceState.running.value) {
                stopService(Intent(this, VoiceService::class.java))
            } else {
                requestPermissionsThenStart()     // layanan jalan, tombol melayang "KODE" muncul di atas game
            }
        }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { VoiceState.status.collect { statusText.text = it } }
                launch { VoiceState.running.collect { refreshUi() } }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        if (Store.deviceToken(this) == null && !VoiceState.running.value) {
            VoiceState.status.value =
                "Belum dipasangkan. Di game ketik ${Config.PAIR_COMMAND} untuk mendapat kode, lalu masukkan di sini."
        }
        refreshUi()
    }

    // ---- pairing ----

    private fun claimCode() {
        if (claiming) return
        val code = codeInput.text.toString().filter { it.isDigit() }
        if (code.length != 6) {
            VoiceState.status.value = "Masukkan kode 6 digit dari game (ketik ${Config.PAIR_COMMAND} di game)."
            return
        }
        claiming = true
        VoiceState.status.value = "Memeriksa kode…"
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { Api.pairClaim(code) }
            claiming = false
            when (result) {
                is PairClaim.Ok -> {
                    Store.savePairing(this@MainActivity, result.deviceToken, result.identity)
                    codeInput.setText("")
                    VoiceState.status.value = "Terpasang sebagai ${result.identity}."
                    refreshUi()
                    requestPermissionsThenStart()
                }
                is PairClaim.Error -> VoiceState.status.value = result.message
            }
        }
    }

    private fun unpair() {
        val token = Store.deviceToken(this)
        Store.clearPairing(this)
        VoiceState.status.value = "Pairing dilepas. Di game ketik ${Config.PAIR_COMMAND} untuk kode baru."
        refreshUi()
        if (token != null) {
            lifecycleScope.launch { withContext(Dispatchers.IO) { Api.unpair(token) } }
        }
    }

    private fun refreshUi() {
        val paired = Store.deviceToken(this) != null
        val running = VoiceState.running.value
        codeInput.visibility = if (paired) View.GONE else View.VISIBLE
        bubbleButton.visibility = if (paired) View.GONE else View.VISIBLE
        bubbleButton.text = if (running) "Berhenti" else "Masukkan kode lewat tombol melayang"
        unpairButton.visibility = if (paired && !running) View.VISIBLE else View.GONE
        actionButton.text = when {
            !paired -> "Hubungkan"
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
