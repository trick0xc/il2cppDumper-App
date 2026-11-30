package com.dhg0x.il2cpp.unreal

/**
 * A reflexao de uma lib Unreal Engine 4.22+, lida das tabelas estaticas que o
 * UnrealHeaderTool gera (UE4CodeGen_Private::FClassParams, FStructParams,
 * FEnumParams, FFunctionParams e os FPropertyParams de cada membro), sem
 * rodar o jogo. Os nomes de classe e os tamanhos vem dos argumentos de
 * GetPrivateStaticClassBody; os enderecos das funcoes nativas, das tabelas
 * FNameNativePtrPair.
 *
 * Layouts do 4.22 (arm64), conferidos no libUE4.so de um jogo real.
 */
class UnrealReflection private constructor(val image: UnrealImage) {

    enum class Kind { CLASS, STRUCT, ENUM }

    class Property(
        val name: String,
        val typeName: String,
        val offset: Int,
        val size: Int,
        val arrayDim: Int,
        val flags: Long,
        /** Para bool em bitfield: a mascara do bit (0 = bool inteiro). */
        val bitMask: Int = 0,
        /** Enum com tipo base explicito (o UHT poe um "UnderlyingType" junto). */
        val isEnumWithUnderlying: Boolean = false
    )

    class Function(
        val name: String,
        val flags: Int,
        val parameters: List<Property>,
        val returnType: String?,
        /** Endereco do thunk exec da funcao nativa, ou 0. */
        val nativeAddress: Long
    )

    class Type(
        val kind: Kind,
        val packageName: String,
        /** Com prefixo (UObject, AActor, FVector, EMovementMode). */
        val name: String,
        val superName: String?,
        val size: Int,
        val properties: List<Property>,
        val functions: List<Function>,
        val enumerators: List<Pair<String, Long>> = emptyList(),
        val flags: Long = 0L
    )

    val types = ArrayList<Type>()
    val notes = ArrayList<String>()

    // Cache: funcao Z_Construct/StaticClass -> nome do tipo que ela devolve.
    private val nameByConstructor = HashMap<Long, String?>()
    private val packageByOuter = HashMap<Long, String?>()

    private fun isPointer(va: Long) = image.isData(va) || image.isRodata(va) || image.isCode(va)
    private fun isPtrOrNull(va: Long) = va == 0L || isPointer(va)

    // ---- Achar as tabelas ----

    private fun scanTables(checkCancelled: () -> Unit) {
        var classes = 0
        var structs = 0
        var enums = 0
        val seenStructs = HashSet<Long>()
        for (range in image.dataRanges) {
            var p = (range.first + 7) and 7L.inv()
            var tick = 0
            while (p + 0x50 <= range.last) {
                if (++tick and 0xFFFF == 0) checkCancelled()
                val first = image.q(p)
                if (image.isCode(first)) {
                    readClassParams(p)?.let { types += it; classes++ }
                        ?: readStructParams(p)?.let { if (seenStructs.add(p)) { types += it; structs++ } }
                        ?: readEnumParams(p)?.let { types += it; enums++ }
                }
                p += 8
            }
        }
        notes += "$classes classes, $structs structs, $enums enums"
    }

