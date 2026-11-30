package com.dhg0x.il2cppdumper

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // A notificacao do dump em segundo plano (Android 13+ pede permissao).
        if (savedInstanceState == null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            registerForActivityResult(ActivityResultContracts.RequestPermission()) {}
                .launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        setContent {
            DumperTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    DumperScreen()
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DumperScreen(model: DumperViewModel = viewModel()) {
    val state by model.state.collectAsStateWithLifecycle()
    val analysis by model.analysis.collectAsStateWithLifecycle()
    val assets by model.assets.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) { model.scanIfNeeded() }

    var tab by rememberSaveable { mutableIntStateOf(0) }

    Scaffold(
        topBar = { TopAppBar(title = { Text("Il2CppDumper") }) },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = tab == 0,
                    onClick = { tab = 0 },
                    icon = { Icon(Icons.Default.Build, contentDescription = null) },
                    label = { Text("Dumper") }
                )
                NavigationBarItem(
                    selected = tab == 1,
                    onClick = { tab = 1 },
                    icon = { Icon(Icons.Default.Info, contentDescription = null) },
                    label = { Text("Creditos") }
                )
            }
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp)
        ) {
            if (tab == 1) {
                CreditsScreen()
                return@Column
            }
            when {
                state.scanning -> Centered { CircularProgressIndicator() }
                assets.open -> AssetsScreen(
                    state = assets,
                    onToggle = model::toggleAssetClass,
                    onExport = model::exportAssets,
                    onCancel = model::cancelAssets,
                    onClose = model::closeAssets
                )
                analysis.open -> AnalysisScreen(
                    state = analysis,
                    onSearchMethods = model::searchMethods,
                    onSearchStrings = model::searchStrings,
                    onOpenMethod = model::showMethod,
                    onOpenAddress = model::showAddress,
                    onCallers = model::showCallers,
                    onExport = model::exportListing,
                    onCloseListing = model::closeListing,
                    onClose = model::closeAnalysis
                )
                state.running || state.log.isNotEmpty() ->
                    RunPanel(
                        state, onCancel = model::cancel, onBack = model::reset,
                        onAnalyze = model::openAnalysis, onAssets = model::openAssets
                    )
                state.selected != null -> TargetPanel(
                    state = state,
                    onBack = model::clearSelection,
                    onRun = model::run,
                    onOutputs = model::setOutputs,
                    onSeparate = model::setSeparateProcess,
                    onAnalyze = model::openAnalysis,
                    onAssets = model::openAssets
                )
                else -> TargetList(state, onPick = model::select, onRescan = model::scan)
            }
        }
    }
}

@Composable
private fun Centered(content: @Composable () -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) { content() }
}

@Composable
private fun TargetList(state: DumperState, onPick: (Il2CppTarget) -> Unit, onRescan: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text("${state.targets.size} apps IL2CPP", style = MaterialTheme.typography.titleMedium)
        OutlinedButton(onClick = onRescan) { Text("Reescanear") }
    }
    if (state.scanError.isNotEmpty()) {
        Text(state.scanError, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
    }
    Spacer(Modifier.height(12.dp))
    if (state.targets.isEmpty()) {
        Centered { Text("Nenhum app com libil2cpp.so encontrado") }
        return
    }
    LazyColumn(
        state = rememberLazyListState(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        items(state.targets, key = { it.packageName }) { target ->
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier
                    .fillMaxWidth()
                    .padding(12.dp)) {
                    Text(target.label, style = MaterialTheme.typography.titleSmall)
                    Text(target.packageName, style = MaterialTheme.typography.bodySmall)
                    Text(
                        "${target.abi}  ${target.versionName}",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Spacer(Modifier.height(8.dp))
                    Button(onClick = { onPick(target) }) { Text("Selecionar") }
                }
            }
        }
    }
}

@Composable
private fun TargetPanel(
    state: DumperState,
    onBack: () -> Unit,
    onRun: () -> Unit,
    onOutputs: (DumpOutputs) -> Unit,
    onSeparate: (Boolean) -> Unit,
    onAnalyze: () -> Unit,
    onAssets: () -> Unit
) {
    val target = state.selected ?: return
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(target.label, style = MaterialTheme.typography.titleMedium)
        Text(target.packageName, style = MaterialTheme.typography.bodySmall)
        Spacer(Modifier.height(12.dp))
        Field("ABI", target.abi)
        Field("Versao", target.versionName)
        Field("Biblioteca", target.libraryPath)
        Field("Escolhida porque", target.libraryReason)
        Field("APK da lib", target.librarySource.ifEmpty { "extraida" })
        if (target.metadataEmbedded) {
            Field("Metadata", "embutido no libunity.so: ${target.metadataSource}" +
                if (target.metadataEntry.isNotEmpty()) " -> ${target.metadataEntry}" else "")
        } else {
            Field("APK do metadata", target.metadataSource)
        }
        Spacer(Modifier.height(12.dp))
        val outputs = state.outputs
        Text("Gerar", style = MaterialTheme.typography.labelMedium)
        Toggle("dump.cs", outputs.dumpCs) { onOutputs(outputs.copy(dumpCs = it)) }
        Toggle("script.json + stringliteral.json", outputs.script) { onOutputs(outputs.copy(script = it)) }
        Toggle("il2cpp.h", outputs.header) { onOutputs(outputs.copy(header = it)) }
        Toggle("DummyDll", outputs.dummyDll) { onOutputs(outputs.copy(dummyDll = it)) }
        Toggle("Dumpar em processo separado (sem memoria, morre so o dump)", state.separateProcess, onSeparate)
        Spacer(Modifier.height(20.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(onClick = onRun) { Text("Dumpar") }
            OutlinedButton(onClick = onBack) { Text("Voltar") }
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(onClick = onAnalyze) { Text("Analisar codigo") }
            OutlinedButton(onClick = onAssets) { Text("Assets") }
        }
    }
}

@Composable
private fun Toggle(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked = checked, onCheckedChange = onChange)
        Text(label, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun Field(label: String, value: String) {
    Column(modifier = Modifier.padding(vertical = 4.dp)) {
        Text(label, style = MaterialTheme.typography.labelSmall)
        Text(
            value,
            style = MaterialTheme.typography.bodySmall,
            fontFamily = FontFamily.Monospace
        )
    }
}

@Composable
private fun RunPanel(
    state: DumperState,
    onCancel: () -> Unit,
    onBack: () -> Unit,
    onAnalyze: () -> Unit,
    onAssets: () -> Unit
) {
    Column(modifier = Modifier.fillMaxSize()) {
        Text(state.stage, style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(8.dp))
        if (state.running) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(16.dp))
        val listState = rememberLazyListState()
        // Acompanha a ultima linha enquanto o dump roda.
        LaunchedEffect(state.log.size) {
            if (state.log.isNotEmpty()) listState.scrollToItem(state.log.size - 1)
        }
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
        ) {
            items(state.log) { line ->
                Text(
                    line,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Normal
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        if (state.running) {
            OutlinedButton(onClick = onCancel, enabled = !state.cancelling) {
                Text(if (state.cancelling) "Cancelando..." else "Cancelar")
            }
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(onClick = onBack) { Text("Voltar") }
                if (state.succeeded) Button(onClick = onAnalyze) { Text("Analisar codigo") }
                if (state.succeeded) OutlinedButton(onClick = onAssets) { Text("Assets") }
            }
        }
    }
}
