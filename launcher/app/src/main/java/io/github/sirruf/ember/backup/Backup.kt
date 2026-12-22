package io.github.sirruf.ember.backup

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.PowerManager
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import io.github.sirruf.ember.net.HttpError
import io.github.sirruf.ember.net.R1Client
import io.github.sirruf.ember.recorder.Recorder
import io.github.sirruf.ember.ui.t
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Where the setup is; null — nothing asked. */
sealed interface Setup {
    /** The words, on the screen this once. */
    class Words(val entropy: ByteArray, val words: List<String>) : Setup
    /** «Which was word [at]?»: two of these before the copy is on. */
    class Quiz(val of: Words, val at: Int, val options: List<String>, val left: List<Int>) : Setup
    /** A copy found by a typed phrase, before anything is replaced. */
    class Found(val keys: BackupKeys, val at: Long, val notes: Int, val recordings: Int, val photos: Int, val snapshot: JSONObject) : Setup
}

data class BackupState(val on: Boolean = false, val lastAt: Long = 0, val bytes: Long = 0, val setup: Setup? = null,
                       /** Copying or restoring, 0..100. */
                       val percent: Int? = null, val restoring: Boolean = false, val error: String? = null)

/**
 * The R1's copy on our server, encrypted here with keys from 12 words. The words are shown once and not kept; the keys
 * lie under an Android Keystore key. Once a day over Wi-Fi: files go in pieces, only those the server has not got.
 * Not copied: the pairing and the accessories (keys of this very device), podcasts and speech models (downloaded again).
 */
object Backup {
    private val PREFS = listOf("r1-settings", "r1-notes", "r1-memory", "r1-places", "r1-podcasts", "r1-radio", "r1-alarms", "r1-recplans",
        "r1-qr", "r1-cards", "r1-air", "r1-map", "focus", "night", "text-size", "keyboard", "wheel")
    private val PATH = Regex("(recordings|photos)/[A-Za-z0-9_-][A-Za-z0-9._-]*|mesh\\.json")
    private const val PIECE = 1024 * 1024
    private const val DAY_MS = 20 * 3600_000L
    const val LATE_MS = 3 * 24 * 3600_000L

    private val _state = MutableStateFlow(BackupState())
    val state: StateFlow<BackupState> = _state.asStateFlow()
    private lateinit var app: Context
    private lateinit var client: R1Client
    private lateinit var scope: CoroutineScope
    private val lock = Mutex()

    private fun prefs() = app.getSharedPreferences("r1-backup", Context.MODE_PRIVATE)
    private fun index() = File(app.filesDir, "backup-index.json")

    fun init(context: Context, client: R1Client, scope: CoroutineScope) {
        app = context.applicationContext; this.client = client; this.scope = scope
        Phrase.std = Phrase(app.assets.open("words/bip39.txt").bufferedReader().readLines().filter { it.isNotBlank() })
        _state.value = BackupState(on = prefs().contains("keys"), lastAt = prefs().getLong("last", 0), bytes = prefs().getLong("bytes", 0))
        scope.launch(Dispatchers.IO) {
            delay(90_000)
            while (true) {
                if (_state.value.on && System.currentTimeMillis() - _state.value.lastAt > DAY_MS && wifi() && Recorder.live.value == null) copy()
                delay(3600_000)
            }
        }
    }

    // ---- Setting it up ----

    fun begin() {
        if (client.pairing() == null) { _state.update { it.copy(error = t("bk.server_first")) }; return }
        val e = Phrase.fresh(); _state.update { it.copy(setup = Setup.Words(e, Phrase.std.words(e)), error = null) }
    }

    fun written() {
        val w = _state.value.setup as? Setup.Words ?: return
        ask(w, (0 until Phrase.WORDS).shuffled(java.security.SecureRandom()).take(2))
    }

    private fun ask(w: Setup.Words, left: List<Int>) =
        _state.update { it.copy(setup = Setup.Quiz(w, left.first(), Phrase.std.options(w.words[left.first()]), left.drop(1)), error = null) }

