package id.lac.voice

import android.content.Context

/** Penyimpanan lokal (SharedPreferences privat): device token hasil pairing. */
object Store {
    private const val PREFS = "lac"

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun deviceToken(c: Context): String? = prefs(c).getString("device_token", null)

    fun identity(c: Context): String? = prefs(c).getString("device_identity", null)

    fun savePairing(c: Context, token: String, identity: String) {
        prefs(c).edit().putString("device_token", token).putString("device_identity", identity).apply()
    }

    fun clearPairing(c: Context) {
        prefs(c).edit().remove("device_token").remove("device_identity").apply()
    }
}
