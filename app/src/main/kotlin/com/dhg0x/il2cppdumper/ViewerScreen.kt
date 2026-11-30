package com.dhg0x.il2cppdumper

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dhg0x.il2cpp.index.DumpIndex

/**
 * Explorar o ultimo dump sem abrir o dump.cs/SDK.h: busca por nome no indice,
 * membros de um tipo com offsets e RVAs, e as mudancas desde a versao anterior.
 */
@Composable
fun ViewerScreen(
    state: ViewerState,
    onSearch: (String) -> Unit,
    onOpenType: (String) -> Unit,
    onBackToResults: () -> Unit,
    onOpenDiff: () -> Unit,
    onClose: () -> Unit
) {
    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        TextButton(onClick = if (state.owner != null || state.diff != null) onBackToResults else onClose, contentPadding = PaddingValues(0.dp)) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null)
            Spacer(Modifier.width(6.dp))
            Text(if (state.owner != null || state.diff != null) tr("Resultados") else tr("Voltar"))
        }
        Text(tr("Explorar dump"), style = MaterialTheme.typography.titleLarge)
        Text(state.status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (state.busy) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())

        when {
            state.diff != null -> DiffPanel(state.diff)
            state.owner != null -> MembersPanel(state.owner, state.members)
            else -> {
                var query by rememberSaveable { mutableStateOf(state.query) }
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it; if (it.length >= 3) onSearch(it) },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    shape = RoundedCornerShape(50),
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                    placeholder = { Text(tr("Classe, campo ou metodo (min. 3 letras)")) }
                )
                if (state.hasDiff) {
                    OutlinedButton(onClick = onOpenDiff, modifier = Modifier.fillMaxWidth()) {
                        Text(tr("Mudancas desde o dump anterior"))
                    }
                }
                LazyColumn(modifier = Modifier.fillMaxWidth()) {
                    items(state.results) { entry ->
                        EntryRow(entry, showOwner = entry.kind != DumpIndex.Kind.TYPE) {
                            onOpenType(entry.owner)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MembersPanel(owner: String, members: List<DumpIndex.Entry>) {
    val type = members.firstOrNull { it.kind == DumpIndex.Kind.TYPE }
    Text(owner, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
    type?.let { Text(it.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    LazyColumn(modifier = Modifier.fillMaxWidth()) {
        items(members.filter { it.kind != DumpIndex.Kind.TYPE }) { entry -> EntryRow(entry, showOwner = false, onClick = null) }
    }
}

@Composable
private fun DiffPanel(lines: List<String>) {
    val horizontal = rememberScrollState()
    LazyColumn(modifier = Modifier
        .fillMaxWidth()
        .horizontalScroll(horizontal)) {
        items(lines) { line ->
            val color = when {
                line.startsWith("+") -> MaterialTheme.colorScheme.primary
                line.startsWith("-") -> MaterialTheme.colorScheme.error
                line.startsWith("==") -> MaterialTheme.colorScheme.onSurface
                else -> MaterialTheme.colorScheme.onSurfaceVariant
            }
            Text(line, fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = color, softWrap = false)
        }
    }
}

@Composable
private fun EntryRow(entry: DumpIndex.Entry, showOwner: Boolean, onClick: (() -> Unit)?) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.Top
    ) {
        InfoChip(
            when (entry.kind) {
                DumpIndex.Kind.TYPE -> tr("tipo")
                DumpIndex.Kind.FIELD -> tr("campo")
                DumpIndex.Kind.METHOD -> tr("metodo")
                DumpIndex.Kind.PROPERTY -> tr("prop")
                DumpIndex.Kind.VALUE -> tr("valor")
            },
            accent = entry.kind == DumpIndex.Kind.TYPE
        )
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(entry.name, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            val detail = listOf(if (showOwner) entry.owner else "", entry.detail).filter { it.isNotEmpty() }.joinToString("  ·  ")
            if (detail.isNotEmpty()) {
                Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        if (entry.value.isNotEmpty()) {
            Spacer(Modifier.width(8.dp))
            Text(entry.value, fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
        }
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    Spacer(Modifier.height(0.dp))
}
