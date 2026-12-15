package kr.receiptbook

import kotlin.math.abs

/** OCR 결과의 한 줄 (ML Kit 의존성 없이 테스트할 수 있도록 단순한 형태로 둠) */
data class OcrLine(val text: String, val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val centerY: Int get() = (top + bottom) / 2
    val height: Int get() = (bottom - top).coerceAtLeast(1)
}

data class ParsedReceipt(val storeName: String?, val total: Long?, val date: String?)

/**
 * 영수증 OCR 텍스트에서 상호명 / 총 결제금액 / 날짜를 추정한다.
 * 한국 영수증·카드 매출전표·키오스크 영수증의 흔한 표기를 기준으로 한 휴리스틱.
 */
object ReceiptParser {

    // 앞에 있을수록 우선순위가 높음 (공백 제거 후 비교)
    private val TOTAL_KEYWORDS = listOf(
        "받을금액", "총결제금액", "결제금액", "결제대상금액", "청구금액", "청구액", "카드결제금액", "신용카드결제", "승인금액",
        "총합계", "합계금액", "총금액", "총액", "판매총액", "결제액", "합계", "TOTAL", "AMOUNT", "결제", "계",
    )

    // 이 단어로 시작하는 칸은 총액이 아님
    private val TOTAL_EXCLUDES = listOf(
        "부가세", "부가가치세", "세액", "과세", "면세", "공급가", "받은금액", "받은돈", "거스름", "잔돈", "잔액",
        "포인트", "POINT", "할인", "수량", "봉사료", "단가", "합계수량", "적립", "쿠폰", "가용", "누적", "에누리",
    )

    // 칸을 나누는 기준이 되는 그 밖의 라벨
    private val OTHER_LABELS = listOf(
        "승인번호", "가맹점번호", "카드번호", "거래번호", "주문번호", "대기번호", "사업자", "대표", "할부", "일시불",
        "거래일", "거래일시", "판매일", "TEL", "전화",
    )

    private val ALL_LABELS = (TOTAL_KEYWORDS.filter { it.length >= 2 } + TOTAL_EXCLUDES + OTHER_LABELS)
        .distinct().sortedByDescending { it.length }

    /** "총 합 계"처럼 글자 사이 공백이 있어도 찾는 라벨 정규식 */
    private val LABEL_RX = Regex(
        ALL_LABELS.joinToString("|") { lbl -> lbl.map { Regex.escape(it.toString()) }.joinToString("\\s*") },
        RegexOption.IGNORE_CASE
    )

    private val STORE_LABEL = Regex("""^\s*(?:상\s*호\s*명?|가\s*맹\s*점\s*명?|매\s*장\s*명|점\s*포\s*명|업\s*체\s*명|STORE)\s*[:：.\]]?\s*(.*)$""", RegexOption.IGNORE_CASE)

    private val STORE_JUNK = listOf(
        "영수증", "매출전표", "고객용", "보관용", "카드사", "RECEIPT", "거래명세", "사업자", "대표", "TEL", "전화", "주소", "번호",
        "HTTP", "WWW", ".COM", "환영", "감사합니다", "WELCOME", "POS", "NO.", "재발행", "교환", "환불", "일시", "날짜", "주문",
        "계산원", "캐셔", "담당", "테이블", "현금", "카드", "승인", "품명", "상품명", "단가", "수량", "금액", "IC", "신용",
        "무인", "키오스크", "KIOSK", "대기", "매장식사", "포장", "TAKEOUT", "TAKE OUT", "배달", "픽업", "번호표", "호출",
        "고객", "회원", "멤버십", "POINT", "포인트", "할부", "일시불",
    )

    /** 자주 보는 프랜차이즈/브랜드 — 이 단어가 들어간 줄을 상호명으로 우선 선택 */
    private val BRANDS = listOf(
        "롯데리아", "맥도날드", "버거킹", "KFC", "맘스터치", "서브웨이", "노브랜드버거", "프랭크버거", "쉐이크쉑",
        "스타벅스", "투썸플레이스", "투썸", "이디야", "메가커피", "메가MGC", "빽다방", "컴포즈커피", "컴포즈", "할리스", "폴바셋",
        "파스쿠찌", "커피빈", "공차", "더벤티", "매머드", "탐앤탐스", "엔제리너스", "파리바게뜨", "뚜레쥬르", "던킨", "배스킨라빈스",
        "설빙", "GS25", "CU", "세븐일레븐", "이마트24", "이마트", "홈플러스", "롯데마트", "코스트코", "트레이더스", "다이소",
        "올리브영", "노브랜드", "하나로마트", "교촌", "BBQ", "BHC", "굽네", "처갓집", "네네치킨", "푸라닭", "도미노", "피자헛",
        "파파존스", "피자스쿨", "김밥천국", "본죽", "한솥", "역전우동", "홍콩반점", "새마을식당", "CGV", "메가박스",
        "롯데시네마", "교보문고", "영풍문고", "무신사", "유니클로", "ABC마트", "탑텐", "스파오", "아트박스",
    )

