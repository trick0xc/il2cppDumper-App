"""Assinaturas das funcoes cmd 1079.

ATUALIZADO 2026-12-02 apos PR #11 do Biel-x (`dhg0x/manager`): a captura
spawn-mode refutou a hipotese do passo A sobre `PEPHNHOLMAK(string, string)`.
A funcao NAO e um bridge JNI pesado — e XOR puro simetrico:

    ct[i] = pt[i] XOR key[(L - i) mod K]

onde key = account_id (11 digitos). Zero chamadas JNI observadas em runtime
em 5 pares validados. Assinatura refeita em volta desse fato.

Composer real tambem mudou: **`AABJEIDAMIE` @ 0x3ED1E4C** (nao EHKHDPMNLIL,
que deu 0 hits na captura).

Cada signature retorna uma lista de `Match(rva, confidence, evidence)`.
"""
from __future__ import annotations

from dataclasses import dataclass, field

from .disasm import Function, build_function_index
from .elf_loader import LoadedElf
from .strings import resolve_adrp_pairs


# Il2CppRuntime calls que denotam alocacao bytes/strings local
IL2CPP_ALLOC_HOT = frozenset({
    "il2cpp_string_new",
    "il2cpp_string_new_wrapper",
    "il2cpp_array_new",
    "il2cpp_array_new_specific",
    "il2cpp_object_new",
    "il2cpp_runtime_class_init",
})


@dataclass
class Match:
    name: str
    rva: int
    size: int
    confidence: float
    evidence: list[str] = field(default_factory=list)


def _bl_target_name(elf: LoadedElf, addr: int) -> str | None:
    """Resolve o nome do destino de um BL (direta ou PLT stub)."""
    if addr in elf.plt_stubs:
        return elf.plt_stubs[addr]
    if addr in elf.dynsyms:
        return elf.dynsyms[addr]
    return None


def _xor_loop_fingerprint(fn: Function) -> int:
    """Conta janelas `ldrb` + `eor` + `strb` proximos (≤4 insns) — padrao
    tipico de laco XOR byte-a-byte. Retorna o numero de janelas detectadas."""
    hits = 0
    insns = fn.insns
    n = len(insns)
    i = 0
    while i < n:
        if insns[i].mnemonic in ("ldrb", "ldurb"):
            # procura eor nos proximos 3
            eor_at = -1
            for j in range(i + 1, min(i + 4, n)):
                if insns[j].mnemonic == "eor":
                    eor_at = j
                    break
            if eor_at >= 0:
                # procura strb nos proximos 3 apos o eor
                for k in range(eor_at + 1, min(eor_at + 4, n)):
                    if insns[k].mnemonic in ("strb", "sturb"):
                        hits += 1
                        i = k
                        break
        i += 1
    return hits


def _mod_math_fingerprint(fn: Function) -> int:
    """Conta sequencias que calculam `(L - i) mod K` — tipico do keystream
    reverso. ARM64 classic: `sub` + `udiv` + `msub` (ou `and` se K e pow2).
    Retorna numero de sequencias detectadas."""
    hits = 0
    insns = fn.insns
    for i, ins in enumerate(insns):
        if ins.mnemonic == "udiv":
            # procura msub nos proximos 3 (ldiv + msub = mod)
            for j in range(i + 1, min(i + 4, len(insns))):
                if insns[j].mnemonic == "msub":
                    hits += 1
                    break
    return hits


def find_pephnholmak_str(funcs: list[Function], elf: LoadedElf) -> list[Match]:
    """Acha PEPHNHOLMAK(string, string): XOR puro `ct[i]=pt[i]^key[(L-i) mod K]`.

    Criterios (PR #11 Biel-x):
      - Loop XOR byte-a-byte: pelo menos 1 janela `ldrb`+`eor`+`strb`
      - Aritmetica modulo: `udiv`+`msub` presente (keystream reverso)
      - Tamanho pequeno-moderado (~500 a 10000B — observado 4308B em uma build)
      - ~1 chamada a `il2cpp_array_new*` (aloca byte[] de retorno)
      - ZERO chamadas a JNI (refuta a hipotese antiga; serve como negativo)
    """
    results: list[Match] = []
    for fn in funcs:
        if fn.size < 400 or fn.size > 12000:
            continue

        xor_hits = _xor_loop_fingerprint(fn)
        if xor_hits == 0:
            continue
        mod_hits = _mod_math_fingerprint(fn)

        # alocacao de byte[]
        alloc_hits = 0
        for _, tgt in fn.call_sites:
            nm = _bl_target_name(elf, tgt)
            if nm in IL2CPP_ALLOC_HOT:
                alloc_hits += 1

        # score
        conf = 0.0
        evidence: list[str] = []
        evidence.append(f"XOR byte-loop fingerprint x{xor_hits}")
        conf += min(xor_hits, 3) * 0.2  # max 0.6
        if mod_hits > 0:
            evidence.append(f"udiv+msub (keystream mod) x{mod_hits}")
            conf += 0.25
        if alloc_hits > 0:
            evidence.append(f"BL il2cpp_array_new* x{alloc_hits}")
            conf += 0.1

        if conf < 0.4:
            continue
        conf = min(conf, 0.99)

        results.append(Match(
            name="pephnholmak_str",
            rva=fn.start,
            size=fn.size,
            confidence=conf,
            evidence=evidence,
        ))

    results.sort(key=lambda m: -m.confidence)
    return results