    fun answer(word: String) {
        val q = _state.value.setup as? Setup.Quiz ?: return
        when {
            word != q.of.words[q.at] -> _state.update { it.copy(setup = q.of, error = t("bk.wrong")) }
            q.left.isNotEmpty() -> ask(q.of, q.left)
            else -> { turnOn(BackupKeys.of(q.of.entropy)); now() }
        }
    }

    /** The page is left: the words are gone. */
    fun leave() { if (_state.value.percent == null) _state.update { it.copy(setup = null, error = if (it.on) it.error else null) } }

    private fun turnOn(k: BackupKeys) {
        index().delete()
        prefs().edit().clear().putString("keys", wrap(k.raw)).commit()
        _state.value = BackupState(on = true)
    }

    /** Off: the copies on the server stay (the phrase still opens them) unless [erase]. */
    fun off(erase: Boolean) {
        scope.launch(Dispatchers.IO) {
            if (!lock.tryLock()) return@launch
            try {
                if (erase) {
                    val k = keys() ?: return@launch
                    ask("delete", k)
                }
                prefs().edit().clear().commit(); index().delete()
                _state.value = BackupState()
            } catch (e: Exception) { fail(e) } finally { lock.unlock() }
        }
    }

    // ---- Copying ----

    fun now() { scope.launch(Dispatchers.IO) { copy() } }

    private suspend fun copy() {
        val k = keys() ?: return
        if (!lock.tryLock()) return
        val awake = app.getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ember:backup").apply { acquire(3600_000L) }
        _state.update { it.copy(percent = 0, error = null) }
        try {
            val old = runCatching { JSONObject(index().readText()) }.getOrDefault(JSONObject())
            val seen = JSONObject()
            val files = files().map { f ->
                val path = f.relativeTo(app.filesDir).path
                val size = f.length(); val at = f.lastModified()
                val was = old.optJSONObject(path)?.takeIf { it.getLong("size") == size && it.getLong("at") == at }
                val e = was ?: JSONObject().put("path", path).put("size", size).put("at", at)
                    .put("pieces", JSONArray().also { a -> pieces(f) { b, n -> a.put(k.name(b, n)) } })
                seen.put(path, e); f to e
            }
            index().writeText(seen.toString())
            val names = files.flatMap { (_, e) -> strings(e.getJSONArray("pieces")) }
            val missing = strings(ask("missing", k, JSONObject().put("names", JSONArray(names))).getJSONArray("missing")).toMutableSet()
            val total = missing.size
            for ((f, e) in files) {
                if (strings(e.getJSONArray("pieces")).none { it in missing }) continue
                pieces(f) { b, n ->
                    val name = k.name(b, n)
                    if (missing.remove(name)) {
                        ask("put", k, JSONObject().put("name", name).put("data", b64(k.seal(b, name, n))))
                        _state.update { it.copy(percent = ((total - missing.size) * 100 / total).coerceIn(0, 99)) }
                    }
                }
            }
            val snap = JSONObject().put("v", 1).put("at", System.currentTimeMillis()).put("files", JSONArray(files.map { it.second }))
                .put("prefs", JSONObject().also { o -> PREFS.forEach { p -> o.put(p, dump(app.getSharedPreferences(p, Context.MODE_PRIVATE).all)) } })
            ask("snapshot", k, JSONObject().put("data", b64(k.seal(gzip(snap.toString().toByteArray()), "snapshot"))).put("names", JSONArray(names.distinct())))
            val bytes = ask("list", k).optLong("bytes")
            val at = System.currentTimeMillis()
            prefs().edit().putLong("last", at).putLong("bytes", bytes).apply()
            _state.update { it.copy(lastAt = at, bytes = bytes) }
        } catch (e: Exception) { fail(e) } finally {
            _state.update { it.copy(percent = null) }
            runCatching { awake.release() }
            lock.unlock()
        }
    }

