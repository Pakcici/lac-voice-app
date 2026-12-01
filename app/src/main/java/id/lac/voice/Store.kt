package id.lac.voice

import android.content.Context

/** Permintaan pairing yang sedang menunggu konfirmasi dari game. */
data class Pending(val pairId: String, val code: String, val expiresAt: Long)

/** Penyimpanan lokal (SharedPreferences privat): device token hasil pairing + pairing yang sedang berjalan. */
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

    fun pending(c: Context): Pending? {
        val p = prefs(c)
        val id = p.getString("pair_id", null) ?: return null
        val code = p.getString("pair_code", null) ?: return null
        return Pending(id, code, p.getLong("pair_expires", 0L))
    }

    fun savePending(c: Context, pending: Pending) {
        prefs(c).edit()
            .putString("pair_id", pending.pairId)
            .putString("pair_code", pending.code)
            .putLong("pair_expires", pending.expiresAt)
            .apply()
    }

    fun clearPending(c: Context) {
        prefs(c).edit().remove("pair_id").remove("pair_code").remove("pair_expires").apply()
    }
}
