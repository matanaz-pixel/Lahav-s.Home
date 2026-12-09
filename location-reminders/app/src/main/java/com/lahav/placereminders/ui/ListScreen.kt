package com.lahav.placereminders.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.lahav.placereminders.R
import com.lahav.placereminders.data.Reminder
import com.lahav.placereminders.data.Trigger

@Composable
fun ListScreen(
    items: List<Reminder>,
    healthOk: Boolean,
    padding: PaddingValues,
    onOpen: (Reminder) -> Unit,
    onToggle: (Reminder, Boolean) -> Unit,
    onDelete: (Reminder) -> Unit,
    onHealth: () -> Unit,
) {
    var toDelete by remember { mutableStateOf<Reminder?>(null) }

    LazyColumn(
        Modifier.fillMaxSize().padding(padding),
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (!healthOk) item {
            Card(
                Modifier.fillMaxWidth().clickable(onClick = onHealth),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
            ) { Text(stringResource(R.string.health_banner), Modifier.padding(14.dp)) }
        }
        if (items.isEmpty()) item {
            Box(Modifier.fillMaxWidth().padding(top = 80.dp), contentAlignment = Alignment.Center) {
                Text(stringResource(R.string.list_empty), textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyLarge)
            }
        }
        items(items.sortedByDescending { it.createdAt }, key = { it.id }) { r ->
            Card(Modifier.fillMaxWidth().clickable { onOpen(r) }) {
                Row(Modifier.padding(start = 14.dp, end = 4.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(r.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (r.placeName.isNotBlank()) {
                            Text(r.placeName, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        Text(summary(r), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                        if (r.enabled && r.inside) Text(stringResource(R.string.inside_now), style = MaterialTheme.typography.labelSmall)
                    }
                    Switch(checked = r.enabled, onCheckedChange = { onToggle(r, it) })
                    IconButton(onClick = { toDelete = r }) {
                        Icon(Icons.Filled.Delete, contentDescription = stringResource(R.string.delete))
                    }
                }
            }
        }
    }

    toDelete?.let { r ->
        AlertDialog(
            onDismissRequest = { toDelete = null },
            text = { Text(stringResource(R.string.delete_confirm, r.title)) },
            confirmButton = { TextButton(onClick = { onDelete(r); toDelete = null }) { Text(stringResource(R.string.delete)) } },
            dismissButton = { TextButton(onClick = { toDelete = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

@Composable
private fun summary(r: Reminder): String {
    val parts = mutableListOf(
        stringResource(
            when (r.trigger) {
                Trigger.ENTER -> R.string.trigger_enter_short
                Trigger.EXIT -> R.string.trigger_exit_short
                Trigger.BOTH -> R.string.trigger_both_short
            }
        ),
        stringResource(R.string.meters, r.radiusM),
    )
    if (r.repeating) parts += stringResource(R.string.repeating_short)
    if (r.usesFastMode) parts += stringResource(R.string.fast_short)
    return parts.joinToString(" · ")
}
