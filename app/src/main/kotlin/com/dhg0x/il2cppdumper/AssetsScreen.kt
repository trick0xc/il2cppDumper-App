package com.dhg0x.il2cppdumper

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Extracao de assets estilo AssetRipper: lista os arquivos Unity dos APKs do
 * jogo e exporta texturas (PNG), TextAssets, audio e MonoBehaviours (JSON).
 */
@Composable
fun AssetsScreen(
    state: AssetsState,
    onToggle: (String) -> Unit,
    onExport: () -> Unit,
    onCancel: () -> Unit,
    onClose: () -> Unit
) {
    Column(modifier = Modifier.fillMaxSize()) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(tr("Assets Unity"), style = MaterialTheme.typography.titleMedium)
            TextButton(onClick = onClose) { Text(tr("Fechar")) }
        }
        Text(state.stage, style = MaterialTheme.typography.bodySmall)
        if (state.unityVersion.isNotEmpty()) {
            Text("Unity ${state.unityVersion}", style = MaterialTheme.typography.bodySmall)
        }
        if (state.busy) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(8.dp))

        if (state.listed) {
            Text(tr("Exportar estas classes:"), style = MaterialTheme.typography.labelMedium)
            // As exportaveis primeiro; o resto so entra no assets.json.
            val classes = state.classCounts.entries
                .sortedWith(compareBy<Map.Entry<String, Int>>({ it.key !in state.exportable }, { -it.value }))
            LazyColumn(modifier = Modifier
                .fillMaxWidth()
                .height(220.dp)) {
                items(classes.toList()) { (name, count) ->
                    val exportable = name in state.exportable
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(
                            checked = name in state.selected,
                            enabled = exportable && !state.busy,
                            onCheckedChange = { onToggle(name) }
                        )
                        Text(
                            "$name  ($count)" + if (exportable) "" else tr("  - so no inventario"),
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (state.busy) {
                OutlinedButton(onClick = onCancel) { Text(tr("Cancelar")) }
            } else if (state.listed) {
                Button(onClick = onExport, enabled = state.selected.isNotEmpty()) { Text(tr("Exportar")) }
            }
        }
        if (state.outputDir.isNotEmpty()) {
            Text(state.outputDir, style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace)
        }
        Spacer(Modifier.height(8.dp))
        HorizontalDivider()
        val listState = rememberLazyListState()
        LaunchedEffect(state.log.size) {
            if (state.log.isNotEmpty()) listState.scrollToItem(state.log.size - 1)
        }
        LazyColumn(state = listState, modifier = Modifier
            .fillMaxWidth()
            .weight(1f)) {
            items(state.log) { line ->
                Text(line, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
            }
        }
    }
}
