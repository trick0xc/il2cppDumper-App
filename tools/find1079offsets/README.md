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

**Revisada apos PR #11 do Biel-x (`dhg0x/manager`, 2026-12-02 noite):** captura
spawn-mode refutou a hipotese do passo A sobre `PEPHNHOLMAK(string, string)`.
A funcao **NAO** e bridge JNI pesado — e XOR puro simetrico. Nova ancora e
mais robusta porque XOR+modular arithmetic eh estrutural, nao depende de
exports JNI que podem ter nomes variaveis.

Cascata atual:

1. **`PEPHNHOLMAK(string, string)` @ 0x83DE6CC** — cifra XOR reverso:
   `ct[i] = pt[i] XOR key[(L-i) mod K]`. Fingerprint:
   - Loop byte-a-byte: `ldrb` → `eor` → `strb` em janela curta (≤4 insns)
   - `udiv` + `msub` para calcular `(L-i) mod K`
   - 1 chamada a `il2cpp_array_new*` (byte[] de retorno)
   - Tamanho tipico 500–10000B (observado 4308B em uma build)
2. **`GMIJDJLENDN(string, string) @ 0x83E0FF0`** — `base64(PEPHNHOLMAK(...))`.
   Wrapper curto que chama (1) + `Convert.ToBase64String`.
3. **`AABJEIDAMIE` @ 0x3ED1E4C** — **COMPOSER REAL** (nao EHKHDPMNLIL).
   Chama 24× GMIJDJLENDN + 9× PEPHNHOLMAK + emite envelope `6db490eb`.
   Toma `bool=false`.
4. **`EHKHDPMNLIL` @ 0x3ECD178** — composer_legacy; mesma estrutura mas
   0 hits na captura real. Assinatura sem arg `bool`.
5. **`FCLLPHIHECP` @ 0x3ECDAC0** — sender; assinatura `(string, byte[], uint, uint)`.
6. **`CFHPLJBNANC` @ 0x3ED0F28** — helper `(long, byte[], byte[])`.
7. **`PEPHNHOLMAK(List<byte>, string) @ 0x83E1728`** — overload bytes (0 hits
   em cmd 1079 na captura; mantido como alvo opcional).

A **"anogs" literal** fica so como anchor de 2a classe (nao vai aparecer dentro
da funcao XOR, pode aparecer em outras partes do DllImport bridge).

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
- [x] **Signature matcher XOR** (pos PR#11): ldrb+eor+strb loop + udiv+msub
      arithmetic + il2cpp_array_new alloc
- [x] Signature matcher GMIJDJLENDN (base64 wrapper do PEPHNHOLMAK)
- [x] Integracao ff_decrypt (flag `--decrypt`)
- [x] `--emit-targets` que gera `targets.txt` compativel com logd-aux
- [ ] FASE 2: AABJEIDAMIE composer_main (chama 24× GMIJDJLENDN + 9× PEPHNHOLMAK
      + emite envelope `6db490eb`)
- [ ] FASE 2: FCLLPHIHECP sender, CFHPLJBNANC helper3
- [ ] Unit tests sinteticos (binario construido a mao com os padroes)
- [ ] Validacao end-to-end em `libil2cpp.dec.so` OB55 1.132.1 real
      (`sha256:bf70daa8...`)

### Smoke test (2026-12-02 noite, pos-PR#11)

```
$ python3 find_1079_offsets.py --lib fixtures/arm64/libil2cpp.so --out out.json
[load] sha256=66ddb13c84f67353..., build_id=8e46aabb599126f8b4c968eddea0b14051509a26
[load] .text @ 0x24317f0 size=4705940 bytes
[disasm] 1168262 instrucoes
[funcs] 57661 funcoes identificadas por RET boundaries
  pephnholmak_str: 0x27AD354 size=1868 conf=0.60  (low_confidence)
  gmijdjlendn:     0x28203F4 size=988  conf=0.55  (low_confidence)
[save] JSON -> out.json
real 5.3s
```

Fixture do projeto NAO e uma build OB55 do FF real. Matches com `low_confidence:true`
em RVAs genericos sao o esperado — mostram que as assinaturas rodam sem crash.
Para RVAs corretos, precisa de `libil2cpp.dec.so` OB55 1.132.1 do dispositivo
(`sha256:bf70daa8...`), e os RVAs reais devem bater com:
  - PEPHNHOLMAK(string,string): 0x83DE6CC
  - GMIJDJLENDN:                0x83E0FF0
  - AABJEIDAMIE:                0x3ED1E4C
  - (etc, ver `1079CMD-UDP/PASSO-A-ACHADOS-IL2CPP.md` no repo `dhg0x/manager`)
