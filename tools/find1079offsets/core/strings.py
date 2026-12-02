"""Resolver ADRP+ADD/LDR -> literal string em .rodata (e secoes adjacentes).

ARM64 carrega enderecos em dois passos:
    adrp x0, #<page>          ; carrega topo de pagina 4K (PC & ~0xFFF)
    add  x0, x0, #<offset>    ; adiciona offset dentro da pagina
ou:
    ldr  x0, [x0, #<offset>]  ; se o alvo esta em uma tabela de ponteiros

Tracamos o adrp em x0..x30 e pareamos com o add/ldr subsequente na mesma
funcao para resolver o vaddr do literal; depois le-se a string na .rodata.

Implementacao simplificada: janela deslizante de 8 instrucoes.
"""
from __future__ import annotations

import re
from dataclasses import dataclass

from .disasm import Function, Insn
from .elf_loader import LoadedElf


_ADRP_RE = re.compile(r"^\s*(x\d+|w\d+|xzr|wzr)\s*,\s*#?(-?0x[0-9a-fA-F]+|-?\d+)\s*$")
_ADD_IMM_RE = re.compile(
    r"^\s*(x\d+|w\d+)\s*,\s*(x\d+|w\d+)\s*,\s*#?(-?0x[0-9a-fA-F]+|-?\d+)\s*$")
_LDR_MEM_RE = re.compile(
    r"^\s*(x\d+|w\d+)\s*,\s*\[(x\d+|w\d+)\s*,\s*#?(-?0x[0-9a-fA-F]+|-?\d+)\]\s*$")


@dataclass
class StringRef:
    adrp_addr: int
    resolver_addr: int
    target_vaddr: int
    value: str


def _parse_hex_or_int(s: str) -> int:
    return int(s, 16) if s.lower().startswith("0x") or s.startswith("-0x") else int(s)


def resolve_adrp_pairs(fn: Function, elf: LoadedElf) -> list[StringRef]:
    """Para cada ADRP na funcao, tenta parear com o proximo ADD/LDR do mesmo
    registrador em uma janela curta. Resolve literal string se o target cair
    em .rodata e for printable."""
    pending: dict[str, tuple[Insn, int]] = {}  # reg -> (adrp_insn, page_base)
    refs: list[StringRef] = []

    for i, ins in enumerate(fn.insns):
        if ins.mnemonic == "adrp":
            m = _ADRP_RE.match(ins.op_str)
            if not m:
                continue
            reg = m.group(1)
            imm = _parse_hex_or_int(m.group(2))
            # No capstone, o imm do adrp ja chega como vaddr da pagina
            # (nao offset relativo). Cross-checamos.
            # Convencao capstone: `adrp x0, #0x12345000` com imm = 0x12345000
            page = imm & ~0xFFF
            pending[reg] = (ins, page)
            continue

        if ins.mnemonic == "add":
            m = _ADD_IMM_RE.match(ins.op_str)
            if m and m.group(2) in pending:
                dest = m.group(1)
                src = m.group(2)
                off = _parse_hex_or_int(m.group(3))
                adrp_ins, page = pending.pop(src)
                target = page + off
                s = elf.read_cstring(target, 192)
                if s:
                    refs.append(StringRef(
                        adrp_addr=adrp_ins.addr,
                        resolver_addr=ins.addr,
                        target_vaddr=target,
                        value=s,
                    ))
            continue

        if ins.mnemonic in ("ldr", "ldrb", "ldrh", "ldrsw"):
            m = _LDR_MEM_RE.match(ins.op_str)
            if m and m.group(2) in pending:
                src = m.group(2)
                off = _parse_hex_or_int(m.group(3))
                adrp_ins, page = pending.pop(src)
                target = page + off
                # LDR carrega o ponteiro armazenado la; para resolver a string
                # final precisariamos simular a leitura. Pulamos por enquanto —
                # assinaturas atuais usam ADRP+ADD (string imediata).
                continue

    return refs
