package com.dhg0x.il2cppdumper

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp

/**
 * Dumpar a partir de arquivos: a lib (libil2cpp.so, libunity.so ou uma lib
 * dumpada da memoria) e, se houver, o global-metadata.dat. Sem metadata, ele e
 * procurado dentro da propria lib.
 */
@Composable
fun ManualScreen(
    state: ManualState,
    onPickLibrary: () -> Unit,
    onPickMetadata: () -> Unit,
    onClearMetadata: () -> Unit,
    onDumped: (Boolean) -> Unit,
    onDumpBase: (String) -> Unit,
    onCodeRegistration: (String) -> Unit,
    onMetadataRegistration: (String) -> Unit,
    onPickProfile: () -> Unit,
    onClearProfile: () -> Unit,
    onContinue: () -> Unit,
    onClose: () -> Unit
) {
    val idle = state.busy.isEmpty()
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        TextButton(onClick = onClose, contentPadding = PaddingValues(0.dp)) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null)
            Spacer(Modifier.width(6.dp))
            Text(tr("Jogos"))
        }
        Text(tr("Dumpar arquivos"), style = MaterialTheme.typography.titleLarge)
        Text(
            tr("Para jogos que nao estao instalados, libs tiradas da memoria ou arquivos de outro aparelho."),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (!idle) {
            Text(state.busy, style = MaterialTheme.typography.bodySmall)
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }
        if (state.error.isNotEmpty()) {
            Text(state.error, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }

        SectionCard(tr("Biblioteca")) {
            Text(
                tr("libil2cpp.so, libunity.so (IL2CPP embutido, Standoff 2) ou libUE4.so (Unreal Engine)"),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            PickedRow(state.library, extra = listOf(state.libraryAbi, state.unrealVersion.takeIf { it.isNotEmpty() }?.let { "Unreal Engine $it" }.orEmpty())
                .filter { it.isNotEmpty() }.joinToString("  ·  "))
            OutlinedButton(onClick = onPickLibrary, enabled = idle) {
                Icon(Icons.Default.FolderOpen, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text(if (state.library == null) tr("Escolher .so") else tr("Trocar .so"))
            }
        }

        if (state.unrealVersion.isEmpty()) SectionCard(tr("global-metadata.dat")) {
            Text(
                tr("Opcional. Sem ele, o metadata e procurado dentro da lib."),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    PickedRow(state.metadata, extra = if (state.metadataVersion > 0) "v${state.metadataVersion}" else "")
                }
                if (state.metadata != null) {
                    IconButton(onClick = onClearMetadata, enabled = idle) {
                        Icon(Icons.Default.Close, contentDescription = tr("Remover metadata"))
                    }
                }
            }
            OutlinedButton(onClick = onPickMetadata, enabled = idle) {
                Icon(Icons.Default.FolderOpen, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text(if (state.metadata == null) tr("Escolher metadata") else tr("Trocar metadata"))
            }
        }

        SectionCard(tr("Avancado")) {
            ToggleRow(tr("Lib dumpada da memoria"), state.dumped, onDumped)
            if (state.dumped) {
                AddressField(tr("Endereco base (ex.: 0x7a1b2c3000)"), state.dumpBase, onDumpBase)
            }
            Text(
                tr("Registrations: deixe em branco para procurar sozinho."),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            AddressField("CodeRegistration", state.codeRegistration, onCodeRegistration)
            AddressField("MetadataRegistration", state.metadataRegistration, onMetadataRegistration)
            Text(
                tr("Perfil do Standoff 2 (JSON): opcional. Se nenhum perfil servir, o layout e deduzido sozinho."),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) { PickedRow(state.profile, extra = "") }
                if (state.profile != null) {
                    IconButton(onClick = onClearProfile, enabled = idle) { Icon(Icons.Default.Close, contentDescription = tr("Remover perfil")) }
                }
            }
            OutlinedButton(onClick = onPickProfile, enabled = idle) { Text(if (state.profile == null) tr("Importar perfil") else tr("Trocar perfil")) }
        }

        Button(
            onClick = onContinue,
            enabled = idle && state.library != null,
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp)
        ) { Text(tr("Continuar")) }
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun PickedRow(file: PickedFile?, extra: String) {
    if (file == null) {
        Text(tr("nenhum arquivo"), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    Text(file.name, style = MaterialTheme.typography.titleSmall)
    Text(
        listOf(formatBytes(file.size), extra).filter { it.isNotEmpty() }.joinToString("  ·  "),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

@Composable
private fun AddressField(label: String, value: String, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
        shape = RoundedCornerShape(16.dp),
        label = { Text(label) },
        placeholder = { Text("0x...", fontFamily = FontFamily.Monospace) },
        textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, capitalization = KeyboardCapitalization.None)
    )
}