    // FClassParams: ClassNoRegisterFunc, ClassConfigNameUTF8, CppClassInfo,
    // DependencySingletonFuncArray, FunctionLinkArray, PropertyArray,
    // ImplementedInterfaceArray, NumDependencySingletons, NumFunctions,
    // NumProperties, NumImplementedInterfaces, ClassFlags.
    private fun readClassParams(p: Long): Type? {
        val config = image.q(p + 0x08)
        if (config != 0L && !image.isRodata(config)) return null
        val cppInfo = image.q(p + 0x10)
        if (!isPointer(cppInfo)) return null
        val deps = image.q(p + 0x18)
        val funcs = image.q(p + 0x20)
        val props = image.q(p + 0x28)
        val ifaces = image.q(p + 0x30)
        if (!isPtrOrNull(deps) || !isPtrOrNull(funcs) || !isPtrOrNull(props) || !isPtrOrNull(ifaces)) return null
        val numDeps = image.d(p + 0x38)
        val numFuncs = image.d(p + 0x3C)
        val numProps = image.d(p + 0x40)
        val numIfaces = image.d(p + 0x44)
        if (numDeps !in 0..256 || numFuncs !in 0..4096 || numProps !in 0..8192 || numIfaces !in 0..256) return null
        if ((numFuncs > 0) != (funcs != 0L) || (numProps > 0) != (props != 0L) || (numDeps > 0) != (deps != 0L)) return null
        if (numFuncs > 0 && (!image.isCode(image.q(funcs)) || !image.isIdentifier(image.cstr(image.q(funcs + 8))))) return null
        if (numProps > 0 && !image.isIdentifier(image.cstr(image.q(image.q(props))))) return null

        val info = staticClassInfo(image.q(p)) ?: return null
        val properties = readProperties(props, numProps)
        val natives = info.nativesFunction.takeIf { it != 0L }?.let { readNatives(it) } ?: emptyMap()
        val functions = ArrayList<Function>(numFuncs)
        for (i in 0 until numFuncs) {
            val create = image.q(funcs + 16L * i)
            val name = image.cstr(image.q(funcs + 16L * i + 8)) ?: continue
            val params = image.runToCall(create)?.x(1) ?: 0L
            functions += readFunction(params, name, natives[name] ?: 0L)
        }
        return Type(
            Kind.CLASS, info.packageName, info.name, info.superName, info.size,
            properties, functions, flags = image.d(p + 0x48).toLong() and 0xFFFFFFFFL
        )
    }

    private class StaticClassInfo(
        val packageName: String,
        val name: String,
        val size: Int,
        val superName: String?,
        val nativesFunction: Long
    )

    /**
     * Le GetPrivateStaticClassBody(Package, Name+1, ReturnClass, RegisterNatives,
     * Size, ClassFlags, CastFlags, Config, Ctor, VTableHelper, AddRefs, SuperFn, WithinFn).
     */
    private fun staticClassInfo(function: Long, depth: Int = 0): StaticClassInfo? {
        val call = image.runToCall(function) ?: return null
        val packageName = image.wstr(call.x(0)) ?: return null
        if (!packageName.startsWith("/")) return null
        // O nome passado pula o prefixo (U/A); o caractere antes e o prefixo.
        val name = image.wstr(call.x(1) - 2) ?: return null
        if (!image.isIdentifier(name)) return null
        val size = call.x(4).toInt()
        val superFn = call.stack[0x18] ?: 0L
        val superName = if (depth < 1 && superFn != 0L && superFn != function) classNameOf(superFn) else null
        return StaticClassInfo(packageName, name, size, superName, call.x(3))
    }

    /** Nome (com prefixo) da classe que um StaticClass/Z_Construct_UClass_X_NoRegister devolve. */
    private fun classNameOf(function: Long): String? = nameByConstructor.getOrPut(function) {
        val call = image.runToCall(function) ?: return@getOrPut null
        val pkg = image.wstr(call.x(0))
        if (pkg != null && pkg.startsWith("/")) image.wstr(call.x(1) - 2)?.takeIf { image.isIdentifier(it) } else null
    }

    /** Nome do struct/enum/delegate que um Z_Construct_* constroi (pelos params em x1). */
    private fun paramsNameOf(function: Long, nameOffset: Int): String? = nameByConstructor.getOrPut(function) {
        val params = image.runToCall(function)?.x(1) ?: return@getOrPut null
        image.cstr(image.q(params + nameOffset))?.takeIf { image.isIdentifier(it) }
    }

    /** "/Script/Engine" de uma OuterFunc (Z_Construct_UPackage_*), pelos FPackageParams. */
    private fun packageOf(outer: Long): String = packageByOuter.getOrPut(outer) {
        val params = image.runToCall(outer)?.x(1) ?: return@getOrPut null
        image.cstr(image.q(params))?.takeIf { it.startsWith("/") }
    } ?: "?"

