package id.lac.voice

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Papan angka kecil yang melayang di atas game untuk memasukkan kode pairing 6 digit.
 * Sengaja tombol angka sendiri (bukan keyboard HP): jendelanya tidak mengambil fokus, jadi game tidak
 * terganggu dan tidak perlu keluar-masuk app. Kode terkirim otomatis begitu 6 digit terisi.
 */
class PairPad(
    private val context: Context,
    private val onSubmit: (String) -> Unit,
    private val onClose: () -> Unit,
) {
    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private var root: LinearLayout? = null
    private var display: TextView? = null
    private var message: TextView? = null
    private val digits = StringBuilder()
    private var busy = false

    private fun dp(value: Int): Int = (value * context.resources.displayMetrics.density).toInt()

    @Suppress("DEPRECATION")
    private fun overlayType(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            WindowManager.LayoutParams.TYPE_PHONE
        }

    fun isShowing(): Boolean = root != null

    /** Balikin true kalau tampil (butuh izin "Tampil di atas aplikasi lain"). */
    fun show(): Boolean {
        if (root != null) return true
        if (!Settings.canDrawOverlays(context)) return false

        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(10), dp(14), dp(12))
            background = GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setColor(PANEL_BG)
            }
        }

        val header = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        header.addView(TextView(context).apply {
            text = "Kode voice"
            setTextColor(Color.WHITE)
            textSize = 14f
            setTypeface(typeface, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        header.addView(TextView(context).apply {
            text = "✕"
            setTextColor(Color.WHITE)
            textSize = 16f
            setPadding(dp(10), 0, 0, 0)
            setOnClickListener { onClose() }
        })
        panel.addView(header)

        val shown = TextView(context).apply {
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            textSize = 28f
            setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
            setPadding(0, dp(8), 0, dp(4))
        }
        display = shown
        panel.addView(shown)

        val note = TextView(context).apply {
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#BDBDBD"))
            textSize = 12f
            maxWidth = dp(216)
            text = "Ketik ${Config.PAIR_COMMAND} di game untuk mendapat kode."
        }
        message = note
        panel.addView(note)

        val layout = listOf(
            listOf("1", "2", "3"),
            listOf("4", "5", "6"),
            listOf("7", "8", "9"),
            listOf("C", "0", "⌫"),
        )
        for (row in layout) {
            val line = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            for (label in row) line.addView(key(label))
            panel.addView(line)
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,   // tidak mencuri fokus dari game
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = dp(90)
        }

        return try {
            windowManager.addView(panel, params)
            root = panel
            digits.setLength(0)
            busy = false
            render()
            true
        } catch (e: Exception) {
            false
        }
    }

    fun hide() {
        val view = root ?: return
        try {
            windowManager.removeView(view)
        } catch (e: Exception) {
            // abaikan
        }
        root = null
        display = null
        message = null
    }

    fun showMessage(text: String) {
        message?.text = text
    }

    /** Kosongkan isian dan izinkan mengetik lagi (setelah kode salah). */
    fun reset() {
        digits.setLength(0)
        busy = false
        render()
    }

    private fun render() {
        display?.text = (0 until CODE_LENGTH).joinToString(" ") { i ->
            if (i < digits.length) digits[i].toString() else "–"
        }
    }

    private fun press(label: String) {
        if (busy) return
        when (label) {
            "C" -> digits.setLength(0)
            "⌫" -> if (digits.isNotEmpty()) digits.deleteCharAt(digits.length - 1)
            else -> if (digits.length < CODE_LENGTH) digits.append(label)
        }
        render()
        if (digits.length == CODE_LENGTH) {
            busy = true
            showMessage("Memeriksa kode…")
            onSubmit(digits.toString())
        }
    }

    private fun key(label: String): View = TextView(context).apply {
        text = label
        gravity = Gravity.CENTER
        textSize = 20f
        setTextColor(Color.WHITE)
        background = GradientDrawable().apply {
            cornerRadius = dp(10).toFloat()
            setColor(KEY_BG)
        }
        layoutParams = LinearLayout.LayoutParams(dp(64), dp(48)).apply {
            setMargins(dp(4), dp(4), dp(4), dp(4))
        }
        setOnClickListener { press(label) }
    }

    companion object {
        private const val CODE_LENGTH = 6
        private val PANEL_BG = Color.parseColor("#EE212121")
        private val KEY_BG = Color.parseColor("#424242")
    }
}
