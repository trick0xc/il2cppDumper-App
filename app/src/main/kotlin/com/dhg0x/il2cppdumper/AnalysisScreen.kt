package com.dhg0x.il2cppdumper

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dhg0x.il2cpp.arm64.MethodRef
import java.util.Locale

/**
 * Analise de codigo estilo Cpp2IL: busca metodos pelo nome, mostra o ARM64 de
 * cada um com chamadas, strings e TypeInfo resolvidos, e quem chama o metodo.
 */
@Composable
fun AnalysisScreen(
    state: AnalysisState,
    onSearchMethods: (String) -> Unit,
    onSearchStrings: (String) -> Unit,
    onOpenMethod: (MethodRef) -> Unit,
    onOpenAddress: (Long) -> Unit,
    onCallers: () -> Unit,
    onExport: () -> Unit,
    onCloseListing: () -> Unit,
    onClose: () -> Unit
) {
    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(tr("Analise de codigo (arm64)"), style = MaterialTheme.typography.titleMedium)
            TextButton(onClick = onClose) { Text(tr("Fechar")) }
        }
        if (state.busy) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        if (state.status.isNotEmpty()) {
            Text(state.status, style = MaterialTheme.typography.bodySmall)
        }
        if (state.error.isNotEmpty()) {
            Text(state.error, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
        Spacer(Modifier.height(8.dp))

        val listing = state.listing
        if (listing != null) {
            ListingPanel(state, listing, onOpenAddress, onCallers, onExport, onCloseListing)
        } else {
            SearchPanel(state, onSearchMethods, onSearchStrings, onOpenMethod, onOpenAddress)
        }
    }
}

@Composable
private fun SearchPanel(
    state: AnalysisState,
    onSearchMethods: (String) -> Unit,
    onSearchStrings: (String) -> Unit,
    onOpenMethod: (MethodRef) -> Unit,
    onOpenAddress: (Long) -> Unit
) {
    var query by rememberSaveable { mutableStateOf("") }
    var mode by rememberSaveable { mutableIntStateOf(0) }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (mode == 0) Button(onClick = { mode = 0 }) { Text(tr("Metodos")) }
        else OutlinedButton(onClick = { mode = 0 }) { Text(tr("Metodos")) }
        if (mode == 1) Button(onClick = { mode = 1 }) { Text("Strings") }
        else OutlinedButton(onClick = { mode = 1 }) { Text("Strings") }
    }
    Spacer(Modifier.height(8.dp))
    OutlinedTextField(
        value = query,
        onValueChange = { query = it },
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
        label = { Text(if (mode == 0) tr("Nome do metodo (Tipo\$\$Metodo)") else tr("Texto da string")) }
    )
    Spacer(Modifier.height(8.dp))
    Button(
        enabled = !state.busy && query.isNotBlank(),
        onClick = { if (mode == 0) onSearchMethods(query) else onSearchStrings(query) }
    ) { Text(tr("Buscar")) }
    Spacer(Modifier.height(8.dp))

    LazyColumn(modifier = Modifier.fillMaxWidth()) {
        if (mode == 0) {
            items(state.methods) { method ->
                ResultRow(
                    title = method.name,
                    subtitle = "RVA 0x${hex(method.rva)}" + if (method.aliases > 0) tr("  (+%s nomes)", method.aliases) else "",
                    onClick = { onOpenMethod(method) }
                )
            }
        } else {
            items(state.strings) { ref ->
                ResultRow(
                    title = "\"${ref.literal.take(120)}\"",
                    subtitle = "${ref.site.method.name}  @ 0x${hex(ref.site.siteAddress)}",
                    onClick = { onOpenAddress(ref.site.siteAddress) }
                )
            }
        }
    }
}

@Composable
private fun ListingPanel(
    state: AnalysisState,
    listing: ListingView,
    onOpenAddress: (Long) -> Unit,
    onCallers: () -> Unit,
    onExport: () -> Unit,
    onCloseListing: () -> Unit
) {
    Text(listing.title, style = MaterialTheme.typography.titleSmall, maxLines = 3, overflow = TextOverflow.Ellipsis)
    Text(listing.note, style = MaterialTheme.typography.bodySmall)
    Spacer(Modifier.height(6.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = onCloseListing) { Text(tr("Voltar")) }
        OutlinedButton(onClick = onCallers, enabled = !state.busy && listing.method != null) { Text(tr("Quem chama")) }
        OutlinedButton(onClick = onExport, enabled = !state.busy && listing.method != null) { Text(tr("Exportar")) }
    }
    Spacer(Modifier.height(6.dp))

    val callers = state.callers
    if (callers != null) {
        Text(tr("Chamado por (%s):", callers.size), style = MaterialTheme.typography.labelMedium)
        LazyColumn(modifier = Modifier
            .fillMaxWidth()
            .height(160.dp)) {
            items(callers) { site ->
                ResultRow(
                    title = site.method.name,
                    subtitle = tr("chamada em 0x%s", hex(site.siteAddress)),
                    onClick = { onOpenAddress(site.siteAddress) }
                )
            }
        }
        HorizontalDivider()
    }

    // Uma rolagem horizontal compartilhada: linhas de assembly com comentario sao longas.
    val horizontal = rememberScrollState()
    LazyColumn(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(horizontal)
    ) {
        items(listing.lines) { line ->
            Text(line, fontFamily = FontFamily.Monospace, fontSize = 10.sp, softWrap = false)
        }
    }
}

@Composable
private fun ResultRow(title: String, subtitle: String, onClick: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 6.dp)
    ) {
        Text(title, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text(subtitle, style = MaterialTheme.typography.labelSmall)
    }
    HorizontalDivider()
}

private fun hex(value: Long): String = java.lang.Long.toHexString(value).uppercase(Locale.ROOT)
