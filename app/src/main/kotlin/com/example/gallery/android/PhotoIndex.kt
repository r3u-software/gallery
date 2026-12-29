package com.example.gallery.android

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.os.BatteryManager
import android.os.PowerManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.label.ImageLabeling
import com.google.mlkit.vision.label.defaults.ImageLabelerOptions
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.example.gallery.server.AiStatus
import com.example.gallery.server.AlbumPolicy
import com.example.gallery.server.Feature
import com.example.gallery.server.IndexedPhoto
import com.example.gallery.server.Photo
import com.example.gallery.server.PhotoSearch
import java.util.concurrent.TimeUnit

/**
 * On-device photo analysis for "Ask AI" search. Everything here runs on the phone with ML Kit's bundled models
 * (no model is downloaded, and no photo, label or text is sent anywhere). The result is a small SQLite table in
 * app-private storage: for every photo a few labels and the text found in it.
 */

/** The user's choices for Ask AI: which albums are analysed, and whether to wait for the charger. */
class AiPrefs(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("ai", Context.MODE_PRIVATE)

    var onlyWhileCharging: Boolean
        get() = prefs.getBoolean("charging_only", true)
        set(v) { prefs.edit().putBoolean("charging_only", v).apply() }

    /** Albums the user ticked on, and albums the user ticked off. Everything else follows the default rule. */
    fun policy() = AlbumPolicy(
        included = prefs.getStringSet("included", emptySet()) ?: emptySet(),
        excluded = prefs.getStringSet("excluded", emptySet()) ?: emptySet(),
    )

    fun setAlbum(name: String, indexed: Boolean) {
        val p = policy()
        val inc = p.included.toMutableSet()
        val exc = p.excluded.toMutableSet()
        inc.remove(name); exc.remove(name)
        if (indexed) inc.add(name) else exc.add(name)
        prefs.edit().putStringSet("included", inc).putStringSet("excluded", exc).apply()
    }
}

/** photo_index(id, modified, labels, ocr). A row is current when `modified` equals the photo's date modified. */
class PhotoIndexDb(context: Context) : SQLiteOpenHelper(context.applicationContext, "photo_index.db", null, 1) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE photo_index (id INTEGER PRIMARY KEY, modified INTEGER NOT NULL, labels TEXT NOT NULL, ocr TEXT NOT NULL)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    fun put(id: Long, modified: Long, labels: List<String>, text: String) {
        val v = ContentValues().apply {
            put("id", id); put("modified", modified); put("labels", labels.joinToString("\n")); put("ocr", text)
        }
        writableDatabase.insertWithOnConflict("photo_index", null, v, SQLiteDatabase.CONFLICT_REPLACE)
        AiIndexHub.changed()
    }

    /** Photo id -> date modified it was analysed at. */
    fun versions(): Map<Long, Long> {
        val out = HashMap<Long, Long>()
        readableDatabase.rawQuery("SELECT id, modified FROM photo_index", null).use { c ->
            while (c.moveToNext()) out[c.getLong(0)] = c.getLong(1)
        }
        return out
    }

    fun all(): Map<Long, IndexedPhoto> {
        val out = HashMap<Long, IndexedPhoto>()
        readableDatabase.rawQuery("SELECT id, labels, ocr FROM photo_index", null).use { c ->
            while (c.moveToNext()) {
                val labels = c.getString(1).split('\n').filter { it.isNotEmpty() }
                out[c.getLong(0)] = IndexedPhoto(c.getLong(0), labels, c.getString(2))
            }
        }
        return out
    }

    /** Drops everything for photos that are gone or in albums that are now left out. */
    fun keepOnly(ids: Set<Long>) {
        val db = writableDatabase
        val stale = versions().keys.filter { it !in ids }
        if (stale.isEmpty()) return
        db.beginTransaction()
        try {
            stale.forEach { db.delete("photo_index", "id = ?", arrayOf(it.toString())) }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        AiIndexHub.changed()
    }

    fun clear() {
        writableDatabase.delete("photo_index", null, null)
        AiIndexHub.changed()
    }
}

/** Live progress for the app screen, plus the [PhotoSearch] the browser talks to. */
object AiIndexHub {
    @Volatile private var snapshot: Pair<Map<Long, Long>, Map<Long, IndexedPhoto>>? = null

