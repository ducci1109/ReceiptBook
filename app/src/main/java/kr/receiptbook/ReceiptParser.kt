package kr.receiptbook

/** OCR 결과의 한 줄 (ML Kit 의존성 없이 테스트할 수 있도록 단순한 형태로 둠) */
data class OcrLine(val text: String, val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val centerY: Int get() = (top + bottom) / 2
    val height: Int get() = (bottom - top).coerceAtLeast(1)
}

data class ParsedReceipt(val storeName: String?, val total: Long?, val date: String?)

/**
 * 영수증 OCR 텍스트에서 상호명 / 총 결제금액 / 날짜를 추정한다.
 * 한국 영수증·카드 매출전표의 흔한 표기를 기준으로 한 휴리스틱.
 */
object ReceiptParser {

    // 앞에 있을수록 우선순위가 높음 (공백 제거 후 비교)
    private val TOTAL_KEYWORDS = listOf(
        "받을금액", "총결제금액", "결제금액", "결제대상금액", "청구금액", "카드결제금액", "신용카드결제", "승인금액",
        "총합계", "합계금액", "총금액", "총액", "판매총액", "결제액", "합계", "TOTAL", "AMOUNT", "결제", "계",
    )

    // 이 단어가 들어간 줄은 총액이 아님
    private val TOTAL_EXCLUDES = listOf(
        "부가세", "부가가치세", "세액", "과세", "면세", "공급가", "받은금액", "받은돈", "받은돈액", "거스름", "잔돈", "잔액",
        "포인트", "할인", "수량", "봉사료", "단가", "합계수량", "적립", "쿠폰", "가용", "누적",
    )

    private val STORE_LABEL = Regex("""^\s*(?:상\s*호\s*명?|가\s*맹\s*점\s*명?|매\s*장\s*명|점\s*포\s*명|업\s*체\s*명|STORE)\s*[:：.\]]?\s*(.*)$""", RegexOption.IGNORE_CASE)

    private val STORE_JUNK = listOf(
        "영수증", "매출전표", "고객용", "보관용", "카드사", "RECEIPT", "거래명세", "사업자", "대표", "TEL", "전화", "주소", "번호",
        "HTTP", "WWW", ".COM", "환영", "감사합니다", "WELCOME", "POS", "NO.", "재발행", "교환", "환불", "일시", "날짜", "주문",
        "계산원", "캐셔", "담당", "테이블", "현금", "카드", "승인", "품명", "상품명", "단가", "수량", "금액", "IC", "신용",
    )

    private val AMOUNT = Regex("""(?<![\d\-.,:/])(\d{1,3}(?:[,.]\d{3})+|\d{3,8})(?:\s*원)?(?![\d\-]|[.,:/]\d)""")
    private val PHONE = Regex("""\d{2,4}\s*[-)]\s*\d{3,4}\s*-\s*\d{4}""")
    private val BIZ_NO = Regex("""\d{3}\s*-\s*\d{2}\s*-\s*\d{5}""")
    private val DATE_FULL = Regex("""(20\d{2})\s*[.\-/년]\s*(\d{1,2})\s*[.\-/월]\s*(\d{1,2})""")
    private val DATE_SHORT = Regex("""(?<!\d)(\d{2})[./](\d{2})[./](\d{2})(?!\d)""")
    private val TIME = Regex("""\d{1,2}\s*:\s*\d{2}(?:\s*:\s*\d{2})?""")

    fun parse(rawLines: List<OcrLine>): ParsedReceipt {
        val lines = rawLines.filter { it.text.isNotBlank() }.sortedWith(compareBy({ it.top }, { it.left }))
        return ParsedReceipt(findStore(lines), findTotal(lines), findDate(lines))
    }

    // ---------------- 금액 ----------------

    private fun norm(s: String) = s.replace(" ", "").replace("\t", "").uppercase()

    /** 줄에서 금액 후보 추출 (전화번호/사업자번호/날짜/시간 제거 후) */
    fun amountsIn(text: String): List<Long> {
        var t = text
        t = BIZ_NO.replace(t, " ")
        t = PHONE.replace(t, " ")
        t = DATE_FULL.replace(t, " ")
        t = DATE_SHORT.replace(t, " ")
        t = TIME.replace(t, " ")
        return AMOUNT.findAll(t).mapNotNull { m ->
            m.groupValues[1].replace(",", "").replace(".", "").toLongOrNull()
        }.filter { it in 100..50_000_000 }.toList()
    }

    private fun isExcluded(n: String) = TOTAL_EXCLUDES.any { n.contains(it) }

    private fun keywordRank(n: String): Int? {
        for ((i, k) in TOTAL_KEYWORDS.withIndex()) {
            if (k == "계") {
                // "계" 한 글자는 "합 계", "계:" 같이 줄이 거의 그것뿐일 때만
                if (n == "계" || n.startsWith("계:") || n.startsWith("계₩")) return i
                continue
            }
            if (k == "결제") {
                if (n.startsWith("결제") && !n.contains("일시") && !n.contains("방법") && !n.contains("수단")) return i
                continue
            }
            if (n.contains(k)) return i
        }
        return null
    }

