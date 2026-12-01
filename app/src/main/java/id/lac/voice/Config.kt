package id.lac.voice

object Config {
    /** Alamat backend (bot LAC). Harus bisa dibuka dari HP, tanpa garis miring di akhir. */
    const val BASE_URL = "https://executeplayer.s-net.my.id"

    /** Seberapa sering app meminta daftar pemain terdekat saat tersambung (milidetik). */
    const val POLL_MS = 300L

    /** Seberapa sering app mengecek "sudah masuk game belum?" saat menunggu (milidetik). */
    const val WAIT_POLL_MS = 3000L

    /** Perintah di game untuk memasukkan kode pairing (hanya teks petunjuk di layar app). */
    const val PAIR_COMMAND = "/voice"

    /** Kalau /nearby gagal sesaat, volume terakhir dipertahankan selama ini (ms) sebelum semua dibisukan. */
    const val KEEP_VOLUME_MS = 3000L

    /**
     * true = LiveKit otomatis subscribe semua track (server tetap bisa mencabut lewat UpdateSubscriptions).
     * false = app hanya mendengar track yang di-subscribe server. Ubah ke false setelah suara terbukti jalan.
     */
    const val AUTO_SUBSCRIBE = true
}
