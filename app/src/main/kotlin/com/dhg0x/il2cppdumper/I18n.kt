package com.dhg0x.il2cppdumper

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.Locale

/**
 * Idiomas da interface. O texto em portugues e a chave: [tr] devolve a traducao
 * do idioma escolhido (ou o proprio texto, se faltar). Como o idioma e estado do
 * Compose, trocar na aba Info redesenha tudo na hora, sem reiniciar o app.
 *
 * Os logs tecnicos do dump continuam em portugues.
 */
enum class Language(val label: String) { PT("Português"), EN("English"), ES("Español") }

object I18n {
    private const val PREFS = "aparencia"
    private const val KEY = "idioma"

    var language by mutableStateOf(systemDefault())
        private set

    fun load(context: Context) {
        val saved = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null)
        language = saved?.let { runCatching { Language.valueOf(it) }.getOrNull() } ?: systemDefault()
    }

    fun choose(context: Context, value: Language) {
        language = value
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, value.name).apply()
    }

    private fun systemDefault(): Language = when (Locale.getDefault().language) {
        "pt" -> Language.PT
        "es" -> Language.ES
        else -> Language.EN
    }

    fun translate(pt: String): String = when (language) {
        Language.PT -> pt
        Language.EN -> EN[pt] ?: pt
        Language.ES -> ES[pt] ?: pt
    }

    /** Etapas que o processo do dump manda em portugues ("Gerando dump.cs"...). */
    fun stage(pt: String): String {
        if (language == Language.PT || pt.isEmpty()) return pt
        translate(pt).let { if (it != pt) return it }
        val prefix = STAGE_PREFIXES.firstOrNull { pt.startsWith(it) } ?: return pt
        return translate(prefix) + pt.substring(prefix.length)
    }

    private val STAGE_PREFIXES = listOf("Gerando ", "Concluido ", "Falhou")

    // Pares (pt, en, es).
    private val TABLE: List<Triple<String, String, String>> = listOf(
        // Etapas do dump
        Triple("Preparando", "Preparing", "Preparando"),
        Triple("Preparando a biblioteca", "Preparing the library", "Preparando la biblioteca"),
        Triple("Desempacotando", "Unpacking", "Desempaquetando"),
        Triple("Lendo o ELF", "Reading the ELF", "Leyendo el ELF"),
        Triple("Lendo o metadata", "Reading the metadata", "Leyendo el metadata"),
        Triple("Localizando as registrations", "Locating the registrations", "Localizando los registrations"),
        Triple("Lendo a reflexao", "Reading reflection data", "Leyendo la reflexión"),
        Triple("Indexando", "Indexing", "Indexando"),
        Triple("Gerando ", "Generating ", "Generando "),
        Triple("Concluido ", "Done ", "Listo "),
        Triple("Concluido", "Done", "Listo"),
        Triple("Cancelado", "Cancelled", "Cancelado"),
        Triple("Cancelando...", "Cancelling...", "Cancelando..."),
        Triple("Falhou", "Failed", "Falló"),
        Triple("Sem memoria", "Out of memory", "Sin memoria"),
        Triple("Processo do dump morreu", "The dump process died", "El proceso del dump murió"),
        Triple("Reconectando ao dump em andamento", "Reconnecting to the running dump", "Reconectando al dump en curso"),
        // Navegacao e lista
        Triple("Jogos IL2CPP", "IL2CPP games", "Juegos IL2CPP"),
        Triple("Jogos", "Games", "Juegos"),
        Triple("%s encontrados no aparelho", "%s found on this device", "%s encontrados en el dispositivo"),
        Triple("Dumpar arquivos", "Dump files", "Dumpear archivos"),
        Triple("Reescanear", "Rescan", "Volver a escanear"),
        Triple("Buscar pelo nome ou pacote", "Search by name or package", "Buscar por nombre o paquete"),
        Triple("Nenhum jogo IL2CPP encontrado", "No IL2CPP games found", "No se encontraron juegos IL2CPP"),
        Triple(
            "Procura apps com libil2cpp.so e global-metadata.dat (ou metadata no libunity.so)",
            "Looks for apps with libil2cpp.so and global-metadata.dat (or metadata inside libunity.so)",
            "Busca apps con libil2cpp.so y global-metadata.dat (o metadata dentro de libunity.so)"
        ),
        Triple("falha na varredura: %s", "scan failed: %s", "falló el escaneo: %s"),
        // Detalhes do jogo
        Triple("Arquivos", "Files", "Archivos"),
        Triple("Biblioteca", "Library", "Biblioteca"),
        Triple("procurado dentro da lib", "searched inside the library", "buscado dentro de la lib"),
        Triple("Dump da memoria", "Memory dump", "Dump de memoria"),
        Triple("base 0x%s", "base 0x%s", "base 0x%s"),
        Triple("Versao", "Version", "Versión"),
        Triple("Atualizado", "Updated", "Actualizado"),
        Triple("Origem", "Source", "Origen"),
        Triple("Caminho", "Path", "Ruta"),
        Triple("Por que", "Why", "Por qué"),
        Triple("extraida no aparelho", "extracted on the device", "extraída en el dispositivo"),
        Triple(
            "O dump le as tabelas de reflexao da lib (UE 4.22 ou mais novo) e gera SDK.h com classes, " +
                "structs, enums, offsets e o endereco das funcoes nativas. Nao precisa abrir o jogo.",
            "The dump reads the library's reflection tables (UE 4.22 or newer) and writes SDK.h with classes, " +
                "structs, enums, offsets and native function addresses. The game doesn't need to be running.",
            "El dump lee las tablas de reflexión de la lib (UE 4.22 o más nuevo) y genera SDK.h con clases, " +
                "structs, enums, offsets y la dirección de las funciones nativas. No hace falta abrir el juego."
        ),
        Triple(
            "dentro do libunity.so junto com o IL2CPP (procurado na hora do dump; " +
                "o formato embaralhado do Standoff 2 e convertido)",
            "inside libunity.so together with IL2CPP (found during the dump; " +
                "Standoff 2's scrambled format is converted)",
            "dentro de libunity.so junto con IL2CPP (se busca durante el dump; " +
                "el formato mezclado de Standoff 2 se convierte)"
        ),
        Triple(
            "embutido no libunity.so (recortado na hora do dump)",
            "embedded in libunity.so (cut out during the dump)",
            "incrustado en libunity.so (se recorta durante el dump)"
        ),
        Triple("IL2CPP + metadata no libunity", "IL2CPP + metadata in libunity", "IL2CPP + metadata en libunity"),
        Triple("metadata no libunity", "metadata in libunity", "metadata en libunity"),
        Triple("Gerar", "Generate", "Generar"),
        Triple(
            "Modo pouca memoria (mais lento, para aparelhos com pouca RAM)",
            "Low-memory mode (slower, for devices with little RAM)",
            "Modo poca memoria (más lento, para dispositivos con poca RAM)"
        ),
        Triple(
            "Processo separado (sem memoria, morre so o dump)",
            "Separate process (out of memory only kills the dump)",
            "Proceso separado (sin memoria, solo muere el dump)"
        ),
        Triple("Dumpar", "Dump", "Dumpear"),
        Triple("Explorar ultimo dump", "Browse last dump", "Explorar último dump"),
        Triple("Analisar codigo", "Analyze code", "Analizar código"),
        Triple("Cancelar", "Cancel", "Cancelar"),
        Triple("Compartilhar", "Share", "Compartir"),
        Triple("Compartilhar dump", "Share dump", "Compartir dump"),
        Triple("Salvar .zip", "Save .zip", "Guardar .zip"),
        Triple("Explorar dump", "Browse dump", "Explorar dump"),
        Triple("Voltar", "Back", "Volver"),
        Triple("Compactando %s%%", "Compressing %s%%", "Comprimiendo %s%%"),
        Triple("Salvando %s%%", "Saving %s%%", "Guardando %s%%"),
        // Arquivos manuais
        Triple(
            "Para jogos que nao estao instalados, libs tiradas da memoria ou arquivos de outro aparelho.",
            "For games that aren't installed, libraries dumped from memory or files from another device.",
            "Para juegos no instalados, libs sacadas de la memoria o archivos de otro dispositivo."
        ),
        Triple(
            "libil2cpp.so, libunity.so (IL2CPP embutido, Standoff 2) ou libUE4.so (Unreal Engine)",
            "libil2cpp.so, libunity.so (embedded IL2CPP, Standoff 2) or libUE4.so (Unreal Engine)",
            "libil2cpp.so, libunity.so (IL2CPP incrustado, Standoff 2) o libUE4.so (Unreal Engine)"
        ),
        Triple("Escolher .so", "Choose .so", "Elegir .so"),
        Triple("Trocar .so", "Change .so", "Cambiar .so"),
        Triple(
            "Opcional. Sem ele, o metadata e procurado dentro da lib.",
            "Optional. Without it, the metadata is searched inside the library.",
            "Opcional. Sin él, el metadata se busca dentro de la lib."
        ),
        Triple("Escolher metadata", "Choose metadata", "Elegir metadata"),
        Triple("Trocar metadata", "Change metadata", "Cambiar metadata"),
        Triple("Remover metadata", "Remove metadata", "Quitar metadata"),
        Triple("Avancado", "Advanced", "Avanzado"),
        Triple("Lib dumpada da memoria", "Library dumped from memory", "Lib sacada de la memoria"),
        Triple("Endereco base (ex.: 0x7a1b2c3000)", "Base address (e.g. 0x7a1b2c3000)", "Dirección base (ej.: 0x7a1b2c3000)"),
        Triple(
            "Registrations: deixe em branco para procurar sozinho.",
            "Registrations: leave blank to find them automatically.",
            "Registrations: déjelos en blanco para buscarlos solo."
        ),
        Triple(
            "Perfil do Standoff 2 (JSON): opcional. Se nenhum perfil servir, o layout e deduzido sozinho.",
            "Standoff 2 profile (JSON): optional. If no profile fits, the layout is worked out automatically.",
            "Perfil de Standoff 2 (JSON): opcional. Si ningún perfil sirve, el layout se deduce solo."
        ),
        Triple("Importar perfil", "Import profile", "Importar perfil"),
        Triple("Trocar perfil", "Change profile", "Cambiar perfil"),
        Triple("Remover perfil", "Remove profile", "Quitar perfil"),
        Triple("Continuar", "Continue", "Continuar"),
        Triple("nenhum arquivo", "no file", "ningún archivo"),
        Triple("Copiando...", "Copying...", "Copiando..."),
        Triple("Copiando %s%%", "Copying %s%%", "Copiando %s%%"),
        Triple("Verificando a lib...", "Checking the library...", "Verificando la lib..."),
        Triple("%s nao e um ELF (.so)", "%s is not an ELF (.so)", "%s no es un ELF (.so)"),
        Triple(
            "%s: cabecalho sem o magic do IL2CPP (cifrado?); da para tentar mesmo assim",
            "%s: header without the IL2CPP magic (encrypted?); you can try anyway",
            "%s: cabecera sin el magic de IL2CPP (¿cifrado?); se puede intentar igual"
        ),
        Triple("perfil invalido: %s", "invalid profile: %s", "perfil inválido: %s"),
        Triple(
            "informe o endereco base em que a lib estava carregada",
            "enter the base address the library was loaded at",
            "indique la dirección base en la que estaba cargada la lib"
        ),
        Triple("informe as duas registrations ou nenhuma", "enter both registrations or neither", "indique los dos registrations o ninguno"),
        // Explorar dump
        Triple("Resultados", "Results", "Resultados"),
        Triple("Classe, campo ou metodo (min. 3 letras)", "Class, field or method (min. 3 letters)", "Clase, campo o método (mín. 3 letras)"),
        Triple("Mudancas desde o dump anterior", "Changes since the previous dump", "Cambios desde el dump anterior"),
        Triple("Indice de %s. Busque por nome.", "%s index. Search by name.", "Índice de %s. Busque por nombre."),
        Triple(
            "Ainda nao ha dump deste jogo com indice; rode o dump primeiro.",
            "There's no indexed dump of this game yet; run the dump first.",
            "Todavía no hay un dump indexado de este juego; ejecute el dump primero."
        ),
        Triple("%s resultados para \"%s\"", "%s results for \"%s\"", "%s resultados para \"%s\""),
        Triple(" (primeiros 500)", " (first 500)", " (primeros 500)"),
        Triple(" (primeiros 200)", " (first 200)", " (primeros 200)"),
        Triple("%s membros", "%s members", "%s miembros"),
        Triple("tipo", "type", "tipo"),
        Triple("campo", "field", "campo"),
        Triple("metodo", "method", "método"),
        Triple("prop", "prop", "prop"),
        Triple("valor", "value", "valor"),
        // Analise
        Triple("Analise de codigo (arm64)", "Code analysis (arm64)", "Análisis de código (arm64)"),
        Triple("Fechar", "Close", "Cerrar"),
        Triple("Metodos", "Methods", "Métodos"),
        Triple("Nome do metodo (Tipo\$\$Metodo)", "Method name (Type\$\$Method)", "Nombre del método (Tipo\$\$Método)"),
        Triple("Texto da string", "String text", "Texto de la string"),
        Triple("Buscar", "Search", "Buscar"),
        Triple("  (+%s nomes)", "  (+%s names)", "  (+%s nombres)"),
        Triple("Quem chama", "Callers", "Quién llama"),
        Triple("Exportar", "Export", "Exportar"),
        Triple("Chamado por (%s):", "Called by (%s):", "Llamado por (%s):"),
        Triple("chamada em 0x%s", "call at 0x%s", "llamada en 0x%s"),
        Triple("Preparando a analise", "Preparing the analysis", "Preparando el análisis"),
        Triple("Carregando: %s", "Loading: %s", "Cargando: %s"),
        Triple("Montando os indices de metodos", "Building the method indexes", "Armando los índices de métodos"),
        Triple("Buscando metodos", "Searching methods", "Buscando métodos"),
        Triple("%s metodos para \"%s\"", "%s methods for \"%s\"", "%s métodos para \"%s\""),
        Triple(
            "Indexando referencias a dados (so na primeira vez, pode demorar)",
            "Indexing data references (first time only, may take a while)",
            "Indexando referencias a datos (solo la primera vez, puede tardar)"
        ),
        Triple("Indexando dados: %s de %s metodos", "Indexing data: %s of %s methods", "Indexando datos: %s de %s métodos"),
        Triple("%s usos de strings com \"%s\"", "%s string uses with \"%s\"", "%s usos de strings con \"%s\""),
        Triple("Desmontando", "Disassembling", "Desensamblando"),
        Triple("Indexando chamadas (so na primeira vez)", "Indexing calls (first time only)", "Indexando llamadas (solo la primera vez)"),
        Triple("Indexando chamadas: %s de %s metodos", "Indexing calls: %s of %s methods", "Indexando llamadas: %s de %s métodos"),
        Triple("%s chamadas", "%s calls", "%s llamadas"),
        Triple("Exportando", "Exporting", "Exportando"),
        Triple("salvo em %s", "saved to %s", "guardado en %s"),
        // Assets
        Triple("Assets Unity", "Unity assets", "Assets de Unity"),
        Triple("Exportar estas classes:", "Export these classes:", "Exportar estas clases:"),
        Triple("  - so no inventario", "  - inventory only", "  - solo en el inventario"),
        Triple("Listando os assets", "Listing the assets", "Listando los assets"),
        Triple("%s objetos em %s arquivos", "%s objects in %s files", "%s objetos en %s archivos"),
        Triple("Sem memoria para listar os assets", "Out of memory while listing the assets", "Sin memoria para listar los assets"),
        Triple("Concluido: %s arquivos", "Done: %s files", "Listo: %s archivos"),
        Triple("Sem memoria durante a exportacao", "Out of memory during the export", "Sin memoria durante la exportación"),
        // Info
        Triple("Aparencia", "Appearance", "Apariencia"),
        Triple("Tema", "Theme", "Tema"),
        Triple("Sistema", "System", "Sistema"),
        Triple("Claro", "Light", "Claro"),
        Triple("Escuro", "Dark", "Oscuro"),
        Triple("Cor de destaque", "Accent color", "Color de acento"),
        Triple("Violeta", "Violet", "Violeta"),
        Triple("Azul", "Blue", "Azul"),
        Triple("Verde", "Green", "Verde"),
        Triple("Vermelho", "Red", "Rojo"),
        Triple("Amarelo", "Yellow", "Amarillo"),
        Triple("Laranja", "Orange", "Naranja"),
        Triple("Idioma", "Language", "Idioma"),
        Triple("Atualizado desde o ultimo dump", "Updated since the last dump", "Actualizado desde el último dump"),
        Triple(
            "A versao mudou desde o ultimo dump: as offsets podem ter mudado. Dumpe de novo para ver o que mudou (diff).",
            "The version changed since the last dump: offsets may have moved. Dump again to see what changed (diff).",
            "La versión cambió desde el último dump: los offsets pueden haber cambiado. Dumpee de nuevo para ver qué cambió (diff)."
        ),
        Triple("Desenvolvedor", "Developer", "Desarrollador"),
        Triple("Autor", "Author", "Autor"),
        Triple("Atualizacoes", "Updates", "Actualizaciones"),
        Triple("Repositorio", "Repository", "Repositorio"),
        Triple("Versao instalada", "Installed version", "Versión instalada"),
        Triple("Verificar agora", "Check now", "Buscar ahora"),
        Triple("Atualizar para %s", "Update to %s", "Actualizar a %s"),
        Triple("Procurando atualizacao...", "Checking for updates...", "Buscando actualización..."),
        Triple("Versao %s disponivel", "Version %s available", "Versión %s disponible"),
        Triple("Nao deu para consultar as releases: %s", "Couldn't check the releases: %s", "No se pudo consultar las releases: %s"),
        Triple("Voce ja esta na versao mais nova", "You're on the latest version", "Ya tiene la versión más nueva"),
        Triple("Baixando...", "Downloading...", "Descargando..."),
        Triple("Baixando %s%%", "Downloading %s%%", "Descargando %s%%"),
        Triple("Abrindo o instalador", "Opening the installer", "Abriendo el instalador"),
        Triple("Nao deu para abrir o instalador: %s", "Couldn't open the installer: %s", "No se pudo abrir el instalador: %s"),
        Triple("Falha no download: %s", "Download failed: %s", "Falló la descarga: %s")
    )

    private val EN: Map<String, String> = TABLE.associate { it.first to it.second }
    private val ES: Map<String, String> = TABLE.associate { it.first to it.third }
}

/** Texto da interface no idioma escolhido; [args] preenchem os %s. */
fun tr(pt: String, vararg args: Any?): String {
    val text = I18n.translate(pt)
    return if (args.isEmpty()) text else runCatching { String.format(text, *args) }.getOrDefault(text)
}

fun trStage(pt: String): String = I18n.stage(pt)