    // FStructParams: OuterFunc, SuperFunc, StructOpsFunc, NameUTF8, SizeOf, AlignOf,
    // PropertyArray, NumProperties, ObjectFlags, StructFlags.
    private fun readStructParams(p: Long): Type? {
        val superFn = image.q(p + 0x08)
        val ops = image.q(p + 0x10)
        if (superFn != 0L && !image.isCode(superFn)) return null
        if (ops != 0L && !image.isCode(ops)) return null
        val name = image.cstr(image.q(p + 0x18))
        if (!image.isRodata(image.q(p + 0x18)) || !image.isIdentifier(name)) return null
        val size = image.q(p + 0x20)
        val align = image.q(p + 0x28)
        if (size !in 0..0x1000000 || align !in setOf(1L, 2L, 4L, 8L, 16L)) return null
        val props = image.q(p + 0x30)
        val numProps = image.d(p + 0x38)
        if (numProps !in 0..8192 || (numProps > 0) != (props != 0L) || !isPtrOrNull(props)) return null
        if (numProps > 0 && !image.isIdentifier(image.cstr(image.q(image.q(props))))) return null
        val superName = if (superFn != 0L) paramsNameOf(superFn, 0x18)?.let { "F$it" } else null
        return Type(
            Kind.STRUCT, packageOf(image.q(p)), "F$name", superName, size.toInt(),
            readProperties(props, numProps), emptyList(), flags = image.d(p + 0x40).toLong() and 0xFFFFFFFFL
        )
    }

    // FEnumParams: OuterFunc, DisplayNameFunc, NameUTF8, CppTypeUTF8,
    // EnumeratorParams {NameUTF8, int64 Value}, NumEnumerators, ObjectFlags, EnumFlags, CppForm.
    private fun readEnumParams(p: Long): Type? {
        val display = image.q(p + 0x08)
        if (display != 0L && !image.isCode(display)) return null
        val namePtr = image.q(p + 0x10)
        val cppPtr = image.q(p + 0x18)
        if (!image.isRodata(namePtr) || !image.isRodata(cppPtr)) return null
        val name = image.cstr(namePtr)
        if (!image.isIdentifier(name) || !image.isIdentifier(image.cstr(cppPtr)?.replace(":", ""))) return null
        val list = image.q(p + 0x20)
        val count = image.d(p + 0x28)
        if (count !in 1..20000 || !image.isMapped(list)) return null
        val enumerators = ArrayList<Pair<String, Long>>(count)
        for (i in 0 until count) {
            val entry = image.cstr(image.q(list + 16L * i)) ?: return null
            if (entry.isEmpty()) return null
            enumerators += entry to image.q(list + 16L * i + 8)
        }
        return Type(Kind.ENUM, packageOf(image.q(p)), name!!, null, 0, emptyList(), emptyList(), enumerators)
    }

    // FFunctionParams: OuterFunc, SuperFunc, NameUTF8, StructureSize, PropertyArray,
    // NumProperties, ObjectFlags, FunctionFlags, RPCId, RPCResponseId.
    private fun readFunction(params: Long, name: String, native: Long): Function {
        if (params == 0L || image.cstr(image.q(params + 0x10)) != name) return Function(name, 0, emptyList(), null, native)
        val props = readProperties(image.q(params + 0x20), image.d(params + 0x28).coerceIn(0, 512))
        val ret = props.firstOrNull { (it.flags and CPF_RETURN_PARM) != 0L }
        return Function(
            name, image.d(params + 0x30), props.filter { it !== ret }, ret?.typeName, native
        )
    }

    /** FNameNativePtrPair[] que um StaticRegisterNatives passa para RegisterFunctions. */
    private fun readNatives(function: Long): Map<String, Long> {
        // O StaticClass vem inlined no comeco; a tabela e o argumento da segunda chamada.
        for (nth in 2..3) {
            val call = image.runToCall(function, nth) ?: continue
            val table = call.x(1)
            val count = call.x(2).toInt()
            if (count !in 1..4096 || !image.isMapped(table)) continue
            val first = image.cstr(image.q(table))
            if (!image.isIdentifier(first) || !image.isCode(image.q(table + 8))) continue
            val out = HashMap<String, Long>(count)
            for (i in 0 until count) {
                val n = image.cstr(image.q(table + 16L * i)) ?: break
                out[n] = image.q(table + 16L * i + 8)
            }
            return out
        }
        return emptyMap()
    }

    // ---- Propriedades ----

    private fun readProperties(array: Long, count: Int): List<Property> {
        val raw = ArrayList<Property>(count)
        for (i in 0 until count) {
            val entry = image.q(array + 8L * i)
            readProperty(entry)?.let { raw += it }
        }
        return foldContainers(raw)
    }