def find_gmijdjlendn(funcs: list[Function], elf: LoadedElf,
                     pephnholmak_matches: list[Match]) -> list[Match]:
    """Acha GMIJDJLENDN: `return base64(PEPHNHOLMAK(s, key))`.

    E um wrapper curto (~200-400B tipicamente) que:
      - Chama o PEPHNHOLMAK que acabamos de achar (BL direto)
      - Chama Convert.ToBase64String / System.Convert::ToBase64String
      - Retorna string
    """
    if not pephnholmak_matches:
        return []
    results: list[Match] = []
    peph_rvas = {m.rva for m in pephnholmak_matches}

    for fn in funcs:
        if fn.size < 100 or fn.size > 1500:
            continue
        # chama algum dos PEPHNHOLMAK matches?
        calls_peph = any(tgt in peph_rvas for _, tgt in fn.call_sites)
        if not calls_peph:
            continue
        # base64 — procura strings do dominio ou alloc chars
        strs = resolve_adrp_pairs(fn, elf)
        base64_hint = any("base64" in s.value.lower() or "tobase64" in s.value.lower()
                          for s in strs)

        conf = 0.55  # chamada ao PEPHNHOLMAK ja e strong signal
        evidence = ["BL para candidato PEPHNHOLMAK_str"]
        if base64_hint:
            evidence.append("string hint base64 em .rodata")
            conf += 0.25
        results.append(Match(
            name="gmijdjlendn",
            rva=fn.start,
            size=fn.size,
            confidence=min(conf, 0.99),
            evidence=evidence,
        ))
    results.sort(key=lambda m: -m.confidence)
    return results


# ---------------------------------------------------------------------------
# FASE 2 (stubs — pendente apos ancora XOR consolidada)
# ---------------------------------------------------------------------------

def find_pephnholmak_bytes(funcs, elf, anchor: Match | None) -> list[Match]:
    """TODO FASE 2: overload (List<byte>, string). Mesma logica XOR, mas em
    List<byte> em vez de byte[]. 0 hits na captura PR#11 em cmd 1079; mantem
    como alvo opcional."""
    return []

def find_aabjeidaamie(funcs, elf, cipher_anchor: Match | None) -> list[Match]:
    """TODO FASE 2: COMPOSER REAL. Chama PEPHNHOLMAK + GMIJDJLENDN em
    sequencia, pega ano_box magic `6db490eb` + const `d5762b2a1595` em
    .rodata, emite envelope final. Expect ~1460B."""
    return []

def find_ehkhdpmnlil(funcs, elf, sibling: Match | None) -> list[Match]:
    """TODO FASE 2: composer_legacy. Mesma estrutura do AABJEIDAMIE (0 hits
    na captura), mas assinatura sem arg bool."""
    return []

def find_fcllphihec(funcs, elf, composer: Match | None) -> list[Match]:
    """TODO FASE 2: sender (string, byte[], uint, uint)."""
    return []

def find_cfhplijbnanc(funcs, elf, composer: Match | None) -> list[Match]:
    """TODO FASE 2: helper (long, byte[], byte[])."""
    return []


def find_all(funcs: list[Function], elf: LoadedElf) -> list[Match]:
    """Pipeline completo. FASE 1 ancora PEPHNHOLMAK_str + GMIJDJLENDN."""
    out: list[Match] = []

    peph_str_cands = find_pephnholmak_str(funcs, elf)
    if peph_str_cands:
        out.append(peph_str_cands[0])

    gmi_cands = find_gmijdjlendn(funcs, elf, peph_str_cands)
    if gmi_cands:
        out.append(gmi_cands[0])

    # Fase 2 cascata (stubs vazios)
    _ = find_aabjeidaamie(funcs, elf, out[0] if out else None)
    _ = find_pephnholmak_bytes(funcs, elf, out[0] if out else None)
    _ = find_ehkhdpmnlil(funcs, elf, None)
    _ = find_fcllphihec(funcs, elf, None)
    _ = find_cfhplijbnanc(funcs, elf, None)

    return out
