package id.lac.voice

object Config {
    /** Alamat backend (bot LAC). Harus bisa dibuka dari HP, tanpa garis miring di akhir. */
    const val BASE_URL = "https://executeplayer.s-net.my.id"

    /** Seberapa sering app meminta daftar pemain terdekat saat ADA pemain di sekitar (milidetik). */
    const val POLL_MS = 300L

    /** Jeda polling saat tidak ada pemain di sekitar (ms): lebih hemat baterai dan data, tidak ada volume yang perlu diatur. */
    const val POLL_IDLE_MS = 600L

    /** Bitrate suara mikrofon yang dikirim (bit/detik). 32 kbps jernih untuk bicara; bawaan LiveKit 20 kbps. */
    const val AUDIO_BITRATE_BPS = 32_000

    /** Seberapa sering app mengecek "sudah masuk game belum?" saat menunggu (milidetik). */
    const val WAIT_POLL_MS = 3000L

    /** Perintah di game untuk meminta kode pairing (hanya teks petunjuk di layar app). */
    const val PAIR_COMMAND = "/voice"

    /** Kalau /nearby gagal sesaat, volume terakhir dipertahankan selama ini (ms) sebelum semua dibisukan. */
    const val KEEP_VOLUME_MS = 3000L

    /**
     * true = LiveKit otomatis subscribe semua track (server tetap bisa mencabut lewat UpdateSubscriptions).
     * false = app hanya mendengar track yang di-subscribe server. Ubah ke false setelah suara terbukti jalan.
     */
    const val AUTO_SUBSCRIBE = true
}