    /**
     * FPropertyParamsBase: NameUTF8, RepNotifyFuncUTF8, PropertyFlags (u64),
     * GenFlags (u8), ObjectFlags, ArrayDim; depois, conforme o tipo, Offset e um
     * ponteiro (classe, struct, enum, assinatura) ou, para bool, ElementSize,
     * SizeOfOuter e SetBitFunc.
     */
    private fun readProperty(entry: Long): Property? {
        val name = image.cstr(image.q(entry)) ?: return null
        val flags = image.q(entry + 0x10)
        // Os 5 bits de baixo sao o tipo; 0x20 marca bool nativo (bool inteiro).
        val gen = image.u8(entry + 0x18) and 0x1F
        val arrayDim = image.d(entry + 0x20)
        val offset = image.d(entry + 0x24)
        val extra = image.q(entry + 0x28)
        return when (gen) {
            GEN_BOOL -> {
                val elementSize = image.d(entry + 0x24)
                val bit = image.boolBit(image.q(entry + 0x30))
                val native = bit?.second == 0xFF
                Property(name, "bool", bit?.first ?: -1, elementSize, arrayDim, flags, if (native) 0 else bit?.second ?: 0)
            }
            else -> Property(
                name, typeName(gen, extra, image.q(entry + 0x30)), offset, sizeOf(gen), arrayDim, flags,
                isEnumWithUnderlying = gen == 29
            )
        }
    }

    /**
     * O UHT lista as propriedades de tras para frente; cada container vem seguido
     * das suas internas (Array/Set: o elemento; Map: a chave e depois o valor) e
     * cada enum com tipo base vem seguido do "UnderlyingType", tudo com offset 0.
     * Junta isso no tipo (TArray<FVector>) e devolve na ordem de declaracao.
     */
    private fun foldContainers(raw: List<Property>): List<Property> {
        val out = ArrayList<Property>(raw.size)
        var i = 0
        while (i < raw.size) {
            val p = raw[i]
            when {
                p.typeName == "TArray" || p.typeName == "TSet" -> {
                    val inner = raw.getOrNull(i + 1)
                    out += p.copyType("${p.typeName}<${inner?.typeName ?: "?"}>")
                    i += 2
                }
                p.typeName == "TMap" -> {
                    val key = raw.getOrNull(i + 1)
                    val value = raw.getOrNull(i + 2)
                    out += p.copyType("TMap<${key?.typeName ?: "?"}, ${value?.typeName ?: "?"}>")
                    i += 3
                }
                p.isEnumWithUnderlying && raw.getOrNull(i + 1)?.name == "UnderlyingType" -> {
                    out += p
                    i += 2
                }
                else -> { out += p; i++ }
            }
        }
        out.reverse()
        return out
    }

    private fun Property.copyType(type: String) = Property(name, type, offset, size, arrayDim, flags, bitMask)

    private fun typeName(gen: Int, extra: Long, extra2: Long): String = when (gen) {
        GEN_BYTE -> if (extra != 0L) paramsNameOf(extra, 0x10) ?: "uint8" else "uint8"
        1 -> "int8"; 2 -> "int16"; 3 -> "int32"; 4 -> "int64"; 5 -> "uint16"; 6 -> "uint32"; 7 -> "uint64"
        8 -> "int32"; 9 -> "uint32"; 10 -> "float"; 11 -> "double"
        13 -> "TSoftClassPtr<${className(extra)}>"
        14 -> "TWeakObjectPtr<${className(extra)}>"
        15 -> "TLazyObjectPtr<${className(extra)}>"
        16 -> "TSoftObjectPtr<${className(extra)}>"
        // FClassPropertyParams: MetaClassFunc (+0x28) e depois ClassFunc (UClass).
        17 -> "TSubclassOf<${className(extra)}>"
        18 -> "${className(extra)}*"
        19 -> "TScriptInterface<${className(extra)}>"
        20 -> "FName"; 21 -> "FString"; 22 -> "TArray"; 23 -> "TMap"; 24 -> "TSet"
        25 -> "F" + (paramsNameOf(extra, 0x18) ?: "Struct")
        26 -> delegateName(extra) ?: "FDelegate"
        27 -> delegateName(extra) ?: "FMulticastDelegate"
        28 -> "FText"
        29 -> paramsNameOf(extra, 0x10) ?: "enum"
        else -> "/* gen $gen */"
    }

