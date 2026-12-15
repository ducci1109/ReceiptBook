package kr.receiptbook

import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.korean.KoreanTextRecognizerOptions
import java.io.File
import java.time.LocalDate
import java.time.YearMonth

class MainActivity : AppCompatActivity() {

    companion object {
        const val XLSX_MIME = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
        const val PREF_AUTO_SAVE = "auto_save"
    }

    private lateinit var db: LedgerDb
    private val adapter = EntryAdapter { showEntryDialog(it, null) }
    private var month: YearMonth = YearMonth.now()
    private var pendingPhoto: Uri? = null
    private var pendingExport: List<Entry> = emptyList()
    private var pendingExportTitle = ""

    private val recognizer by lazy { TextRecognition.getClient(KoreanTextRecognizerOptions.Builder().build()) }
    private val prefs by lazy { getSharedPreferences("settings", MODE_PRIVATE) }

    private lateinit var txtMonth: TextView
    private lateinit var txtTotal: TextView
    private lateinit var txtCount: TextView
    private lateinit var txtEmpty: TextView

    private val takePicture = registerForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val uri = pendingPhoto
        if (ok && uri != null) recognize(uri)
    }

    private val pickImage = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) recognize(uri)
    }

    private val createXlsx = registerForActivityResult(ActivityResultContracts.CreateDocument(XLSX_MIME)) { uri ->
        if (uri != null) exportTo(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        db = LedgerDb(this)

        savedInstanceState?.let { s ->
            s.getString("photo")?.let { pendingPhoto = Uri.parse(it) }
            s.getString("month")?.let { month = YearMonth.parse(it) }
        }

        txtMonth = findViewById(R.id.txtMonth)
        txtTotal = findViewById(R.id.txtTotal)
        txtCount = findViewById(R.id.txtCount)
        txtEmpty = findViewById(R.id.txtEmpty)

        findViewById<RecyclerView>(R.id.recycler).apply {
            layoutManager = LinearLayoutManager(this@MainActivity)
            adapter = this@MainActivity.adapter
        }

        findViewById<View>(R.id.btnPrev).setOnClickListener { month = month.minusMonths(1); refresh() }
        findViewById<View>(R.id.btnNext).setOnClickListener { month = month.plusMonths(1); refresh() }
        findViewById<View>(R.id.btnScan).setOnClickListener { launchCamera() }
        findViewById<View>(R.id.btnGallery).setOnClickListener {
            pickImage.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        }
        findViewById<View>(R.id.btnManual).setOnClickListener {
            showEntryDialog(Entry(date = defaultDate(), store = "", amount = 0, category = "기타"), null)
        }
        findViewById<View>(R.id.btnExport).setOnClickListener { askExport() }
        findViewById<View>(R.id.btnSettings).setOnClickListener { showSettings() }

        refresh()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        pendingPhoto?.let { outState.putString("photo", it.toString()) }
        outState.putString("month", month.toString())
    }

    private fun defaultDate(): String =
        if (month == YearMonth.now()) LocalDate.now().toString() else month.atDay(1).toString()

    private fun refresh() {
        txtMonth.text = "${month.year}년 ${month.monthValue}월"
        val list = db.list(month.toString())
        adapter.submit(list)
        txtTotal.text = Money.format(list.sumOf { it.amount })
        txtCount.text = "${list.size}건"
        txtEmpty.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    // ---------------- 촬영 / OCR ----------------

    private fun launchCamera() {
        val dir = File(cacheDir, "receipts").apply { mkdirs() }
        val now = System.currentTimeMillis()
        dir.listFiles()?.filter { now - it.lastModified() > 24L * 60 * 60 * 1000 }?.forEach { it.delete() }
        val file = File(dir, "receipt_$now.jpg")
        val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
        pendingPhoto = uri
        try {
            takePicture.launch(uri)
        } catch (e: ActivityNotFoundException) {
            toast("카메라 앱을 찾을 수 없어요")
        }
    }

    private fun progressDialog(msg: String): AlertDialog {
        val pad = (20 * resources.displayMetrics.density).toInt()
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(pad, pad, pad, pad)
            addView(ProgressBar(this@MainActivity))
            addView(TextView(this@MainActivity).apply {
                text = msg
                textSize = 16f
                setPadding(pad, 0, 0, 0)
            })
        }
        return MaterialAlertDialogBuilder(this).setView(row).setCancelable(false).show()
    }

    private fun recognize(uri: Uri) {
        val image = try {
            InputImage.fromFilePath(this, uri)
        } catch (e: Exception) {
            toast("이미지를 열 수 없어요")
            return
        }
        val progress = progressDialog("영수증 읽는 중…")
        recognizer.process(image)
            .addOnSuccessListener { text ->
                progress.dismiss()
                val lines = text.textBlocks.flatMap { block ->
                    block.lines.mapNotNull { line ->
                        line.boundingBox?.let { b -> OcrLine(line.text, b.left, b.top, b.right, b.bottom) }
                    }
                }
                if (lines.isEmpty()) toast("글자를 찾지 못했어요. 직접 입력해 주세요.")
                val p = ReceiptParser.parse(lines)
                val store = p.storeName ?: ""
                val entry = Entry(
                    date = p.date ?: LocalDate.now().toString(),
                    store = store,
                    amount = p.total ?: 0,
                    category = Categories.guess(store),
                    rawText = text.text,
                )
                if (prefs.getBoolean(PREF_AUTO_SAVE, false) && p.total != null && store.isNotBlank()) {
                    val id = db.insert(entry)
                    month = YearMonth.parse(entry.date.substring(0, 7))
                    refresh()
                    Snackbar.make(findViewById<View>(android.R.id.content),
                        "${entry.store} ${Money.format(entry.amount)} 저장됨", Snackbar.LENGTH_LONG)
                        .setAction("수정") { showEntryDialog(entry.copy(id = id), uri) }
                        .show()
                } else {
                    showEntryDialog(entry, uri)
                }
            }
            .addOnFailureListener { e ->
                progress.dismiss()
                toast("인식 실패: ${e.message}")
            }
    }

    private fun loadPreview(uri: Uri): Bitmap? = try {
        if (Build.VERSION.SDK_INT >= 28) {
            val src = ImageDecoder.createSource(contentResolver, uri)
            ImageDecoder.decodeBitmap(src) { decoder, info, _ ->
                val w = info.size.width
                val h = info.size.height
                val scale = maxOf(1, maxOf(w, h) / 1200)
                decoder.setTargetSize(w / scale, h / scale)
            }
        } else {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 1200) sample *= 2
            contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
            }
        }
    } catch (e: Exception) {
        null
    }

    // ---------------- 입력 / 수정 다이얼로그 ----------------

    private fun showEntryDialog(entry: Entry, imageUri: Uri?) {
        val v = layoutInflater.inflate(R.layout.dialog_entry, null)
        val img = v.findViewById<ImageView>(R.id.imgPreview)
        val layStore = v.findViewById<TextInputLayout>(R.id.layStore)
        val layAmount = v.findViewById<TextInputLayout>(R.id.layAmount)
        val edStore = v.findViewById<TextInputEditText>(R.id.edStore)
        val edAmount = v.findViewById<TextInputEditText>(R.id.edAmount)
        val edDate = v.findViewById<TextInputEditText>(R.id.edDate)
        val edMemo = v.findViewById<TextInputEditText>(R.id.edMemo)
        val spCat = v.findViewById<Spinner>(R.id.spCategory)
        val txtRawToggle = v.findViewById<TextView>(R.id.txtRawToggle)
        val txtRaw = v.findViewById<TextView>(R.id.txtRaw)
        val chkAuto = v.findViewById<CheckBox>(R.id.chkAutoSave)

        imageUri?.let { u -> loadPreview(u)?.let { img.setImageBitmap(it); img.visibility = View.VISIBLE } }

        edStore.setText(entry.store)
        edAmount.setText(if (entry.amount > 0) entry.amount.toString() else "")
        edMemo.setText(entry.memo)
        var date = entry.date
        edDate.setText(date)
        edDate.setOnClickListener {
            val d = runCatching { LocalDate.parse(date) }.getOrDefault(LocalDate.now())
            android.app.DatePickerDialog(this, { _, y, m, day ->
                date = "%04d-%02d-%02d".format(y, m + 1, day)
                edDate.setText(date)
            }, d.year, d.monthValue - 1, d.dayOfMonth).show()
        }

        spCat.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, Categories.ALL)
        spCat.setSelection(Categories.ALL.indexOf(entry.category).coerceAtLeast(0))

        if (entry.rawText.isNotBlank()) {
            txtRawToggle.visibility = View.VISIBLE
            txtRaw.text = entry.rawText
            txtRawToggle.setOnClickListener {
                txtRaw.visibility = if (txtRaw.visibility == View.VISIBLE) View.GONE else View.VISIBLE
            }
        }

        val isNewScan = entry.id == 0L && imageUri != null
        chkAuto.visibility = if (isNewScan) View.VISIBLE else View.GONE
        chkAuto.isChecked = prefs.getBoolean(PREF_AUTO_SAVE, false)

        // 상호명 입력 시 카테고리 자동 추천 (사용자가 직접 바꾸기 전까지)
        var userPickedCategory = entry.id != 0L
        spCat.setOnTouchListener { _, _ -> userPickedCategory = true; false }
        edStore.setOnFocusChangeListener { _, hasFocus ->
            if (!hasFocus && !userPickedCategory) {
                spCat.setSelection(Categories.ALL.indexOf(Categories.guess(edStore.text.toString())).coerceAtLeast(0))
            }
        }

        val builder = MaterialAlertDialogBuilder(this)
            .setTitle(if (entry.id == 0L) "영수증 내용 확인" else "내역 수정")
            .setView(v)
            .setPositiveButton("저장", null)
            .setNegativeButton("취소", null)
        if (entry.id != 0L) builder.setNeutralButton("삭제", null)
        val dialog = builder.show()

        dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener {
            val store = edStore.text.toString().trim()
            val amount = edAmount.text.toString().replace(",", "").trim().toLongOrNull() ?: 0L
            layStore.error = if (store.isEmpty()) "상호명을 입력하세요" else null
            layAmount.error = if (amount <= 0) "금액을 입력하세요" else null
            if (store.isEmpty() || amount <= 0) return@setOnClickListener

            val saved = entry.copy(
                store = store,
                amount = amount,
                date = date,
                category = Categories.ALL[spCat.selectedItemPosition],
                memo = edMemo.text.toString().trim(),
            )
            if (saved.id == 0L) db.insert(saved) else db.update(saved)
            if (isNewScan) prefs.edit().putBoolean(PREF_AUTO_SAVE, chkAuto.isChecked).apply()
            month = YearMonth.parse(saved.date.substring(0, 7))
            refresh()
            dialog.dismiss()
        }
        if (entry.id != 0L) {
            dialog.getButton(android.content.DialogInterface.BUTTON_NEUTRAL).setOnClickListener {
                MaterialAlertDialogBuilder(this)
                    .setMessage("'${entry.store}' 내역을 삭제할까요?")
                    .setPositiveButton("삭제") { _, _ ->
                        db.delete(entry.id)
                        refresh()
                        dialog.dismiss()
                    }
                    .setNegativeButton("취소", null)
                    .show()
            }
        }
    }

    // ---------------- 설정 ----------------

    private fun showSettings() {
        val checked = booleanArrayOf(prefs.getBoolean(PREF_AUTO_SAVE, false))
        MaterialAlertDialogBuilder(this)
            .setTitle("설정")
            .setMultiChoiceItems(arrayOf("스캔 후 확인 없이 바로 저장\n(상호명·금액을 찾았을 때)"), checked) { _, _, isChecked ->
                prefs.edit().putBoolean(PREF_AUTO_SAVE, isChecked).apply()
            }
            .setPositiveButton("닫기", null)
            .show()
    }

    // ---------------- 엑셀 내보내기 ----------------

    private fun askExport() {
        val monthLabel = "${month.year}년 ${month.monthValue}월"
        MaterialAlertDialogBuilder(this)
            .setTitle("엑셀로 내보내기")
            .setItems(arrayOf("$monthLabel 내역", "전체 기록")) { _, which ->
                if (which == 0) {
                    pendingExport = db.list(month.toString())
                    pendingExportTitle = "$monthLabel 가계부"
                } else {
                    pendingExport = db.list(null)
                    pendingExportTitle = "전체 가계부"
                }
                if (pendingExport.isEmpty()) {
                    toast("내보낼 내역이 없어요")
                    return@setItems
                }
                val name = if (which == 0) "가계부_$month.xlsx" else "가계부_전체_${LocalDate.now()}.xlsx"
                try {
                    createXlsx.launch(name)
                } catch (e: ActivityNotFoundException) {
                    toast("파일 저장 화면을 열 수 없어요")
                }
            }
            .show()
    }

    private fun exportTo(uri: Uri) {
        try {
            contentResolver.openOutputStream(uri)?.use { XlsxWriter.write(it, pendingExport, pendingExportTitle) }
                ?: throw IllegalStateException("파일을 열 수 없음")
        } catch (e: Exception) {
            toast("저장 실패: ${e.message}")
            return
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("엑셀 파일 저장 완료")
            .setMessage("${pendingExport.size}건, 합계 ${Money.format(pendingExport.sumOf { it.amount })}")
            .setPositiveButton("공유하기") { _, _ ->
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = XLSX_MIME
                    putExtra(Intent.EXTRA_STREAM, uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                startActivity(Intent.createChooser(send, "가계부 공유"))
            }
            .setNegativeButton("닫기", null)
            .show()
    }
}
