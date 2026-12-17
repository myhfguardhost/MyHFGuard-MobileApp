package com.vitalink.app.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vitalink.app.util.AppLanguage
import com.vitalink.app.util.AppLanguageCode

internal class Words(val en: String, val ms: String, val zh: String, val ta: String) {
    val all get() = listOf(en, ms, zh, ta)
    val current
        get() = when (AppLanguage.current) {
            AppLanguageCode.ENGLISH -> en
            AppLanguageCode.MALAY -> ms
            AppLanguageCode.MANDARIN -> zh
            AppLanguageCode.TAMIL -> ta
        }
}

@Composable
internal fun SameSizeText(
    words: Words,
    modifier: Modifier = Modifier,
    style: TextStyle = LocalTextStyle.current,
    fontWeight: FontWeight? = null,
    color: Color = Color.Unspecified,
    textAlign: TextAlign? = null
) {
    val shown = words.current
    Box(modifier.fillMaxWidth(), contentAlignment = Alignment.CenterStart) {
        words.all.filter { it != shown }.forEach {
            Text(it, Modifier.fillMaxWidth().alpha(0f).clearAndSetSemantics {}, style = style, fontWeight = fontWeight, textAlign = textAlign)
        }
        Text(shown, Modifier.fillMaxWidth(), style = style, fontWeight = fontWeight, color = color, textAlign = textAlign)
    }
}

@Composable
internal fun OneLineText(text: String, modifier: Modifier = Modifier, style: TextStyle = LocalTextStyle.current) {
    BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
        Text(text, style = fittingStyle(listOf(text), style, maxWidth), maxLines = 1, softWrap = false, overflow = TextOverflow.Visible)
    }
}

@Composable
internal fun fittingStyle(texts: List<String>, style: TextStyle, width: Dp): TextStyle {
    val measurer = rememberTextMeasurer()
    val available = with(LocalDensity.current) { width.toPx() }
    val widest = texts.maxOf { measurer.measure(it, style, softWrap = false, maxLines = 1).size.width }
    return if (widest <= available) style else style.copy(fontSize = style.fontSize * (available / widest * 0.98f))
}

@Composable
internal fun Modifier.sameHeightButton(): Modifier {
    val textHeight = with(LocalDensity.current) { 28.sp.toDp() }
    return fillMaxWidth().height(textHeight + 20.dp)
}

@Composable
internal fun TwoDialogButtons(
    dismissText: String,
    onDismiss: () -> Unit,
    confirmText: String,
    onConfirm: () -> Unit,
    dismissEnabled: Boolean = true,
    confirmEnabled: Boolean = true,
    confirmColor: Color = MaterialTheme.colorScheme.primary
) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(onDismiss, Modifier.weight(1f).sameHeightButton(), enabled = dismissEnabled, contentPadding = PaddingValues(horizontal = 8.dp)) {
            OneLineText(dismissText)
        }
        TextButton(onConfirm, Modifier.weight(1f).sameHeightButton(), enabled = confirmEnabled, colors = ButtonDefaults.textButtonColors(contentColor = confirmColor), contentPadding = PaddingValues(horizontal = 8.dp)) {
            OneLineText(confirmText)
        }
    }
}

@Composable
internal fun SmallLabel(text: String) {
    Surface(color = Color(0xFFE3D3F1), shape = RoundedCornerShape(50)) {
        Text(
            text,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 1.dp),
            fontSize = 12.sp,
            lineHeight = 18.sp,
            fontWeight = FontWeight.Bold,
            color = Color(0xFF6A1B9A),
            maxLines = 1,
            softWrap = false
        )
    }
}
