"""Capstone wrapper + enumeracao de funcoes ARM64 por BL/RET boundaries.

Fornece:
  - Insn: mnemonic + op_str + addr + bytes crus
  - Function: start, end, insns, call_sites (BLs), string_refs
  - disasm_text(elf) -> list[Insn]
  - find_functions(insns) -> list[Function]
"""
from __future__ import annotations

from dataclasses import dataclass, field

from capstone import Cs, CS_ARCH_ARM64, CS_MODE_ARM

from .elf_loader import LoadedElf


@dataclass
class Insn:
    addr: int
    size: int
    mnemonic: str
    op_str: str
    raw: bytes

    def is_ret(self) -> bool:
        return self.mnemonic == "ret"

    def is_bl(self) -> bool:
        return self.mnemonic == "bl"

    def is_b_uncond(self) -> bool:
        return self.mnemonic == "b"

    def bl_target(self) -> int | None:
        if not self.is_bl():
            return None
        op = self.op_str.strip().lstrip("#")
        try:
            return int(op, 0)
        except ValueError:
            return None


@dataclass
class Function:
    start: int
    end: int
    insns: list[Insn] = field(default_factory=list)
    call_sites: list[tuple[int, int]] = field(default_factory=list)  # (addr, target)
    string_refs: list[tuple[int, int, str]] = field(default_factory=list)
    # (adrp_addr, resolved_vaddr, string_value)

    @property
    def size(self) -> int:
        return self.end - self.start

    def contains(self, addr: int) -> bool:
        return self.start <= addr < self.end


def disasm_text(elf: LoadedElf) -> list[Insn]:
    """Desassembla o .text inteiro em ARM64. Usa skipdata pra pular padding
    nao-decodificavel (prefixos cifrados do FFProtector, pools de dados
    inline, etc). Cada insn ARM64 e 4 bytes; skipdata marca bytes invalidos
    como '.byte' pseudo-insns."""
    if elf.text is None:
        return []
    cs = Cs(CS_ARCH_ARM64, CS_MODE_ARM)
    cs.detail = False
    cs.skipdata = True
    cs.skipdata_setup = ("db", None, None)  # nome da pseudo-insn de pular
    out: list[Insn] = []
    for insn in cs.disasm(elf.text.data, elf.text.vaddr):
        if insn.mnemonic == "db":
            continue  # pula bytes invalidos sem polir memoria
        out.append(Insn(
            addr=insn.address,
            size=insn.size,
            mnemonic=insn.mnemonic,
            op_str=insn.op_str,
            raw=bytes(insn.bytes),
        ))
    return out


def find_functions(insns: list[Insn]) -> list[Function]:
    """Divide .text em funcoes usando heuristica: cada RET termina uma funcao;
    o inicio da proxima e o proximo endereco que seja alvo de BL de outra funcao,
    ou simplesmente o endereco imediatamente depois do RET.

    Nao e exato (funcoes com multiplos RETs ficam unidas prematuramente), mas
    e suficiente para localizar funcoes com assinaturas fortes. Para precisao,
    fase 2 pode usar FDE do .eh_frame.
    """
    funcs: list[Function] = []
    if not insns:
        return funcs

    cur_start = insns[0].addr
    cur_insns: list[Insn] = []

    for ins in insns:
        cur_insns.append(ins)
        if ins.is_ret():
            fn = Function(
                start=cur_start,
                end=ins.addr + ins.size,
                insns=cur_insns,
            )
            funcs.append(fn)
            cur_start = ins.addr + ins.size
            cur_insns = []

    # tail (sem RET final)
    if cur_insns:
        funcs.append(Function(
            start=cur_start,
            end=cur_insns[-1].addr + cur_insns[-1].size,
            insns=cur_insns,
        ))

    # Preenche call_sites
    for fn in funcs:
        for ins in fn.insns:
            tgt = ins.bl_target()
            if tgt is not None:
                fn.call_sites.append((ins.addr, tgt))

    return funcs


def build_function_index(funcs: list[Function]) -> dict[int, Function]:
    """Para busca O(log n), retorna dict addr->fn."""
    # Mantem sorted por start; retorno e {start: fn}
    return {fn.start: fn for fn in funcs}
