"""Carrega libil2cpp.so ARM64: localiza .text/.rodata, extrai bytes, enumera
symbols e dynamic symbols, calcula sha256. Zero dependencia alem de pyelftools."""
from __future__ import annotations

import hashlib
from dataclasses import dataclass, field
from pathlib import Path

from elftools.elf.elffile import ELFFile


@dataclass
class Section:
    name: str
    vaddr: int   # virtual address base (= RVA pois o .so e PIE)
    offset: int  # file offset
    size: int
    data: bytes

    def contains_vaddr(self, va: int) -> bool:
        return self.vaddr <= va < self.vaddr + self.size

    def read(self, va: int, n: int) -> bytes | None:
        if not self.contains_vaddr(va):
            return None
        rel = va - self.vaddr
        if rel + n > self.size:
            n = self.size - rel
        return self.data[rel:rel + n]


@dataclass
class LoadedElf:
    path: Path
    sha256: str
    is_arm64: bool
    build_id: str | None
    sections: dict[str, Section] = field(default_factory=dict)
    dynsyms: dict[int, str] = field(default_factory=dict)  # vaddr -> name
    plt_stubs: dict[int, str] = field(default_factory=dict)  # vaddr -> export name
    text: Section | None = None
    rodata: Section | None = None

    def find_section_with_vaddr(self, va: int) -> Section | None:
        for s in self.sections.values():
            if s.contains_vaddr(va):
                return s
        return None

    def read_cstring(self, va: int, maxlen: int = 128) -> str | None:
        """Le string C (NUL-terminated) no vaddr; None se nao mapeado ou nao printable."""
        sec = self.find_section_with_vaddr(va)
        if sec is None:
            return None
        rel = va - sec.vaddr
        end = sec.data.find(b"\x00", rel, min(rel + maxlen, sec.size))
        if end < 0:
            return None
        b = sec.data[rel:end]
        if not b:
            return None
        try:
            s = b.decode("ascii")
        except UnicodeDecodeError:
            return None
        for byte in b:
            if byte < 0x09 or (0x0e <= byte < 0x20) or byte > 0x7e:
                return None
        return s


def load(path: Path) -> LoadedElf:
    data = Path(path).read_bytes()
    sha = hashlib.sha256(data).hexdigest()

    with open(path, "rb") as fh:
        elf = ELFFile(fh)
        is_arm64 = (elf.header.e_machine == "EM_AARCH64")
        build_id = _read_build_id(elf)

        loaded = LoadedElf(
            path=Path(path),
            sha256=sha,
            is_arm64=is_arm64,
            build_id=build_id,
        )
        for sec in elf.iter_sections():
            flags = sec["sh_flags"]
            # SHF_ALLOC = 2 — o que vai em memoria
            if not (flags & 2):
                continue
            name = sec.name
            s = Section(
                name=name,
                vaddr=sec["sh_addr"],
                offset=sec["sh_offset"],
                size=sec["sh_size"],
                data=bytes(sec.data()) if sec["sh_type"] != "SHT_NOBITS" else b"",
            )
            loaded.sections[name] = s
            if name == ".text" and loaded.text is None:
                loaded.text = s
            if name == ".rodata" and loaded.rodata is None:
                loaded.rodata = s

        # .dynsym
        dyn = elf.get_section_by_name(".dynsym")
        if dyn is not None:
            for sym in dyn.iter_symbols():
                v = sym["st_value"]
                if v != 0 and sym.name:
                    loaded.dynsyms[v] = sym.name

        # .symtab (opcional; stripped bins nao tem)
        symtab = elf.get_section_by_name(".symtab")
        if symtab is not None:
            for sym in symtab.iter_symbols():
                v = sym["st_value"]
                if v != 0 and sym.name and v not in loaded.dynsyms:
                    loaded.dynsyms[v] = sym.name

    # PLT: parse basico dos stubs pra mapear vaddr -> export name via relocs
    loaded.plt_stubs = _derive_plt_stubs(path)
    return loaded


def _read_build_id(elf: ELFFile) -> str | None:
    note = elf.get_section_by_name(".note.gnu.build-id")
    if note is None:
        return None
    try:
        for n in note.iter_notes():
            if n["n_type"] == "NT_GNU_BUILD_ID":
                return n["n_desc"] if isinstance(n["n_desc"], str) else n["n_desc"].hex()
    except Exception:
        return None
    return None


def _derive_plt_stubs(path: Path) -> dict[int, str]:
    """Mapeia vaddr de cada entrada .plt para o nome do export via .rela.plt."""
    out: dict[int, str] = {}
    with open(path, "rb") as fh:
        elf = ELFFile(fh)
        plt = elf.get_section_by_name(".plt")
        if plt is None:
            return out
        relaplt = elf.get_section_by_name(".rela.plt")
        dynsym = elf.get_section_by_name(".dynsym")
        if relaplt is None or dynsym is None:
            return out
        # layout classico arm64: .plt[0] = PLT header 32B, depois 16B por entrada.
        # ordem igual a ordem das relocs em .rela.plt
        entry_size = 0x10
        header = 0x20
        base = plt["sh_addr"] + header
        for i, reloc in enumerate(relaplt.iter_relocations()):
            sym_idx = reloc["r_info_sym"]
            sym = dynsym.get_symbol(sym_idx)
            if sym is None or not sym.name:
                continue
            addr = base + i * entry_size
            out[addr] = sym.name
    return out
