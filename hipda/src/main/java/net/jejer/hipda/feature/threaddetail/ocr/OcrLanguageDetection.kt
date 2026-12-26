package net.jejer.hipda.feature.threaddetail.ocr

/** Number of visible characters inspected at the start of the OCR text (per product rule). */
internal const val OCR_LANGUAGE_SAMPLE_CHARS: Int = 20

private val OCR_DETECTION_URL_REGEX = Regex("(?i)\\b(?:https?://|www\\.)[^\\s]+")
private val OCR_DETECTION_EMAIL_REGEX = Regex("(?i)\\b[A-Z0-9._%+-]+@[A-Z0-9.-]+\\.[A-Z]{2,}\\b")

/**
 * Decides whether OCR text needs Chinese translation.
 *
 * Rule: inspect the first [sampleChars] visible (non-whitespace) characters after removing URLs
 * and e-mail addresses. Simplified/Traditional Chinese ideographs, digits, punctuation and common
 * symbols (full/half-width punctuation, math, currency, emoji, combining marks, format chars) are
 * allowed; any other letter (Latin, kana, Hangul, Cyrillic, ...) triggers translation.
 */
internal fun ocrNeedsTranslation(
    text: String,
    sampleChars: Int = OCR_LANGUAGE_SAMPLE_CHARS,
): Boolean {
    if (sampleChars <= 0) return false
    val cleaned = text
        .replace(OCR_DETECTION_URL_REGEX, " ")
        .replace(OCR_DETECTION_EMAIL_REGEX, " ")
    var examined = 0
    var index = 0
    while (index < cleaned.length && examined < sampleChars) {
        val codePoint = cleaned.codePointAt(index)
        index += Character.charCount(codePoint)
        if (Character.isWhitespace(codePoint) || Character.isSpaceChar(codePoint)) continue
        examined++
        if (!isAllowedOcrDetectionCodePoint(codePoint)) return true
    }
    return false
}

/** CJK ideographs (Simplified + Traditional, incl. extension blocks), digits and common symbols. */
internal fun isAllowedOcrDetectionCodePoint(codePoint: Int): Boolean {
    if (codePoint == 0x3007) return true // 〇 (ideographic number zero)
    if (codePoint in 0x4E00..0x9FFF || codePoint in 0x3400..0x4DBF || codePoint in 0xF900..0xFAFF ||
        codePoint in 0x20000..0x2EBEF || codePoint in 0x2F800..0x2FA1F || codePoint in 0x30000..0x323AF
    ) return true
    if (Character.isDigit(codePoint)) return true
    return when (Character.getType(codePoint)) {
        Character.CONNECTOR_PUNCTUATION.toInt(),
        Character.DASH_PUNCTUATION.toInt(),
        Character.START_PUNCTUATION.toInt(),
        Character.END_PUNCTUATION.toInt(),
        Character.INITIAL_QUOTE_PUNCTUATION.toInt(),
        Character.FINAL_QUOTE_PUNCTUATION.toInt(),
        Character.OTHER_PUNCTUATION.toInt(),
        Character.MATH_SYMBOL.toInt(),
        Character.CURRENCY_SYMBOL.toInt(),
        Character.MODIFIER_SYMBOL.toInt(),
        Character.OTHER_SYMBOL.toInt(),
        Character.OTHER_NUMBER.toInt(),
        Character.FORMAT.toInt(),
        Character.NON_SPACING_MARK.toInt(),
        Character.ENCLOSING_MARK.toInt(),
        Character.COMBINING_SPACING_MARK.toInt(),
        Character.CONTROL.toInt(),
        Character.SURROGATE.toInt(),
        Character.UNASSIGNED.toInt(),
        -> true
        else -> false
    }
}
