package com.dhg0x.il2cppdumper

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.content.Intent
import android.os.Bundle
import androidx.core.content.FileProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.SaveAlt
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SearchOff
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Switch
import androidx.compose.ui.semantics.Role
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
        I18n.load(applicationContext)
        val appearance = AppearanceSettings(applicationContext)
        setContent {
            val dark = isDarkTheme(appearance.mode)
            // Barras do sistema transparentes, com icones claros ou escuros conforme o tema.
            DisposableEffect(dark) {
                val transparent = android.graphics.Color.TRANSPARENT
                enableEdgeToEdge(
                    statusBarStyle = if (dark) SystemBarStyle.dark(transparent) else SystemBarStyle.light(transparent, transparent),
                    navigationBarStyle = if (dark) SystemBarStyle.dark(transparent) else SystemBarStyle.light(transparent, transparent)
                )
                onDispose { }
            }
            DumperTheme(appearance.accent, appearance.mode) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    DumperScreen(appearance = appearance)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DumperScreen(appearance: AppearanceSettings, model: DumperViewModel = viewModel()) {
    val state by model.state.collectAsStateWithLifecycle()
    val analysis by model.analysis.collectAsStateWithLifecycle()
    val assets by model.assets.collectAsStateWithLifecycle()
    val manual by model.manual.collectAsStateWithLifecycle()
    val viewer by model.viewer.collectAsStateWithLifecycle()
    val update by model.update.collectAsStateWithLifecycle()
    val pickLibrary = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(model::importLibrary)
    }
    val pickMetadata = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(model::importMetadata)
    }
    val pickProfile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(model::importProfile)
    }

    LaunchedEffect(Unit) { model.scanIfNeeded() }

    val saveZip = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        uri?.let(model::saveOutputTo)
    }
    // Zip pronto: abre o compartilhamento do Android.
    val context = LocalContext.current
    LaunchedEffect(state.shareReady) {
        val path = state.shareReady
        if (path.isEmpty()) return@LaunchedEffect
        model.shareHandled()
        runCatching {
            val uri = FileProvider.getUriForFile(context, context.packageName + ".files", java.io.File(path))
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "application/zip"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(Intent.createChooser(send, tr("Compartilhar dump")))
        }
    }

    var tab by rememberSaveable { mutableIntStateOf(0) }

    Scaffold(
        topBar = { TopAppBar(title = { Text("il2cppdumper", fontWeight = FontWeight.Bold) }) },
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
                    label = { Text("Info") }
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
                CreditsScreen(appearance, update, onCheckUpdate = { model.checkUpdate(manual = true) }, onInstallUpdate = model::installUpdate)
                return@Column
            }
            val release = update.available
            if (release != null && state.selected == null && !manual.open && !viewer.open) {
                SectionCard(tr("Versao %s disponivel", release.version)) {
                    if (update.status.isNotEmpty()) Text(update.status, style = MaterialTheme.typography.bodySmall)
                    Button(onClick = model::installUpdate, enabled = !update.downloading) { Text(tr("Atualizar para %s", release.version)) }
                }
                Spacer(Modifier.height(12.dp))
            }
            when {
                state.scanning -> Centered { CircularProgressIndicator() }
                viewer.open -> ViewerScreen(
                    state = viewer,
                    onSearch = model::searchIndex,
                    onOpenType = model::openViewerType,
                    onBackToResults = model::viewerBack,
                    onOpenDiff = model::openViewerDiff,
                    onClose = model::closeViewer
                )
                manual.open -> ManualScreen(
                    state = manual,
                    onPickLibrary = { pickLibrary.launch(arrayOf("*/*")) },
                    onPickMetadata = { pickMetadata.launch(arrayOf("*/*")) },
                    onClearMetadata = model::clearManualMetadata,
                    onDumped = model::setManualDumped,
                    onDumpBase = model::setManualDumpBase,
                    onCodeRegistration = model::setManualCodeRegistration,
                    onMetadataRegistration = model::setManualMetadataRegistration,
                    onPickProfile = { pickProfile.launch(arrayOf("application/json", "text/*", "*/*")) },
                    onClearProfile = model::clearProfile,
                    onContinue = model::confirmManual,
                    onClose = model::closeManual
                )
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
                        onAnalyze = model::openAnalysis, onAssets = model::openAssets,
                        onShare = model::shareOutput,
                        onExplore = model::openViewer,
                        onSave = { saveZip.launch(model.suggestedZipName()) }
                    )
                state.selected != null -> TargetPanel(
                    state = state,
                    onBack = model::clearSelection,
                    onRun = model::run,
                    onOutputs = model::setOutputs,
                    onSeparate = model::setSeparateProcess,
                    onAnalyze = model::openAnalysis,
                    onAssets = model::openAssets,
                    onExplore = model::openViewer
                )
                else -> TargetList(state, onPick = model::select, onRescan = model::scan, onManual = model::openManual)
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

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun TargetList(
    state: DumperState,
    onPick: (Il2CppTarget) -> Unit,
    onRescan: () -> Unit,
    onManual: () -> Unit
) {
    var query by rememberSaveable { mutableStateOf("") }
    val shown = remember(state.targets, query) {
        val q = query.trim().lowercase()
        if (q.isEmpty()) state.targets
        else state.targets.filter { q in it.label.lowercase() || q in it.packageName.lowercase() }
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(tr("Jogos IL2CPP"), style = MaterialTheme.typography.titleLarge)
            Text(
                tr("%s encontrados no aparelho", state.targets.size),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        FilledTonalIconButton(onClick = onManual) {
            Icon(Icons.Default.FolderOpen, contentDescription = tr("Dumpar arquivos"))
        }
        Spacer(Modifier.width(8.dp))
        FilledTonalIconButton(onClick = onRescan) {
            Icon(Icons.Default.Refresh, contentDescription = tr("Reescanear"))
        }
    }
    if (state.scanError.isNotEmpty()) {
        Text(state.scanError, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
    }
    Spacer(Modifier.height(12.dp))
    if (state.targets.size > 3) {
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            shape = RoundedCornerShape(50),
            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
            placeholder = { Text(tr("Buscar pelo nome ou pacote")) }
        )
        Spacer(Modifier.height(12.dp))
    }
    if (state.targets.isEmpty()) {
        Centered {
            Icon(
                Icons.Default.SearchOff, contentDescription = null,
                modifier = Modifier.size(48.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(8.dp))
            Text(tr("Nenhum jogo IL2CPP encontrado"), style = MaterialTheme.typography.titleSmall)
            Text(
                tr("Procura apps com libil2cpp.so e global-metadata.dat (ou metadata no libunity.so)"),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(12.dp))
            Button(onClick = onManual) { Text(tr("Dumpar arquivos")) }
        }
        return
    }
    LazyColumn(
        state = rememberLazyListState(),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        items(shown, key = { it.packageName }) { target ->
            Card(
                onClick = { onPick(target) },
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        AppIcon(target.packageName, 52.dp)
                        Spacer(Modifier.width(14.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(target.label, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                target.packageName,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1, overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                "v${target.versionName.ifEmpty { "?" }}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Icon(
                            Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(Modifier.height(12.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (target.packageName in state.updated) InfoChip(tr("Atualizado desde o ultimo dump"), accent = true)
                        target.summaryChips().forEach { (text, accent) -> InfoChip(text, accent) }
                    }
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
    onAssets: () -> Unit,
    onExplore: () -> Unit
) {
    val target = state.selected ?: return
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        TextButton(onClick = onBack, contentPadding = PaddingValues(0.dp)) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null)
            Spacer(Modifier.width(6.dp))
            Text(tr("Jogos"))
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            AppIcon(target.packageName, 72.dp)
            Spacer(Modifier.width(16.dp))
            Column {
                Text(target.label, style = MaterialTheme.typography.titleLarge)
                Text(target.packageName, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(6.dp))
                InfoChip(target.abi, accent = true)
            }
        }

        if (target.manual) {
            SectionCard(tr("Arquivos")) {
                InfoRow(tr("Biblioteca"), "${target.libraryName}  ${formatBytes(target.librarySize)}")
                InfoRow(tr("ABI"), target.abi.ifEmpty { "?" })
                InfoRow("Metadata", if (target.il2cppMerged) tr("procurado dentro da lib") else
                    (if (target.metadataVersion > 0) "v${target.metadataVersion}  " else "") + formatBytes(target.metadataBytes))
                if (target.dumpBase != 0L) InfoRow(tr("Dump da memoria"), tr("base 0x%s", target.dumpBase.toString(16)))
                if (target.codeRegistration != 0L) {
                    InfoRow("CodeRegistration", "0x${target.codeRegistration.toString(16)}")
                    InfoRow("MetadataRegistration", "0x${target.metadataRegistration.toString(16)}")
                }
            }
        } else SectionCard(tr("App")) {
            InfoRow(tr("Versao"), target.versionName.ifEmpty { "?" } +
                if (target.versionCode > 0) "  (${target.versionCode})" else "")
            if (target.targetSdk > 0) InfoRow("Target SDK", target.targetSdk.toString())
            InfoRow(tr("Atualizado"), formatDate(target.lastUpdate))
            InfoRow("APKs", "${target.apks.size} (${formatBytes(target.apkBytes)})")
            target.apks.forEachIndexed { index, apk ->
                InfoRow(if (index == 0) "base" else "split $index", apk, mono = true)
            }
        }

        if (target.isUnreal) SectionCard("Unreal Engine") {
            InfoRow(tr("Biblioteca"), "${target.libraryName}  ${formatBytes(target.librarySize)}")
            InfoRow(tr("Origem"), target.librarySource.ifEmpty { tr("extraida no aparelho") }, mono = target.librarySource.isNotEmpty())
            InfoRow(tr("Caminho"), target.libraryPath, mono = true)
            Text(
                tr("O dump le as tabelas de reflexao da lib (UE 4.22 ou mais novo) e gera SDK.h com classes, " +
                    "structs, enums, offsets e o endereco das funcoes nativas. Nao precisa abrir o jogo."),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else if (!target.manual) SectionCard(tr("IL2CPP")) {
            InfoRow(tr("Biblioteca"), "${target.libraryName}  ${formatBytes(target.librarySize)}")
            InfoRow(tr("Por que"), target.libraryReason)
            InfoRow(tr("Origem"), target.librarySource.ifEmpty { tr("extraida no aparelho") }, mono = target.librarySource.isNotEmpty())
            InfoRow(tr("Caminho"), target.libraryPath, mono = true)
            if (target.il2cppMerged) {
                InfoRow("Metadata", tr("dentro do libunity.so junto com o IL2CPP (procurado na hora do dump; " +
                    "o formato embaralhado do Standoff 2 e convertido)"))
            } else if (target.metadataEmbedded) {
                InfoRow("Metadata", tr("embutido no libunity.so (recortado na hora do dump)"))
                InfoRow(tr("Origem"), target.metadataSource +
                    if (target.metadataEntry.isNotEmpty()) " -> ${target.metadataEntry}" else "", mono = true)
            } else {
                InfoRow("Metadata", (if (target.metadataVersion > 0) "v${target.metadataVersion}  " else "") +
                    formatBytes(target.metadataBytes))
                InfoRow(tr("Origem"), "${target.metadataSource} -> ${target.metadataEntry}", mono = true)
            }
        }

        if (target.isUnreal) SectionCard(tr("Gerar")) {
            Text("SDK.h", style = MaterialTheme.typography.bodyMedium)
            Toggle(tr("Processo separado (sem memoria, morre so o dump)"), state.separateProcess, onSeparate)
        } else SectionCard(tr("Gerar")) {
            val outputs = state.outputs
            Toggle(tr("dump.cs"), outputs.dumpCs) { onOutputs(outputs.copy(dumpCs = it)) }
            Toggle(tr("script.json + stringliteral.json"), outputs.script) { onOutputs(outputs.copy(script = it)) }
            Toggle(tr("il2cpp.h"), outputs.header) { onOutputs(outputs.copy(header = it)) }
            Toggle("DummyDll", outputs.dummyDll) { onOutputs(outputs.copy(dummyDll = it)) }
            Toggle(tr("Modo pouca memoria (mais lento, para aparelhos com pouca RAM)"), outputs.lowMemory) {
                onOutputs(outputs.copy(lowMemory = it))
            }
            Toggle(tr("Processo separado (sem memoria, morre so o dump)"), state.separateProcess, onSeparate)
        }

        if (target.packageName in state.updated) {
            Text(
                tr("A versao mudou desde o ultimo dump: as offsets podem ter mudado. Dumpe de novo para ver o que mudou (diff)."),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary
            )
        }
        Button(onClick = onRun, modifier = Modifier
            .fillMaxWidth()
            .height(52.dp)) {
            Icon(Icons.Default.PlayArrow, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text(tr("Dumpar"))
        }
        OutlinedButton(onClick = onExplore, modifier = Modifier.fillMaxWidth()) {
            Icon(Icons.Default.Search, contentDescription = null)
            Spacer(Modifier.width(6.dp))
            Text(tr("Explorar ultimo dump"))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (!target.isUnreal) OutlinedButton(onClick = onAnalyze, modifier = Modifier.weight(1f)) { Text(tr("Analisar codigo")) }
            if (!target.manual && !target.isUnreal) OutlinedButton(onClick = onAssets, modifier = Modifier.weight(1f)) { Text(tr("Assets")) }
        }
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun Toggle(label: String, checked: Boolean, onChange: (Boolean) -> Unit) = ToggleRow(label, checked, onChange)

@Composable
private fun RunPanel(
    state: DumperState,
    onCancel: () -> Unit,
    onBack: () -> Unit,
    onAnalyze: () -> Unit,
    onAssets: () -> Unit,
    onShare: () -> Unit,
    onSave: () -> Unit,
    onExplore: () -> Unit
) {
    Column(modifier = Modifier.fillMaxSize()) {
        Text(trStage(state.stage), style = MaterialTheme.typography.titleMedium)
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
                Text(if (state.cancelling) tr("Cancelando...") else tr("Cancelar"))
            }
        } else {
            if (state.exporting.isNotEmpty()) {
                Text(state.exporting, style = MaterialTheme.typography.bodySmall)
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(8.dp))
            }
            if (state.succeeded) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Button(onClick = onShare, enabled = state.exporting.isEmpty(), modifier = Modifier.weight(1f)) {
                        Icon(Icons.Default.Share, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text(tr("Compartilhar"))
                    }
                    OutlinedButton(onClick = onSave, enabled = state.exporting.isEmpty(), modifier = Modifier.weight(1f)) {
                        Icon(Icons.Default.SaveAlt, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text(tr("Salvar .zip"))
                    }
                }
                Spacer(Modifier.height(8.dp))
                OutlinedButton(onClick = onExplore, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Default.Search, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text(tr("Explorar dump"))
                }
                Spacer(Modifier.height(8.dp))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(onClick = onBack) { Text(tr("Voltar")) }
                if (state.succeeded && state.selected?.isUnreal != true) Button(onClick = onAnalyze) { Text(tr("Analisar codigo")) }
                if (state.succeeded && state.selected?.manual != true && state.selected?.isUnreal != true) OutlinedButton(onClick = onAssets) { Text(tr("Assets")) }
            }
        }
    }
}
