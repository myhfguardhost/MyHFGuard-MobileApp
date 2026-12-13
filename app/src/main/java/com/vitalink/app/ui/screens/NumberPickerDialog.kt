package com.vitalink.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

private const val ROW_HEIGHT_DP = 48
private const val VISIBLE_ROWS = 9

/**
 * A scrolling list of numbers in a dialog.
 *
 * It opens with the chosen value in the middle, or [startValue] when nothing is chosen yet
 * (e.g. SYS 120, DIA 80), so the patient can scroll up or down from a normal reading.
 * The value is only filled in when the patient taps a number.
 * Without a [startValue], an empty field opens with [fallbackStart] at the top.
 */
@Composable
internal fun NumberPickerDialog(
    title: String,
    values: List<Int>,
    selected: Int?,
    startValue: Int?,
    fallbackStart: Int? = null,
    onPick: (Int) -> Unit,
    onDismiss: () -> Unit
) {
    val listState = rememberLazyListState()
    val highlight = selected?.takeIf { it in values } ?: startValue?.takeIf { it in values }

    LaunchedEffect(Unit) {
        val index = highlight?.let { values.indexOf(it) }
        if (index != null) {
            // Put the highlighted number in the middle row.
            listState.scrollToItem((index - VISIBLE_ROWS / 2).coerceAtLeast(0))
        } else {
            val start = fallbackStart?.let { values.indexOf(it) }?.takeIf { it >= 0 } ?: 0
            listState.scrollToItem(start)
        }
    }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Card(Modifier.fillMaxWidth(0.86f)) {
            Column(Modifier.padding(12.dp)) {
                Text(title, fontWeight = FontWeight.Bold)
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxWidth().height((ROW_HEIGHT_DP * VISIBLE_ROWS).dp)
                ) {
                    items(values, key = { it }) { number ->
                        val isHighlighted = number == highlight
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(ROW_HEIGHT_DP.dp)
                                .background(
                                    if (isHighlighted) MaterialTheme.colorScheme.primaryContainer
                                    else MaterialTheme.colorScheme.surface
                                )
                                .clickable { onPick(number) }
                                .padding(horizontal = 16.dp),
                            contentAlignment = Alignment.CenterStart
                        ) {
                            Text(
                                number.toString(),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = if (isHighlighted) FontWeight.Bold else FontWeight.Normal
                            )
                        }
                    }
                }
            }
        }
    }
}
