package jp.contest.winter.ui.engine

import jp.contest.winter.ui.hud.HudLayout
import java.text.BreakIterator
import java.util.Locale

internal object RecipeDescription {
    private val spaces = Regex("\\s+")

    fun lines(description: String, width: Int): List<String> {
        val text = description.replace(spaces, " ").trim()
        recipeDescriptionLines[text]?.takeIf { lines -> lines.all { HudLayout.estimateTextWidthPx(it) <= width } }
            ?.let { return it }
        if (text.isEmpty()) return emptyList()

        // 設定で変更された説明は単語境界で折り返す。全文はツールチップで読める。
        val words = BreakIterator.getWordInstance(Locale.JAPANESE).apply { setText(text) }
        val boundaries = (generateSequence(words.next().takeIf { it != BreakIterator.DONE }) {
            words.next().takeIf { it != BreakIterator.DONE }
        }.filter { it == text.length || canBreak(text[it - 1], text[it]) } +
            text.indices.asSequence()
                .filter { text[it] in "・。" && it + 1 < text.length && canBreak(text[it], text[it + 1]) }
                .map { it + 1 })
            .distinct().sorted().toList()

        return buildList {
            var start = 0
            repeat(4) { lineIndex ->
                val rest = text.substring(start)
                if (HudLayout.estimateTextWidthPx(rest) <= width) {
                    add(rest)
                    return@buildList
                }
                val fits = boundaries.asSequence().dropWhile { it <= start }.takeWhile {
                    HudLayout.estimateTextWidthPx(text.substring(start, it).trimEnd()) <= width
                }.toList()
                if (lineIndex == 3 || fits.isEmpty()) {
                    val end = fits.lastOrNull {
                        HudLayout.estimateTextWidthPx(text.substring(start, it).trimEnd() + "…") <= width
                    } ?: start
                    add(text.substring(start, end).trimEnd() + "…")
                    return@buildList
                }
                val remainingWidth = width * (3 - lineIndex)
                val end = fits.lastOrNull {
                    text[it - 1] in "・。" &&
                        HudLayout.estimateTextWidthPx(text.substring(it).trimStart()) <= remainingWidth
                } ?: fits.last()
                add(text.substring(start, end).trimEnd())
                start = end
                while (start < text.length && text[start].isWhitespace()) start++
            }
        }
    }

    private fun canBreak(before: Char, after: Char): Boolean {
        if (after in "・。、，．！？）】』」％%℃" || before in "（【『「+-＋−") return false
        if (before.isDigit() && !after.isWhitespace()) return false
        if (before in 'ぁ'..'ゖ' && after in 'ぁ'..'ゖ') return false
        if (before in 'ァ'..'ヺ' || before == 'ー') {
            if (after in 'ァ'..'ヺ' || after == 'ー') return false
        }
        return true
    }
}