    /** Compose reads these on the Features screen. */
    var indexed by mutableIntStateOf(0)
        private set
    var total by mutableIntStateOf(0)
        private set
    var running by mutableStateOf(false)
        private set

    fun changed() {
        snapshot = null
    }

    fun progress(indexed: Int, total: Int, running: Boolean) {
        this.indexed = indexed
        this.total = total
        this.running = running
    }

    internal fun cached(db: PhotoIndexDb): Pair<Map<Long, Long>, Map<Long, IndexedPhoto>> =
        snapshot ?: synchronized(this) {
            snapshot ?: (db.versions() to db.all()).also { snapshot = it }
        }

    fun isCharging(context: Context): Boolean {
        val i = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return false
        val s = i.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        return s == BatteryManager.BATTERY_STATUS_CHARGING || s == BatteryManager.BATTERY_STATUS_FULL
    }
}

/** What the server sees. [photos] is the live photo list (the same catalog the Photos app uses). */
class AiSearchProvider(context: Context, private val photos: () -> List<Photo>) : PhotoSearch {
    private val app = context.applicationContext
    private val db = PhotoIndexDb(app)
    private val prefs = AiPrefs(app)

    override fun albums(): AlbumPolicy = prefs.policy()

    override fun entries(): Map<Long, IndexedPhoto> = AiIndexHub.cached(db).second

    override fun status(): AiStatus {
        val policy = prefs.policy()
        val done = AiIndexHub.cached(db).first
        val eligible = photos().filter { policy.isIndexed(it.bucket) && it.mime.startsWith("image/") }
        val indexed = eligible.count { done[it.id] == it.modified }
        val pending = indexed < eligible.size
        val waiting = if (pending && !AiIndexHub.running && prefs.onlyWhileCharging && !AiIndexHub.isCharging(app)) "charger" else null
        return AiStatus(indexed, eligible.size, AiIndexHub.running, waiting)
    }
}

/** Schedules the analysis. It runs in WorkManager, only on a battery that is not low, and by default only while charging. */
object AiScheduler {
    private const val WORK = "r3u-ai-index"