    private fun findTotal(lines: List<OcrLine>): Long? {
        data class Cand(val rank: Int, val amount: Long, val top: Int)
        val cands = mutableListOf<Cand>()

        for (line in lines) {
            val n = norm(line.text)
            if (isExcluded(n)) continue
            val rank = keywordRank(n) ?: continue

            // 1) 같은 줄의 숫자 (키워드 뒤쪽)
            var amt = amountsIn(line.text).lastOrNull()

            // 2) 같은 높이(행)에 있는, 오른쪽의 다른 줄
            if (amt == null) {
                amt = lines.asSequence()
                    .filter { it !== line && it.left >= line.left && kotlin.math.abs(it.centerY - line.centerY) <= line.height * 0.7 }
                    .filter { !isExcluded(norm(it.text)) }
                    .sortedBy { it.left }
                    .mapNotNull { amountsIn(it.text).lastOrNull() }
                    .lastOrNull()
            }

            // 3) 바로 아랫줄
            if (amt == null) {
                amt = lines.asSequence()
                    .filter { it.top > line.centerY && it.top - line.bottom <= line.height * 1.6 }
                    .filter { !isExcluded(norm(it.text)) && keywordRank(norm(it.text)) == null }
                    .sortedBy { it.top }
                    .mapNotNull { amountsIn(it.text).lastOrNull() }
                    .firstOrNull()
            }

            if (amt != null) cands += Cand(rank, amt, line.top)
        }

        if (cands.isNotEmpty()) {
            val bestRank = cands.minOf { it.rank }
            val best = cands.filter { it.rank == bestRank }
            // 같은 등급이면 가장 큰 금액 (합계 > 개별 결제수단 일부)
            return best.maxByOrNull { it.amount }!!.amount
        }

        // 키워드를 못 찾으면: 콤마가 있거나 '원'이 붙은 금액 중 최댓값
        val fallback = lines.filter { !isExcluded(norm(it.text)) }
            .flatMap { l ->
                val formatted = Regex("""\d{1,3}(?:,\d{3})+|\d+\s*원""").containsMatchIn(l.text)
                if (formatted) amountsIn(l.text) else emptyList()
            }
        return fallback.maxOrNull()
    }

    // ---------------- 상호명 ----------------

    private fun cleanStore(s: String): String {
        var t = s
        t = PHONE.replace(t, " ")
        t = BIZ_NO.replace(t, " ")
        t = t.replace(Regex("""(TEL|전화|대표자?|사업자).*$""", RegexOption.IGNORE_CASE), " ")
        t = t.replace(Regex("""^[\[\]<>*#=\-_:.\s]+|[\[\]<>*#=\-_:.\s]+$"""), "")
        return t.replace(Regex("""\s{2,}"""), " ").trim()
    }

    private fun looksLikeName(s: String): Boolean {
        if (s.length < 2) return false
        val letters = s.count { it.isLetter() }
        val digits = s.count { it.isDigit() }
        if (letters < 2 || digits > letters) return false
        val n = norm(s)
        return STORE_JUNK.none { n.contains(it) }
    }

    private fun findStore(lines: List<OcrLine>): String? {
        // 1) "상호: OOO", "가맹점명 OOO" 같은 라벨
        for (line in lines) {
            val m = STORE_LABEL.find(line.text) ?: continue
            var value = m.groupValues[1]
            if (value.startsWith("번호") || norm(line.text).contains("가맹점번호")) continue
            if (value.isBlank()) {
                value = lines.filter { it !== line && it.left > line.left && kotlin.math.abs(it.centerY - line.centerY) <= line.height * 0.7 }
                    .minByOrNull { it.left }?.text ?: ""
            }
            val v = cleanStore(value)
            if (v.length >= 2 && v.count { it.isLetter() } >= 2) return v
        }
        // 2) 맨 위쪽 줄들 중 상호명처럼 보이는 첫 줄
        val top = lines.take(10)
        for (line in top) {
            val v = cleanStore(line.text)
            if (looksLikeName(v)) return v
        }
        return null
    }

    // ---------------- 날짜 ----------------

    private fun findDate(lines: List<OcrLine>): String? {
        for (line in lines) {
            DATE_FULL.find(line.text)?.let { m ->
                val (y, mo, d) = m.destructured
                valid(y.toInt(), mo.toInt(), d.toInt())?.let { return it }
            }
        }
        for (line in lines) {
            DATE_SHORT.find(line.text)?.let { m ->
                val (y, mo, d) = m.destructured
                valid(2000 + y.toInt(), mo.toInt(), d.toInt())?.let { return it }
            }
        }
        return null
    }

    private fun valid(y: Int, m: Int, d: Int): String? {
        if (y !in 2000..2099 || m !in 1..12 || d !in 1..31) return null
        return "%04d-%02d-%02d".format(y, m, d)
    }
}