    private fun delegateName(signature: Long): String? =
        if (signature == 0L) null else paramsNameOf(signature, 0x10)?.removeSuffix("__DelegateSignature")?.let { "F$it" }

    private fun className(function: Long): String =
        if (function == 0L) "UObject" else classNameOf(function) ?: "UObject"

    private fun sizeOf(gen: Int): Int = when (gen) {
        0, 1 -> 1; 2, 5 -> 2; 3, 6, 8, 9, 10 -> 4; 4, 7, 11 -> 8
        17, 18 -> 8; 13, 16 -> 0x28; 14 -> 8; 15 -> 0x1C; 19 -> 0x10
        20 -> 8; 21 -> 0x10; 22 -> 0x10; 23 -> 0x50; 24 -> 0x50
        26 -> 0x10; 27 -> 0x10; 28 -> 0x18; 29 -> 1
        else -> 0
    }

    companion object {
        private const val GEN_BYTE = 0
        private const val GEN_BOOL = 12
            const val CPF_PARM = 0x80L
        const val CPF_OUT_PARM = 0x100L
        const val CPF_RETURN_PARM = 0x400L
        const val CPF_REFERENCE_PARM = 0x8000000L
        const val CPF_CONST_PARM = 0x2L

        /** "4.22" a partir de "++UE4+Release-4.22", ou null. */
        fun engineVersion(image: UnrealImage, source: com.dhg0x.il2cpp.io.ByteSource): String? = engineVersion(source)

        /** "4.22" a partir de "++UE4+Release-4.22" (ASCII ou UTF-16), ou null se nao e Unreal. */
        fun engineVersion(source: com.dhg0x.il2cpp.io.ByteSource): String? {
            for (branch in listOf("++UE4+Release-", "++UE5+Release-")) {
                engineVersion(source, branch.toByteArray(Charsets.US_ASCII), 1)?.let { return it }
                engineVersion(source, branch.toByteArray(Charsets.UTF_16LE), 2)?.let { return it }
            }
            return null
        }

        /** O que esperar desta versao com os layouts do 4.22 (conferidos so no 4.22). */
        fun support(version: String?): String? {
            val parts = version?.split('.')?.mapNotNull { it.toIntOrNull() } ?: return "versao nao achada; tentando com os layouts do 4.22"
            val major = parts.getOrNull(0) ?: return null
            val minor = parts.getOrNull(1) ?: 0
            return when {
                major == 4 && minor < 22 -> "antes do 4.22 a reflexao nao fica em tabelas estaticas; o SDK deve sair vazio"
                major == 4 && minor == 22 -> null
                major == 4 -> "4.$minor: so o 4.22 foi conferido; o 4.23+ mudou partes das tabelas e o resultado pode sair incompleto"
                else -> "UE$major.$minor: ainda nao conferido (UE5 mudou varias tabelas); tentando mesmo assim"
            }
        }

        private fun engineVersion(source: com.dhg0x.il2cpp.io.ByteSource, needle: ByteArray, stride: Int): String? {
            val chunk = ByteArray(1 shl 20)
            var at = 0L
            while (at < source.size) {
                val length = minOf(chunk.size.toLong(), source.size - at).toInt()
                source.copyOut(at, chunk, 0, length)
                var i = 0
                while (i <= length - needle.size - 4) {
                    if (chunk[i] == needle[0]) {
                        var ok = true
                        for (k in 1 until needle.size) if (chunk[i + k] != needle[k]) { ok = false; break }
                        if (ok) {
                            val tail = StringBuilder()
                            var k = i + needle.size
                            while (k < length && (chunk[k].toInt().toChar().isDigit() || chunk[k] == '.'.code.toByte())) {
                                tail.append(chunk[k].toInt().toChar()); k += stride
                            }
                            return tail.toString().trimEnd('.')
                        }
                    }
                    i++
                }
                if (at + length >= source.size) break
                at += length - needle.size - 4
            }
            return null
        }

        fun read(image: UnrealImage, checkCancelled: () -> Unit = {}): UnrealReflection {
            val reflection = UnrealReflection(image)
            reflection.scanTables(checkCancelled)
            return reflection
        }
    }
}
