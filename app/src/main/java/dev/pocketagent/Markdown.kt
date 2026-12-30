package dev.pocketagent

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private sealed interface Block {
    data class Code(val text: String) : Block
    data class Heading(val text: String) : Block
    data class Bullet(val marker: String, val indent: Int, val text: String) : Block
    data class Para(val text: String) : Block
}

private val BULLET = Regex("""^(\s*)([-*+]|\d+[.)])\s+(.*)""")
private val HEADING = Regex("""^#{1,6}\s+(.*)""")
private val INLINE = Regex("""`([^`]+)`|\*\*(.+?)\*\*|(?<![\w*])\*([^*\s][^*]*)\*|\[([^\]]+)]\((https?://[^)\s]+)\)""")

private fun parse(source: String): List<Block> {
    val out = mutableListOf<Block>()
    val para = mutableListOf<String>()
    fun flush() { if (para.isNotEmpty()) out += Block.Para(para.joinToString("\n")); para.clear() }
    val lines = source.lines()
    var i = 0
    while (i < lines.size) {
        val line = lines[i++]
        val bullet = BULLET.matchEntire(line)
        val heading = HEADING.matchEntire(line)
        when {
            line.trimStart().startsWith("```") -> {
                flush()
                val code = mutableListOf<String>()
                while (i < lines.size && !lines[i].trimStart().startsWith("```")) code += lines[i++]
                i++
                out += Block.Code(code.joinToString("\n"))
            }
            line.isBlank() -> flush()
            heading != null -> { flush(); out += Block.Heading(heading.groupValues[1]) }
            bullet != null -> {
                flush()
                val (indent, marker, text) = bullet.destructured
                out += Block.Bullet(if (marker[0].isDigit()) marker else "•", indent.length / 2, text)
            }
            else -> para += line
        }
    }
    flush()
    return out
}

private fun inline(text: String, accent: Color, codeBackground: Color): AnnotatedString = buildAnnotatedString {
    var at = 0
    for (m in INLINE.findAll(text)) {
        append(text.substring(at, m.range.first))
        val (code, bold, italic, label, url) = m.destructured
        when {
            code.isNotEmpty() -> withStyle(SpanStyle(fontFamily = FontFamily.Monospace, fontSize = 14.sp, background = codeBackground)) { append(code) }
            bold.isNotEmpty() -> withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(bold) }
            italic.isNotEmpty() -> withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { append(italic) }
            else -> withLink(LinkAnnotation.Url(url, TextLinkStyles(SpanStyle(color = accent, textDecoration = TextDecoration.Underline)))) { append(label) }
        }
        at = m.range.last + 1
    }
    append(text.substring(at))
}

/** The small part of Markdown that chat replies use. */
@Composable
fun Markdown(source: String, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val blocks = remember(source) { parse(source) }
    val style = MaterialTheme.typography.bodyLarge
    Column(modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        for (b in blocks) when (b) {
            is Block.Code -> Box(
                Modifier.fillMaxWidth().background(colors.surfaceContainerHigh, RoundedCornerShape(8.dp)).horizontalScroll(rememberScrollState()).padding(12.dp),
            ) { Text(b.text, fontFamily = FontFamily.Monospace, fontSize = 13.sp, lineHeight = 19.sp) }
            is Block.Heading -> Text(inline(b.text, colors.primary, colors.surfaceContainerHigh), style = MaterialTheme.typography.titleMedium)
            is Block.Bullet -> Row(Modifier.padding(start = (b.indent * 16).dp)) {
                Text(b.marker, style = style, modifier = Modifier.widthIn(min = 20.dp))
                Text(inline(b.text, colors.primary, colors.surfaceContainerHigh), style = style)
            }
            is Block.Para -> Text(inline(b.text, colors.primary, colors.surfaceContainerHigh), style = style)
        }
    }
}
