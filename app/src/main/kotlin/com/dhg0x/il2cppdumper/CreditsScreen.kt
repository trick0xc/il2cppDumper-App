package com.dhg0x.il2cppdumper

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Aba Info: aparencia (modo e cor de destaque) e creditos. */
@Composable
fun CreditsScreen(appearance: AppearanceSettings, update: UpdateState, onCheckUpdate: () -> Unit, onInstallUpdate: () -> Unit) {
    val dark = isDarkTheme(appearance.mode)
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Column(modifier = Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Spacer(Modifier.height(12.dp))
            Box(
                modifier = Modifier
                    .size(64.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .background(MaterialTheme.colorScheme.primary),
                contentAlignment = Alignment.Center
            ) {
                Text("il2", color = MaterialTheme.colorScheme.onPrimary, fontWeight = FontWeight.Bold, fontSize = 22.sp)
            }
            Spacer(Modifier.height(10.dp))
            Text("il2cppdumper", style = MaterialTheme.typography.titleLarge)
            Text(
                "v${BuildConfig.VERSION_NAME}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        SectionCard(tr("Aparencia")) {
            Text(tr("Tema"), style = MaterialTheme.typography.bodyMedium)
            Segmented(
                options = ThemeMode.entries.map { tr(it.label) },
                selected = ThemeMode.entries.indexOf(appearance.mode),
                onSelect = { appearance.choose(ThemeMode.entries[it]) }
            )

            Spacer(Modifier.height(4.dp))
            Text(tr("Cor de destaque"), style = MaterialTheme.typography.bodyMedium)
            AccentPicker(selected = appearance.accent, dark = dark, onPick = appearance::choose)
        }

        SectionCard(tr("Atualizacoes")) {
            InfoRow(tr("Versao instalada"), BuildConfig.VERSION_NAME)
            if (update.status.isNotEmpty()) {
                Text(update.status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (update.checking || update.downloading) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onCheckUpdate, enabled = !update.checking && !update.downloading) { Text(tr("Verificar agora")) }
                if (update.available != null) {
                    Button(onClick = onInstallUpdate, enabled = !update.downloading) { Text(tr("Atualizar para %s", update.available.version)) }
                }
            }
        }

        SectionCard(tr("Idioma")) {
            val context = LocalContext.current
            Segmented(
                options = Language.entries.map { it.label },
                selected = Language.entries.indexOf(I18n.language),
                onSelect = { I18n.choose(context, Language.entries[it]) }
            )
        }

        SectionCard(tr("Desenvolvedor")) {
            InfoRow(tr("Autor"), "dhg0x")
            LinkRow("GitHub", "github.com/dhg0x", "https://github.com/dhg0x")
            LinkRow(tr("Repositorio"), "github.com/dhg0x/il2cppDumper-App", "https://github.com/dhg0x/il2cppDumper-App")
        }

        Spacer(Modifier.height(8.dp))
    }
}

/** Botoes lado a lado, um selecionado (tema, idioma). */
@Composable
private fun Segmented(options: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(50))
            .background(MaterialTheme.colorScheme.background)
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        for ((index, label) in options.withIndex()) {
            val isSelected = index == selected
            Surface(
                onClick = { onSelect(index) },
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(50),
                color = if (isSelected) MaterialTheme.colorScheme.primary else Color.Transparent
            ) {
                Text(
                    label,
                    modifier = Modifier.padding(vertical = 10.dp),
                    textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.labelLarge,
                    color = if (isSelected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AccentPicker(selected: Accent, dark: Boolean, onPick: (Accent) -> Unit) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        for (accent in Accent.entries) {
            val color = if (dark) accent.dark else accent.light
            val isSelected = accent == selected
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .width(56.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .clickable { onPick(accent) }
                    .padding(vertical = 4.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(color)
                        .then(
                            if (isSelected) Modifier.border(BorderStroke(3.dp, MaterialTheme.colorScheme.onSurface), CircleShape)
                            else Modifier
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    if (isSelected) Icon(Icons.Default.Check, contentDescription = null, tint = Color.White)
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    tr(accent.label),
                    style = MaterialTheme.typography.labelSmall,
                    color = if (isSelected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun LinkRow(label: String, text: String, url: String) {
    val uri = LocalUriHandler.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .clickable { runCatching { uri.openUri(url) } },
        verticalAlignment = Alignment.Top
    ) {
        Text(
            label,
            modifier = Modifier.width(120.dp),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
    }
}
