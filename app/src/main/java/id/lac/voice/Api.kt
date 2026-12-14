package id.lac.voice

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

sealed class TokenResult {
    data class Ok(val url: String, val token: String, val identity: String, val session: String) : TokenResult()
    /** Perangkat sudah dipasangkan, tapi pemainnya belum online di game. */
    data class Waiting(val message: String) : TokenResult()
    /** Device token tidak dikenal server (pairing dicabut / server direset): harus pairing ulang. */
    data class Unpaired(val message: String) : TokenResult()
    data class Error(val message: String) : TokenResult()
}

sealed class NearbyResult {
    /** [volumes]: nama pemain (huruf kecil) -> volume 0.0..1.0. [active] false = pemain sudah keluar dari game. */
    data class Ok(val volumes: Map<String, Double>, val active: Boolean) : NearbyResult()
    object SessionExpired : NearbyResult()
    /** [reason]: alasan singkat (kode HTTP + pesan server) supaya bisa ditampilkan, bukan diam saja. */
    data class Unavailable(val reason: String) : NearbyResult()
}

sealed class PairClaim {
    data class Ok(val deviceToken: String, val identity: String) : PairClaim()
    data class Error(val message: String) : PairClaim()
}

object Api {
    private fun get(path: String, timeoutMs: Int = 8000, deviceToken: String? = null): Pair<Int, JSONObject> {
        val conn = URL(Config.BASE_URL + path).openConnection() as HttpURLConnection
        conn.connectTimeout = timeoutMs
        conn.readTimeout = timeoutMs
        conn.requestMethod = "GET"
        if (deviceToken != null) conn.setRequestProperty("X-Device-Token", deviceToken)
        try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() } ?: ""
            val json = try {
                JSONObject(text)
            } catch (e: Exception) {
                JSONObject()
            }
            return Pair(code, json)
        } catch (e: Exception) {
            conn.disconnect()   // gagal: tutup koneksi. Kalau sukses, koneksi sengaja DIBIARKAN terbuka supaya dipakai ulang (keep-alive)
            throw e
        }
    }

    /** Minta token LiveKit. Pemain dikenali dari device token hasil pairing (bukan IP). */
    fun fetchToken(deviceToken: String): TokenResult {
        return try {
            val (code, json) = get("/voicetoken", deviceToken = deviceToken)
            when {
                code == 200 -> TokenResult.Ok(
                    url = json.getString("url"),
                    token = json.getString("token"),
                    identity = json.getString("identity"),
                    session = json.getString("session"),
                )
                code == 401 || json.optBoolean("need_pairing", false) ->
                    TokenResult.Unpaired(json.optString("error", "Perangkat belum dipasangkan"))
                json.optString("state") == "waiting" ->
                    TokenResult.Waiting(json.optString("error", "Menunggu kamu masuk game"))
                else -> TokenResult.Error(json.optString("error", "Gagal (HTTP $code)"))
            }
        } catch (e: Exception) {
            TokenResult.Error("Tidak bisa menghubungi server: ${e.message}")
        }
    }

    /** Tukar kode 6 digit dari game dengan device token. Kode hangus setelah dipakai. */
    fun pairClaim(code: String): PairClaim {
        return try {
            val (status, json) = get("/pair/claim?code=" + URLEncoder.encode(code, "UTF-8"))
            if (status == 200 && json.optString("state") == "paired") {
                PairClaim.Ok(json.getString("device_token"), json.getString("identity"))
            } else {
                PairClaim.Error(json.optString("error", "Gagal memasangkan (HTTP $status)"))
            }
        } catch (e: Exception) {
            PairClaim.Error("Tidak bisa menghubungi server: ${e.message}")
        }
    }

    /** Cabut pairing perangkat ini di server (kegagalan diabaikan). */
    fun unpair(deviceToken: String) {
        try {
            get("/unpair", deviceToken = deviceToken)
        } catch (e: Exception) {
            // abaikan
        }
    }

    fun fetchNearby(session: String): NearbyResult {
        return try {
            val (code, json) = get("/nearby?session=" + URLEncoder.encode(session, "UTF-8"), timeoutMs = 4000)
            when (code) {
                200 -> {
                    val volumes = HashMap<String, Double>()
                    val array = json.optJSONArray("nearby")
                    if (array != null) {
                        for (i in 0 until array.length()) {
                            val item = array.getJSONObject(i)
                            volumes[item.getString("name").lowercase()] = item.getDouble("volume")
                        }
                    }
                    NearbyResult.Ok(volumes, json.optBoolean("active", true))
                }
                401 -> NearbyResult.SessionExpired
                else -> NearbyResult.Unavailable("HTTP $code: ${json.optString("error", "gagal")}")
            }
        } catch (e: Exception) {
            NearbyResult.Unavailable("tidak bisa menghubungi server")
        }
    }
}
