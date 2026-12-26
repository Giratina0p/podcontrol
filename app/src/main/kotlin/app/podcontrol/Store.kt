package app.podcontrol

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.core.content.edit

/** User choices. The AirPods forget some of these, so they are sent again on every connect. */
class Prefs(context: Context) {
    private val p = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    fun stems(): Map<Stem, StemAction> = Press.entries.flatMap { press ->
        listOf(true, false).map { left ->
            val s = Stem(left, press)
            val saved = p.getString(key(s), null)
            s to (StemAction.entries.find { it.name == saved } ?: press.default)
        }
    }.toMap()

    fun setStem(s: Stem, a: StemAction) = p.edit { putString(key(s), a.name) }

    /** Only settings the user touched here. Others stay as the AirPods have them. */
    fun controls(): Map<Int, Pair<Int, Int>> = p.all.mapNotNull { (k, v) ->
        if (!k.startsWith("ctl_") || v !is Int) null
        else k.removePrefix("ctl_").toInt() to ((v and 0xFF) to (v shr 8))
    }.toMap()

    fun setControl(id: Int, a: Int, b: Int) = p.edit { putInt("ctl_$id", a or (b shl 8)) }

    var earPause: Boolean
        get() = p.getBoolean("ear_pause", true)
        set(v) = p.edit { putBoolean("ear_pause", v) }

    var spatial: Boolean
        get() = p.getBoolean("spatial", false)
        set(v) = p.edit { putBoolean("spatial", v) }

    var spatialStrength: Int
        get() = p.getInt("spatial_strength", 700)
        set(v) = p.edit { putInt("spatial_strength", v) }

    private fun key(s: Stem) = "stem_${if (s.left) "L" else "R"}_${s.press.name}"
}

class History(context: Context) : SQLiteOpenHelper(context, "battery.db", null, 1) {
    override fun onCreate(db: SQLiteDatabase) = db.execSQL(
        "CREATE TABLE sample(t INTEGER PRIMARY KEY, l INTEGER, r INTEGER, c INTEGER, lc INTEGER, rc INTEGER, mode INTEGER)"
    )

    override fun onUpgrade(db: SQLiteDatabase, old: Int, new: Int) = Unit

    fun add(s: Sample) {
        writableDatabase.insertWithOnConflict("sample", null, ContentValues().apply {
            put("t", s.time); put("l", s.left); put("r", s.right); put("c", s.case)
            put("lc", if (s.leftCharging) 1 else 0); put("rc", if (s.rightCharging) 1 else 0)
            put("mode", s.noise?.wire)
        }, SQLiteDatabase.CONFLICT_REPLACE)
        writableDatabase.delete("sample", "t < ?", arrayOf((s.time - KEEP).toString()))
    }

    fun since(t: Long): List<Sample> =
        readableDatabase.rawQuery("SELECT t,l,r,c,lc,rc,mode FROM sample WHERE t >= ? ORDER BY t", arrayOf(t.toString())).use { q ->
            buildList {
                fun int(i: Int) = if (q.isNull(i)) null else q.getInt(i)
                while (q.moveToNext()) add(
                    Sample(q.getLong(0), int(1), int(2), int(3), q.getInt(4) == 1, q.getInt(5) == 1, Noise.of(int(6)))
                )
            }
        }

    companion object { const val KEEP = 14 * 24 * 3_600_000L }
}