    private val AMOUNT = Regex("""(?<![\d\-.,:/])(\d{1,3}(?:[,.]\d{3})+|\d{3,7})(?:\s*원)?(?![\d\-]|[.,:/]\d)""")
    private val SPACED_THOUSANDS = Regex("""(\d)\s*([,.])\s*(\d{3})(?!\d)""")
    private val PHONE = Regex("""\d{2,4}\s*[-)]\s*\d{3,4}\s*-\s*\d{4}""")
    private val BIZ_NO = Regex("""\d{3}\s*-\s*\d{2}\s*-\s*\d{4,5}""")
    private val DATE_FULL = Regex("""(20\d{2})\s*[.\-/년]\s*(\d{1,2})\s*[.\-/월]\s*(\d{1,2})""")
    private val DATE_SHORT = Regex("""(?<!\d)(\d{2})[./](\d{2})[./](\d{2})(?!\d)""")
    private val TIME = Regex("""\d{1,2}\s*:\s*\d{2}(?:\s*:\s*\d{2})?""")
    private val ADDRESS_HINT = Regex("""(시|구|동|로|길|읍|면|리|번지)\s*\d|\d+\s*(번지|호|층)|(특별시|광역시|도\s)""")

    fun parse(rawLines: List<OcrLine>): ParsedReceipt {
        val lines = rawLines.filter { it.text.isNotBlank() }.sortedWith(compareBy({ it.top }, { it.left }))
        return ParsedReceipt(findStore(lines), findTotal(lines), findDate(lines))
    }

    private fun norm(s: String) = s.replace(" ", "").replace("\t", "").uppercase()

    // ---------------- 금액 ----------------

    /** 줄에서 금액 후보 추출 (전화번호/사업자번호/날짜/시간 제거, "10, 100" 같은 OCR 공백 보정) */
    fun amountsIn(text: String): List<Long> {
        var t = text
        t = BIZ_NO.replace(t, " ")
        t = PHONE.replace(t, " ")
        t = DATE_FULL.replace(t, " ")
        t = DATE_SHORT.replace(t, " ")
        t = TIME.replace(t, " ")
        repeat(3) { t = SPACED_THOUSANDS.replace(t, "$1$2$3") }
        return AMOUNT.findAll(t).mapNotNull { m ->
            m.groupValues[1].replace(",", "").replace(".", "").toLongOrNull()
        }.filter { it in 100..50_000_000 }.toList()
    }

    /**
     * "총 합 계 10,100   할 인 0" 처럼 한 줄에 칸이 여러 개인 경우를 위해
     * 라벨이 시작되는 위치마다 줄을 나눈다. (나뉜 칸은 원래 줄의 위치를 그대로 씀)
     */
    fun segments(line: OcrLine): List<OcrLine> {
        val starts = LABEL_RX.findAll(line.text).map { it.range.first }.filter { it > 0 }.toMutableList()
        if (starts.isEmpty()) return listOf(line)
        starts.add(0, 0)
        starts.add(line.text.length)
        return starts.zipWithNext().map { (a, b) -> line.copy(text = line.text.substring(a, b)) }
            .filter { it.text.isNotBlank() }
    }

    private fun startsWithLabel(seg: OcrLine): Boolean {
        val m = LABEL_RX.find(seg.text) ?: return false
        return seg.text.substring(0, m.range.first).isBlank()
    }

    private fun keywordRank(n: String): Int? {
        for ((i, k) in TOTAL_KEYWORDS.withIndex()) {
            when (k) {
                // "계" 한 글자는 "계: 12,000" 처럼 줄이 거의 그것뿐일 때만
                "계" -> if (n == "계" || n.startsWith("계:") || n.startsWith("계₩")) return i
                "결제" -> if (n.startsWith("결제") && !n.contains("일시") && !n.contains("방법") && !n.contains("수단")) return i
                else -> if (n.startsWith(k) || (n.contains(k) && n.indexOf(k) <= 2)) return i
            }
        }
        return null
    }

