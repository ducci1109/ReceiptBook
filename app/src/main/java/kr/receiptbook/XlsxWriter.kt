package kr.receiptbook

import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * 외부 라이브러리 없이 .xlsx(Office Open XML)를 직접 만든다.
 * 시트1: 가계부 내역 (+ 합계 수식), 시트2: 카테고리별 합계
 */
object XlsxWriter {

    fun write(out: OutputStream, entries: List<Entry>, title: String) {
        val sorted = entries.sortedWith(compareBy({ it.date }, { it.id }))
        ZipOutputStream(out).use { zip ->
            fun put(name: String, content: String) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(content.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
            put("[Content_Types].xml", contentTypes())
            put("_rels/.rels", rootRels())
            put("xl/workbook.xml", workbook())
            put("xl/_rels/workbook.xml.rels", workbookRels())
            put("xl/styles.xml", styles())
            put("xl/worksheets/sheet1.xml", ledgerSheet(sorted, title))
            put("xl/worksheets/sheet2.xml", categorySheet(sorted))
        }
    }

    // ---- 셀 헬퍼 (s = 스타일 인덱스: 0 기본, 1 헤더, 2 금액, 3 굵은 금액, 4 굵은 글자, 5 제목) ----
    private fun esc(s: String): String {
        val sb = StringBuilder()
        for (c in s) {
            when {
                c == '&' -> sb.append("&amp;")
                c == '<' -> sb.append("&lt;")
                c == '>' -> sb.append("&gt;")
                c == '"' -> sb.append("&quot;")
                c == '\t' || c == '\n' || c == '\r' -> sb.append(' ')
                c.code < 0x20 -> {}
                else -> sb.append(c)
            }
        }
        return sb.toString()
    }

    private fun col(i: Int): String = ('A' + i).toString()
    private fun str(ref: String, v: String, s: Int = 0) =
        """<c r="$ref" t="inlineStr" s="$s"><is><t xml:space="preserve">${esc(v)}</t></is></c>"""
    private fun num(ref: String, v: Long, s: Int = 2) = """<c r="$ref" s="$s"><v>$v</v></c>"""
    private fun formula(ref: String, f: String, cached: Long, s: Int = 3) = """<c r="$ref" s="$s"><f>${esc(f)}</f><v>$cached</v></c>"""

    private fun ledgerSheet(list: List<Entry>, title: String): String {
        val rows = StringBuilder()
        rows.append("""<row r="1">${str("A1", title, 5)}</row>""")
        val headers = listOf("날짜", "상호명", "카테고리", "금액(원)", "메모")
        rows.append("<row r=\"3\">")
        headers.forEachIndexed { i, h -> rows.append(str("${col(i)}3", h, 1)) }
        rows.append("</row>")
        var r = 4
        for (e in list) {
            rows.append("<row r=\"$r\">")
            rows.append(str("A$r", e.date))
            rows.append(str("B$r", e.store))
            rows.append(str("C$r", e.category))
            rows.append(num("D$r", e.amount))
            rows.append(str("E$r", e.memo))
            rows.append("</row>")
            r++
        }
        val last = r - 1
        val total = list.sumOf { it.amount }
        rows.append("<row r=\"$r\">")
        rows.append(str("C$r", "합계", 4))
        if (list.isEmpty()) rows.append(num("D$r", 0, 3)) else rows.append(formula("D$r", "SUM(D4:D$last)", total))
        rows.append("</row>")

        return sheetXml(
            cols = listOf(12.0, 28.0, 14.0, 14.0, 30.0),
            rows = rows.toString(),
            freezeRow = 3,
            autoFilter = if (list.isEmpty()) null else "A3:E$last",
        )
    }

    private fun categorySheet(list: List<Entry>): String {
        val groups = list.groupBy { it.category }
            .map { (k, v) -> Triple(k, v.size, v.sumOf { it.amount }) }
            .sortedByDescending { it.third }
        val rows = StringBuilder()
        rows.append("<row r=\"1\">${str("A1", "카테고리", 1)}${str("B1", "건수", 1)}${str("C1", "합계(원)", 1)}</row>")
        var r = 2
        for ((cat, cnt, sum) in groups) {
            rows.append("<row r=\"$r\">${str("A$r", cat)}${num("B$r", cnt.toLong(), 0)}${num("C$r", sum)}</row>")
            r++
        }
        val last = r - 1
        val total = list.sumOf { it.amount }
        rows.append("<row r=\"$r\">${str("A$r", "전체", 4)}${num("B$r", list.size.toLong(), 4)}")
        if (groups.isEmpty()) rows.append(num("C$r", 0, 3)) else rows.append(formula("C$r", "SUM(C2:C$last)", total))
        rows.append("</row>")
        return sheetXml(cols = listOf(16.0, 8.0, 16.0), rows = rows.toString(), freezeRow = 1, autoFilter = null)
    }

    private fun sheetXml(cols: List<Double>, rows: String, freezeRow: Int, autoFilter: String?): String {
        val colXml = cols.mapIndexed { i, w -> """<col min="${i + 1}" max="${i + 1}" width="$w" customWidth="1"/>""" }.joinToString("")
        val pane = """<sheetViews><sheetView workbookViewId="0"><pane ySplit="$freezeRow" topLeftCell="A${freezeRow + 1}" activePane="bottomLeft" state="frozen"/></sheetView></sheetViews>"""
        val filter = autoFilter?.let { """<autoFilter ref="$it"/>""" } ?: ""
        return """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">$pane<cols>$colXml</cols><sheetData>$rows</sheetData>$filter</worksheet>"""
    }

    private fun contentTypes() = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/><Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/><Override PartName="/xl/worksheets/sheet2.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/><Override PartName="/xl/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml"/></Types>"""

    private fun rootRels() = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/></Relationships>"""

    private fun workbook() = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets><sheet name="가계부" sheetId="1" r:id="rId1"/><sheet name="카테고리별" sheetId="2" r:id="rId2"/></sheets></workbook>"""

    private fun workbookRels() = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/><Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet2.xml"/><Relationship Id="rId3" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/></Relationships>"""

    private fun styles() = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><fonts count="3"><font><sz val="11"/><name val="맑은 고딕"/></font><font><b/><sz val="11"/><name val="맑은 고딕"/></font><font><b/><sz val="14"/><name val="맑은 고딕"/></font></fonts><fills count="3"><fill><patternFill patternType="none"/></fill><fill><patternFill patternType="gray125"/></fill><fill><patternFill patternType="solid"><fgColor rgb="FFE8F0FE"/><bgColor indexed="64"/></patternFill></fill></fills><borders count="2"><border><left/><right/><top/><bottom/><diagonal/></border><border><left/><right/><top/><bottom style="thin"><color rgb="FF9AA0A6"/></bottom><diagonal/></border></borders><cellStyleXfs count="1"><xf numFmtId="0" fontId="0" fillId="0" borderId="0"/></cellStyleXfs><cellXfs count="6"><xf numFmtId="0" fontId="0" fillId="0" borderId="0" xfId="0"/><xf numFmtId="0" fontId="1" fillId="2" borderId="1" xfId="0" applyFont="1" applyFill="1" applyBorder="1"/><xf numFmtId="3" fontId="0" fillId="0" borderId="0" xfId="0" applyNumberFormat="1"/><xf numFmtId="3" fontId="1" fillId="0" borderId="0" xfId="0" applyNumberFormat="1" applyFont="1"/><xf numFmtId="0" fontId="1" fillId="0" borderId="0" xfId="0" applyFont="1"/><xf numFmtId="0" fontId="2" fillId="0" borderId="0" xfId="0" applyFont="1"/></cellXfs><cellStyles count="1"><cellStyle name="Normal" xfId="0" builtinId="0"/></cellStyles></styleSheet>"""
}