    /** What is copied as files; the recording under way waits for the next time. */
    private fun files(): List<File> {
        val live = Recorder.live.value?.id?.toString()
        return listOf("recordings", "photos").flatMap { d -> File(app.filesDir, d).listFiles().orEmpty().filter { it.isFile && it.nameWithoutExtension != live } }
            .plus(File(app.filesDir, "mesh.json")).filter { it.isFile && PATH.matches(it.relativeTo(app.filesDir).path) }.sortedBy { it.path }
    }

    private inline fun pieces(f: File, each: (ByteArray, Int) -> Unit) {
        val buf = ByteArray(PIECE)
        f.inputStream().use { s ->
            while (true) {
                var n = 0
                while (n < PIECE) { val r = s.read(buf, n, PIECE - n); if (r < 0) break; n += r }
                if (n == 0) break
                each(buf, n)
            }
        }
    }

    // ---- Restoring ----

    /** Looks the copy up by the typed phrase; false: these are not the words (a typo). */
    fun find(typed: String): Boolean {
        val k = BackupKeys.of(Phrase.std.entropy(typed) ?: return false)
        _state.update { it.copy(percent = 0, restoring = true, error = null) }
        scope.launch(Dispatchers.IO) {
            try {
                val at = ask("list", k).getJSONArray("snapshots").let { if (it.length() == 0) throw HttpError(404, "no_copy") else it.getLong(0) }
                val s = JSONObject(String(gunzip(k.open(unb64(ask("read", k, JSONObject().put("at", at)).getString("data")), "snapshot"))))
                val paths = objects(s.getJSONArray("files")).map { it.getString("path") }
                val notes = runCatching { JSONArray(s.getJSONObject("prefs").getJSONObject("r1-notes").getJSONArray("list").getString(1)).length() }.getOrDefault(0)
                _state.update { it.copy(setup = Setup.Found(k, s.getLong("at"), notes, paths.count { p -> p.startsWith("recordings/") && p.endsWith(".json") },
                    paths.count { p -> p.startsWith("photos/") }, s)) }
            } catch (e: Exception) { fail(e) } finally { _state.update { it.copy(percent = null, restoring = false) } }
        }
        return true
    }

    /** Files first (added to those here), then the settings and lists (replaced), then the launcher starts anew with them. */
    fun restore() {
        val f = _state.value.setup as? Setup.Found ?: return
        scope.launch(Dispatchers.IO) {
            if (!lock.tryLock()) return@launch
            _state.update { it.copy(percent = 0, restoring = true, error = null) }
            try {
                val files = objects(f.snapshot.getJSONArray("files"))
                val total = files.sumOf { it.getJSONArray("pieces").length() }.coerceAtLeast(1)
                var done = 0
                for (e in files) {
                    val path = e.getString("path")
                    check(PATH.matches(path)) { "path" }
                    val to = File(app.filesDir, path)
                    val names = strings(e.getJSONArray("pieces"))
                    if (path.endsWith(".pcm") && to.length() == e.getLong("size")) { done += names.size; continue }
                    to.parentFile?.mkdirs()
                    val part = File(app.cacheDir, "restore.part")
                    part.outputStream().use { out ->
                        for (n in names) {
                            val b = f.keys.open(unb64(ask("get", f.keys, JSONObject().put("name", n)).getString("data")), n)
                            check(f.keys.name(b) == n) { "piece" }
                            out.write(b)
                            _state.update { it.copy(percent = (++done * 100 / total).coerceIn(0, 99)) }
                        }
                    }
                    if (!part.renameTo(to)) { part.copyTo(to, overwrite = true); part.delete() }
                    to.setLastModified(e.getLong("at"))
                }
                val all = f.snapshot.getJSONObject("prefs")
                for (p in PREFS) all.optJSONObject(p)?.let { load(app.getSharedPreferences(p, Context.MODE_PRIVATE), it) }
                index().delete()
                prefs().edit().clear().putString("keys", wrap(f.keys.raw)).putLong("last", f.at).commit()
                io.github.sirruf.ember.tools.Alarms.rescheduleAll(app); io.github.sirruf.ember.recorder.RecPlans.rescheduleAll(app)
                delay(300)
                // What is in memory is the old state and must not be written over the restored one: the home app starts again by itself.
                android.os.Process.killProcess(android.os.Process.myPid())
            } catch (e: Exception) { fail(e) } finally {
                _state.update { it.copy(percent = null, restoring = false) }
                lock.unlock()
            }
        }
    }