    private fun findTotal(lines: List<OcrLine>): Long? {
        data class Cand(val rank: Int, val amount: Long)
        val segs = lines.flatMap { segments(it) }
        val valueSegs = segs.filter { !startsWithLabel(it) }   // 라벨이 아닌 칸 (금액만 있는 칸 등)
        val cands = mutableListOf<Cand>()

        for (seg in segs) {
            val n = norm(seg.text)
            val rank = keywordRank(n) ?: continue
            if (TOTAL_EXCLUDES.any { n.startsWith(it) }) continue

            // 1) 같은 칸의 숫자
            var amt = amountsIn(seg.text).lastOrNull()

            // 2) 같은 높이(행), 오른쪽에 있는 라벨 없는 칸 중 가장 가까운 것
            if (amt == null) {
                amt = valueSegs.asSequence()
                    .filter { it.left > seg.left && abs(it.centerY - seg.centerY) <= seg.height * 0.7 }
                    .sortedBy { it.left }
                    .mapNotNull { amountsIn(it.text).lastOrNull() }
                    .firstOrNull()
            }

            // 3) 바로 아랫줄의 라벨 없는 칸
            if (amt == null) {
                amt = valueSegs.asSequence()
                    .filter { it.top > seg.centerY && it.top - seg.bottom <= seg.height * 1.6 }
                    .sortedBy { it.top }
                    .mapNotNull { amountsIn(it.text).lastOrNull() }
                    .firstOrNull()
            }

            if (amt != null) cands += Cand(rank, amt)
        }

        if (cands.isNotEmpty()) {
            val bestRank = cands.minOf { it.rank }
            return cands.filter { it.rank == bestRank }.maxOf { it.amount }
        }

        // 키워드를 못 찾으면: 콤마가 있거나 '원'이 붙은 금액 중 최댓값 (제외 라벨 칸 빼고)
        return segs.filter { s -> TOTAL_EXCLUDES.none { norm(s.text).startsWith(it) } }
            .flatMap { s ->
                val formatted = Regex("""\d{1,3}\s*(?:,\s*\d{3})+|\d+\s*원""").containsMatchIn(s.text)
                if (formatted) amountsIn(s.text) else emptyList()
            }
            .maxOrNull()
    }

    // ---------------- 상호명 ----------------

    private fun cleanStore(s: String): String {
        var t = s
        t = PHONE.replace(t, " ")
        t = BIZ_NO.replace(t, " ")
        t = t.replace(Regex("""사\s*업\s*자\s*(등\s*록)?\s*(번\s*호)?\s*[:：]?"""), " ")
        t = t.replace(Regex("""(TEL|전화|대표자?|사업자).*$""", RegexOption.IGNORE_CASE), " ")
        t = t.replace(Regex("""^[\[\]<>*#=\-_:.\s]+|[\[\]<>*#=\-_:.\s]+$"""), "")
        return t.replace(Regex("""\s{2,}"""), " ").trim()
    }

    private fun looksLikeName(s: String): Boolean {
        if (s.length < 2) return false
        val letters = s.count { it.isLetter() }
        val digits = s.count { it.isDigit() }
        if (letters < 2 || digits > letters) return false
        if (ADDRESS_HINT.containsMatchIn(s)) return false
        val n = norm(s)
        return STORE_JUNK.none { n.contains(norm(it)) }
    }

    private fun brandIn(s: String): Boolean {
        val n = norm(s)
        return BRANDS.any { b ->
            val nb = norm(b)
            // CU 처럼 짧은 영문 브랜드는 단어 경계가 있을 때만
            if (nb.length <= 3 && nb.all { it in 'A'..'Z' || it.isDigit() }) Regex("""(^|[^A-Z])$nb([^A-Z]|$)""").containsMatchIn(s.uppercase())
            else n.contains(nb)
        }
    }

    private fun findStore(lines: List<OcrLine>): String? {
        // 1) "상호: OOO", "가맹점명 OOO" 같은 라벨
        for (line in lines) {
            val m = STORE_LABEL.find(line.text) ?: continue
            var value = m.groupValues[1]
            if (value.startsWith("번호") || norm(line.text).contains("가맹점번호")) continue
            if (value.isBlank()) {
                value = lines.filter { it !== line && it.left > line.left && abs(it.centerY - line.centerY) <= line.height * 0.7 }
                    .minByOrNull { it.left }?.text ?: ""
            }
            val v = cleanStore(value)
            if (v.length >= 2 && v.count { it.isLetter() } >= 2) return v
        }

        // 2) 위쪽 줄들에 점수를 매겨서 가장 그럴듯한 줄
        data class Cand(val name: String, val score: Int, val order: Int)
        val cands = mutableListOf<Cand>()
        lines.take(18).forEachIndexed { i, line ->
            val hadBizNo = BIZ_NO.containsMatchIn(line.text)
            val v = cleanStore(line.text)
            if (!looksLikeName(v)) return@forEachIndexed
            var score = 0
            if (brandIn(v)) score += 6
            if (hadBizNo) score += 4                      // "사업자번호 + 상호" 형태 (POS/키오스크 영수증)
            if (Regex("""(점|지점|본점|직영점)$""").containsMatchIn(v)) score += 2
            if (v.contains("(주)") || v.contains("㈜") || v.contains("주식회사")) score += 2
            if (i < 4) score += 1
            if (v.count { it in '가'..'힣' } >= 3) score += 1
            cands += Cand(v, score, i)
        }
        return cands.sortedWith(compareByDescending<Cand> { it.score }.thenBy { it.order }).firstOrNull()?.name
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
