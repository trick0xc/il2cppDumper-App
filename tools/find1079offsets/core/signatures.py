"""Assinaturas das 6 funcoes cmd 1079.

FASE 1 (implementada): `PEPHNHOLMAK(string, string)` por "anogs" literal + JNI
calls densos. Serve como ancora pra achar o resto na FASE 2.

Cada signature retorna uma lista de `Match(rva, confidence, evidence)`.
"""
from __future__ import annotations

from dataclasses import dataclass, field

from .disasm import Function, build_function_index
from .elf_loader import LoadedElf
from .strings import resolve_adrp_pairs


# Exports JNI que um bridge C# -> Java usa densamente
JNI_HOT_EXPORTS = frozenset({
    "_JNIEnv_FindClass",
    "_JNIEnv_GetMethodID",
    "_JNIEnv_GetStaticMethodID",
    "_JNIEnv_CallObjectMethod",
    "_JNIEnv_CallStaticObjectMethod",
    "_JNIEnv_CallStringMethod",
    "_JNIEnv_NewStringUTF",
    "_JNIEnv_GetStringUTFChars",
    "_JNIEnv_ReleaseStringUTFChars",
    "_JNIEnv_GetStaticFieldID",
    "_JNIEnv_GetStaticObjectField",
    "_JNIEnv_GetStaticIntField",
})

# Il2CppRuntime calls que denotam processamento bytes/strings local
IL2CPP_LOCAL_HOT = frozenset({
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


def find_pephnholmak_str(funcs: list[Function], elf: LoadedElf) -> list[Match]:
    """Acha PEPHNHOLMAK(string, string): overload JNI pesado.

    Criterio:
      - Contem string literal exata "anogs" resolvida via ADRP+ADD
      - BL -> FindClass pelo menos 1x
      - Soma de BLs para exports JNI densa (>= 10 calls pra qualquer JNI_HOT_EXPORTS)
      - Tamanho entre 500 e 10000 bytes (dump real: 4308B)
    """
    results: list[Match] = []
    for fn in funcs:
        if fn.size < 500 or fn.size > 12000:
            continue

        strs = resolve_adrp_pairs(fn, elf)
        anogs_evidence = [s for s in strs if s.value == "anogs"]
        if not anogs_evidence:
            continue

        # conta chamadas JNI
        jni_calls: dict[str, int] = {}
        for _, tgt in fn.call_sites:
            nm = _bl_target_name(elf, tgt)
            if nm in JNI_HOT_EXPORTS:
                jni_calls[nm] = jni_calls.get(nm, 0) + 1

        total_jni = sum(jni_calls.values())
        has_findclass = any(k.endswith("FindClass") for k in jni_calls)

        if not has_findclass and total_jni < 10:
            continue

        # score
        conf = 0.5
        evidence = []
        for s in anogs_evidence:
            evidence.append(
                f"ADRP+ADD -> \".rodata:anogs\" @ 0x{s.target_vaddr:x}"
            )
            conf += 0.2
        if has_findclass:
            evidence.append("BL FindClass (ptr JNI bridge confirmado)")
            conf += 0.15
        for k, v in sorted(jni_calls.items(), key=lambda kv: -kv[1])[:4]:
            short = k.split("_JNIEnv_")[-1] if "_JNIEnv_" in k else k
            evidence.append(f"BL {short} x{v}")
        if total_jni >= 10:
            conf += 0.1
        conf = min(conf, 0.99)

        results.append(Match(
            name="pephnholmak_str",
            rva=fn.start,
            size=fn.size,
            confidence=conf,
            evidence=evidence,
        ))

    # ordena por confidence decrescente
    results.sort(key=lambda m: -m.confidence)
    return results


# ---------------------------------------------------------------------------
# FASE 2 (stubs — a implementar com base na ancora da fase 1)
# ---------------------------------------------------------------------------

def find_pephnholmak_bytes(funcs, elf, anchor: Match | None) -> list[Match]:
    """TODO FASE 2: overload (List<byte>, string). ~390B, zero JNI, UTF8 ops."""
    return []

def find_ehkhdpmnlil(funcs, elf, anchor_bytes: Match | None) -> list[Match]:
    """TODO FASE 2: compositor; chama ambos PEPHNHOLMAK + UTF8.get + bridge
    getters. ~1460B, ~365 insns."""
    return []

def find_aabjeidaamie(funcs, elf, sibling: Match | None) -> list[Match]:
    """TODO FASE 2: fingerprint estrutural identica ao EHKHDPMNLIL + arg bool."""
    return []

def find_fcllphihec(funcs, elf, composer: Match | None) -> list[Match]:
    """TODO FASE 2: sender (string, byte[], uint, uint)."""
    return []

def find_cfhplijbnanc(funcs, elf, composer: Match | None) -> list[Match]:
    """TODO FASE 2: helper (long, byte[], byte[])."""
    return []


def find_all(funcs: list[Function], elf: LoadedElf) -> list[Match]:
    """Pipeline completo. FASE 1 so retorna ancora."""
    out: list[Match] = []
    anchor_str_candidates = find_pephnholmak_str(funcs, elf)
    if anchor_str_candidates:
        out.append(anchor_str_candidates[0])

    # Fase 2 cascata (todas vazias por enquanto)
    anchor_bytes_cands = find_pephnholmak_bytes(funcs, elf,
                                                 out[0] if out else None)
    if anchor_bytes_cands:
        out.append(anchor_bytes_cands[0])
    # ... etc

    return out