    // ---- Bits ----

    /** Settings with their types: {"key": ["s", value]}. */
    internal fun dump(all: Map<String, *>): JSONObject = JSONObject().also { o ->
        for ((k, v) in all) when (v) {
            is String -> o.put(k, JSONArray().put("s").put(v))
            is Boolean -> o.put(k, JSONArray().put("b").put(v))
            is Int -> o.put(k, JSONArray().put("i").put(v))
            is Long -> o.put(k, JSONArray().put("l").put(v))
            is Float -> o.put(k, JSONArray().put("f").put(v.toString()))
            is Set<*> -> o.put(k, JSONArray().put("set").put(JSONArray(v.map { it.toString() })))
        }
    }

    private fun load(p: android.content.SharedPreferences, o: JSONObject) {
        val e = p.edit().clear()
        for (k in o.keys()) { val a = o.getJSONArray(k); when (a.getString(0)) {
            "s" -> e.putString(k, a.getString(1))
            "b" -> e.putBoolean(k, a.getBoolean(1))
            "i" -> e.putInt(k, a.getInt(1))
            "l" -> e.putLong(k, a.getLong(1))
            "f" -> e.putFloat(k, a.getString(1).toFloat())
            "set" -> e.putStringSet(k, strings(a.getJSONArray(1)).toSet())
        } }
        check(e.commit()) { "prefs" }
    }

    private suspend fun ask(what: String, k: BackupKeys, body: JSONObject = JSONObject()) =
        client.signed("POST", "/v1/backup/$what", body.put("vault", k.vault), readTimeoutMs = 60_000)

    private fun fail(e: Exception) {
        if (e is kotlinx.coroutines.CancellationException) throw e
        android.util.Log.w("EmberBackup", "failed: ${e.javaClass.simpleName} ${(e as? HttpError)?.code.orEmpty()}")
        _state.update { it.copy(error = when ((e as? HttpError)?.code) {
            "no_copy" -> t("bk.no_copy")
            "not_paired" -> t("common.not_paired")
            "backup_full" -> t("bk.full")
            null -> if (e is java.io.IOException) t("bk.offline") else t("bk.failed")
            else -> t("bk.failed") + " (" + e.code + ")"
        }) }
    }

    private fun wifi(): Boolean {
        val cm = app.getSystemService(ConnectivityManager::class.java)
        val c = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return c.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) && c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    private fun strings(a: JSONArray) = (0 until a.length()).map { a.getString(it) }
    private fun objects(a: JSONArray) = (0 until a.length()).map { a.getJSONObject(it) }
    private fun b64(b: ByteArray) = Base64.encodeToString(b, Base64.NO_WRAP)
    private fun unb64(s: String) = Base64.decode(s, Base64.NO_WRAP)
    private fun gzip(b: ByteArray) = java.io.ByteArrayOutputStream().also { o -> GZIPOutputStream(o).use { it.write(b) } }.toByteArray()
    private fun gunzip(b: ByteArray) = GZIPInputStream(b.inputStream()).use { it.readBytes() }

    // The keys on the flash are sealed with a key that never leaves this device's Keystore.
    private fun master(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build())
            generateKey()
        }
    }

    private fun wrap(raw: ByteArray): String = Cipher.getInstance("AES/GCM/NoPadding").run { init(Cipher.ENCRYPT_MODE, master()); b64(iv + doFinal(raw)) }

    private fun keys(): BackupKeys? {
        val s = prefs().getString("keys", null) ?: return null
        return runCatching {
            val b = unb64(s)
            BackupKeys(Cipher.getInstance("AES/GCM/NoPadding").run { init(Cipher.DECRYPT_MODE, master(), GCMParameterSpec(128, b, 0, 12)); doFinal(b, 12, b.size - 12) })
        }.getOrElse { fail(IllegalStateException("keystore")); null }
    }

    private const val ALIAS = "r1-backup"
}
