package kr.receiptbook

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

class LedgerDb(context: Context) : SQLiteOpenHelper(context, "ledger.db", null, 1) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE entries(
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                date TEXT NOT NULL,
                store TEXT NOT NULL,
                amount INTEGER NOT NULL,
                category TEXT NOT NULL,
                memo TEXT NOT NULL DEFAULT '',
                raw_text TEXT NOT NULL DEFAULT '',
                created_at INTEGER NOT NULL
            )"""
        )
        db.execSQL("CREATE INDEX idx_entries_date ON entries(date)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {}

    private fun values(e: Entry) = ContentValues().apply {
        put("date", e.date)
        put("store", e.store)
        put("amount", e.amount)
        put("category", e.category)
        put("memo", e.memo)
        put("raw_text", e.rawText)
    }

    fun insert(e: Entry): Long {
        val v = values(e).apply { put("created_at", System.currentTimeMillis()) }
        return writableDatabase.insert("entries", null, v)
    }

    fun update(e: Entry) {
        writableDatabase.update("entries", values(e), "id=?", arrayOf(e.id.toString()))
    }

    fun delete(id: Long) {
        writableDatabase.delete("entries", "id=?", arrayOf(id.toString()))
    }

    /** prefix 예: "2026-12" (해당 월), null 이면 전체 */
    fun list(monthPrefix: String?): List<Entry> {
        val c = if (monthPrefix == null) {
            readableDatabase.rawQuery("SELECT * FROM entries ORDER BY date DESC, id DESC", null)
        } else {
            readableDatabase.rawQuery(
                "SELECT * FROM entries WHERE date LIKE ? ORDER BY date DESC, id DESC",
                arrayOf("$monthPrefix%")
            )
        }
        return c.use { cur -> generateSequence { if (cur.moveToNext()) read(cur) else null }.toList() }
    }

    private fun read(c: Cursor) = Entry(
        id = c.getLong(c.getColumnIndexOrThrow("id")),
        date = c.getString(c.getColumnIndexOrThrow("date")),
        store = c.getString(c.getColumnIndexOrThrow("store")),
        amount = c.getLong(c.getColumnIndexOrThrow("amount")),
        category = c.getString(c.getColumnIndexOrThrow("category")),
        memo = c.getString(c.getColumnIndexOrThrow("memo")),
        rawText = c.getString(c.getColumnIndexOrThrow("raw_text")),
    )
}
