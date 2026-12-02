# find1079offsets

Localiza, via capstone + assinaturas estaticas, os 6 alvos managed envolvidos
no envelope cmd 1079 (`6db490eb`) dentro de um `libil2cpp.dec.so` ja decifrado
pelo `FFProtector` (ou pelo `ff_decrypt.py`) e emite um **JSON** com os RVAs
precisos para o consumidor runtime (ex: `ff-stealth-logger`).

## Por que offsets por assinatura

Os nomes **Beebyte** (`EHKHDPMNLIL`, `COIFGGAINCK`, …) sao gerados a cada build
do APK. Dumpar `dump.cs` com Il2CppDumper amarra uma captura a UM build. Para
automatizar a producao de JSONs para builds novas sem re-dump manual, precisamos
localizar por **forma do codigo**, nao pelo nome.

## Ancoragem

A unica referencia estavel entre builds e a string literal `"anogs"` (DllImport
alvo do bridge `AnoSDKNamespace.*`). Dela cascata:

1. **`PEPHNHOLMAK(string, string)`** — overload JNI pesado; contem a string
   `"anogs"` em `.rodata`. Encontrado por `ADRP+ADD → ".rodata:anogs"` dentro da
   funcao + densidade alta de BL para exports JNI (`FindClass`, `GetMethodID`,
   `CallObjectMethod`, `NewStringUTF`).
2. **`PEPHNHOLMAK(List<byte>, string)`** — overload bytes; mesma classe
   (vtable/classinfo ptr adjacente ao anterior), ~390B, zero BL para JNI stubs,
   usa UTF8/List<byte> ops.
3. **`EHKHDPMNLIL`** — compositor principal; chama ambos `PEPHNHOLMAK` + 2
   `byte[]` getters do bridge `ECHECHLMHKC` + `Encoding.UTF8.get` +
   `TimeService.CurrentGameSimulationTimer` + `ILFixDynamicMethodWrapper.GetPatch`.
   Tamanho ~1460B, ~365 insns.
4. **`AABJEIDAMIE`** — sibling com fingerprint estrutural quase identica a
   EHKHDPMNLIL (mesmas BLs do bridge + crypto), toma `bool=false`.
5. **`FCLLPHIHECP`** — sender; assinatura `(string, byte[], uint, uint)`
   identificada por uso dos regs x0..x3 no prologue + proximidade de chamadas
   ao bridge export `BBBPFMDOEOK`.
6. **`CFHPLJBNANC`** — helper `(long, byte[], byte[])`; proximidade com
   compositor + assinatura de arg usage x0..x2.

## Uso

```bash
pip install -r requirements.txt

python3 find_1079_offsets.py \
    --lib /path/to/libil2cpp.dec.so \
    --out out/cmd1079_offsets.json
```

Passando um libil2cpp cru (ainda cifrado pelo FFProtector), use `--decrypt`:
```bash
python3 find_1079_offsets.py \
    --lib /path/to/libil2cpp.so --decrypt \
    --out out/cmd1079_offsets.json
```

## Saida (`out/cmd1079_offsets.json`)

```json
{
  "lib": "libil2cpp.so",
  "sha256": "bf70daa8...",
  "build_id": "...",
  "arch": "aarch64",
  "generated_at_utc": "2026-12-02T12:34:56Z",
  "targets": [
    {
      "name": "pephnholmak_str",
      "rva": "0x83DE6CC",
      "size": 4308,
      "confidence": 0.98,
      "evidence": [
        "ADRP+ADD -> \".rodata:anogs\" @ 0x83DF100",
        "BL FindClass x12 within fn",
        "BL GetMethodID x18",
        "BL CallObjectMethod x6"
      ]
    },
    ...
  ]
}
```

Campo `confidence` 0..1 (quanto mais evidencia convergente, mais perto de 1).
Alvos abaixo de 0.70 vem com flag `"low_confidence": true` e nao sao usados em
producao sem revisao manual.

## Estrutura

```
tools/find1079offsets/
├── README.md             (este arquivo)
├── requirements.txt
├── find_1079_offsets.py  (CLI)
└── core/
    ├── __init__.py
    ├── elf_loader.py     (pyelftools: carrega .text/.rodata/symbols)
    ├── disasm.py         (capstone: disasm + funcoes por BL/RET boundaries)
    ├── strings.py        (ADRP+ADD/LDR -> literal resolver)
    ├── xrefs.py          (call graph BL/CBZ)
    └── signatures.py     (6 assinaturas)
```

## Estado atual

- [x] Loader ELF + sections + dynsym + PLT stubs
- [x] Capstone disasm do .text inteiro (com skipdata pra padding pre-codigo)
- [x] ADRP+ADD → string literal resolver
- [x] Function enumerator por RET boundaries
- [x] Signature matcher base + ancora PEPHNHOLMAK(string, string) via "anogs"
- [x] Integracao ff_decrypt (flag `--decrypt`)
- [x] `--emit-targets` que gera `targets.txt` compativel com logd-aux
- [ ] **JNI indirect call detector** (FASE 2): `blr xN` apos `ldr xN, [xM, #off]`
      onde xM e vtable de JNIEnv — essencial pra confidence alta na ancora
- [ ] Demais 5 alvos (FASE 2): cascata a partir da ancora
- [ ] Unit tests sinteticos (binario construido a mao com os padroes)

### Smoke test (2026-12-02)

```
$ python3 find_1079_offsets.py --lib fixtures/arm64/libil2cpp.so --out out.json
[load] sha256=66ddb13c84f67353..., build_id=8e46aabb599126f8b4c968eddea0b14051509a26
[load] .text @ 0x24317f0 size=4705940 bytes
[disasm] 1168262 instrucoes
[funcs] 57661 funcoes identificadas por RET boundaries
[save] JSON -> out.json
real 5.1s
```

Fixture do projeto NAO e uma build com AnoSDK (zero occurrences de "anogs",
2 simbolos JNI apenas — JNI_OnLoad/Unload). Zero matches aqui e esperado.
Para validacao real, precisa de `libil2cpp.dec.so` OB55 1.132.1 do dispositivo
(`sha256:bf70daa8...` conforme `1079CMD-UDP/PASSO-A-ACHADOS-IL2CPP.md`).