    fun kick(context: Context, replace: Boolean = false, delaySeconds: Long = 0) {
        val app = context.applicationContext
        if (!FeaturePrefs(app).isEnabled(Feature.AI)) {
            WorkManager.getInstance(app).cancelUniqueWork(WORK)
            return
        }
        val constraints = Constraints.Builder()
            .setRequiresBatteryNotLow(true)
            .setRequiresCharging(AiPrefs(app).onlyWhileCharging)
            .build()
        val request = OneTimeWorkRequestBuilder<AiIndexWorker>()
            .setConstraints(constraints)
            .setInitialDelay(delaySeconds, TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(app).enqueueUniqueWork(
            WORK,
            if (replace) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP,
            request,
        )
    }

    fun stop(context: Context) {
        WorkManager.getInstance(context.applicationContext).cancelUniqueWork(WORK)
    }

    /** Called by the worker itself when it ran out of time before finishing: another pass follows shortly. */
    internal fun continueLater(context: Context) {
        val app = context.applicationContext
        val constraints = Constraints.Builder()
            .setRequiresBatteryNotLow(true)
            .setRequiresCharging(AiPrefs(app).onlyWhileCharging)
            .build()
        val request = OneTimeWorkRequestBuilder<AiIndexWorker>()
            .setConstraints(constraints)
            .setInitialDelay(60, TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(app).enqueueUniqueWork(WORK, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
    }
}

class AiIndexWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result {
        val more = try {
            PhotoIndexer.run(applicationContext) { isStopped }
        } catch (_: Exception) {
            false // the analyser could not start (for example on an unsupported device): leave search on what is indexed
        }
        if (more && !isStopped) AiScheduler.continueLater(applicationContext)
        return Result.success()
    }
}

object PhotoIndexer {
    /** WorkManager gives a job about 10 minutes; stop a little before so the job ends cleanly and chains on. */
    private const val BUDGET_MS = 8 * 60_000L
    private const val THROTTLE_MS = 150L
    private const val MAX_SIDE = 1280
    private const val MAX_LABELS = 8
    private const val MAX_TEXT = 4000

    /** Returns true when photos are still waiting, so another pass should be scheduled. */
    fun run(context: Context, stopped: () -> Boolean): Boolean {
        val app = context.applicationContext
        if (!FeaturePrefs(app).isEnabled(Feature.AI)) return false
        val prefs = AiPrefs(app)
        val policy = prefs.policy()
        val store = MediaStorePhotoStore(app)
        val eligible = store.loadAll().filter { policy.isIndexed(it.bucket) && it.mime.startsWith("image/") }
        val db = PhotoIndexDb(app)
        db.keepOnly(eligible.map { it.id }.toSet())
        val done = db.versions()
        val todo = eligible.filter { done[it.id] != it.modified }.sortedByDescending { it.dateTaken }
        var indexed = eligible.size - todo.size
        AiIndexHub.progress(indexed, eligible.size, todo.isNotEmpty())
        if (todo.isEmpty()) return false

        val labeler = ImageLabeling.getClient(ImageLabelerOptions.Builder().setConfidenceThreshold(0.6f).build())
        val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        val power = app.getSystemService(PowerManager::class.java)
        val deadline = System.currentTimeMillis() + BUDGET_MS
        var failures = 0
        var left = todo.size
        try {
            for ((n, photo) in todo.withIndex()) {
                if (stopped() || System.currentTimeMillis() > deadline) break
                if (n % 20 == 0 && !FeaturePrefs(app).isEnabled(Feature.AI)) break
                // A hot phone is left alone.
                if (power != null && power.currentThermalStatus >= PowerManager.THERMAL_STATUS_MODERATE) break
                val bitmap = decode(app, store, photo.id)
                if (bitmap == null) {
                    db.put(photo.id, photo.modified, emptyList(), "") // unreadable file: do not try it again until it changes
                } else {
                    try {
                        val image = InputImage.fromBitmap(bitmap, 0)
                        val labels = Tasks.await(labeler.process(image)).sortedByDescending { it.confidence }.take(MAX_LABELS).map { it.text }
                        val text = Tasks.await(recognizer.process(image)).text.take(MAX_TEXT)
                        db.put(photo.id, photo.modified, labels, text)
                        failures = 0
                    } catch (e: Exception) {
                        // The analyser itself failed: stop after a few in a row instead of marking photos as done.
                        if (++failures >= 3) break
                        continue
                    } finally {
                        bitmap.recycle()
                    }
                }
                indexed++
                left--
                if (n % 5 == 0) AiIndexHub.progress(indexed, eligible.size, true)
                try { Thread.sleep(THROTTLE_MS) } catch (_: InterruptedException) { break }
            }
        } finally {
            labeler.close()
            recognizer.close()
            AiIndexHub.progress(indexed, eligible.size, false)
        }
        return left > 0 && failures < 3 && !stopped() && FeaturePrefs(app).isEnabled(Feature.AI)
    }

    /** For the Features screen: (analysed, total) for the albums that are switched on, and every album with its photo count. */
    fun measure(context: Context): Pair<Pair<Int, Int>, List<Pair<String, Int>>> {
        val app = context.applicationContext
        val policy = AiPrefs(app).policy()
        val photos = MediaStorePhotoStore(app).loadAll()
        val done = PhotoIndexDb(app).versions()
        val eligible = photos.filter { policy.isIndexed(it.bucket) && it.mime.startsWith("image/") }
        val albums = photos.groupingBy { it.bucket.ifBlank { "Other" } }.eachCount().toList()
            .sortedWith(compareByDescending<Pair<String, Int>> { it.second }.thenBy { it.first })
        return (eligible.count { done[it.id] == it.modified } to eligible.size) to albums
    }

    private fun decode(context: Context, store: MediaStorePhotoStore, id: Long): Bitmap? = try {
        val source = ImageDecoder.createSource(context.contentResolver, store.uriOf(id))
        ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE // ML Kit cannot read hardware bitmaps
            val big = maxOf(info.size.width, info.size.height)
            if (big > MAX_SIDE) {
                val f = MAX_SIDE.toFloat() / big
                decoder.setTargetSize(maxOf(1, (info.size.width * f).toInt()), maxOf(1, (info.size.height * f).toInt()))
            }
        }
    } catch (_: Exception) {
        null
    }
}
