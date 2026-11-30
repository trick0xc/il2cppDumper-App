#!/usr/bin/env python3
"""
Regenerates core/src/test/resources/arm64/a64-corpus.txt, the reference the
A64Decoder tests compare against.

Needs `aarch64-linux-gnu-as` (binutils-aarch64-linux-gnu) and `llvm-objdump`
(LLVM 18). Two sources of words:

  1. hand_written.s: one or more examples of every form the decoder covers,
     written as a compiler would emit them;
  2. random words drawn from each encoding class the decoder handles (fixed
     opcode bits, random operand bits, fixed seed), so operand fields and
     unallocated corners get exercised far beyond what one would write by hand.

The text kept is llvm-objdump's, minus the `<symbol>` after branch targets and
the `// =...` comments, with the tab after the mnemonic turned into a space.

Usage: gen_corpus.py <output file>
"""
import os
import random
import re
import subprocess
import sys
import tempfile

BASE = 0x1000000  # load address used for the objdump (exercises ADRP page math)

HERE = os.path.dirname(os.path.abspath(__file__))

# (name, fixed mask, fixed value, count)
TEMPLATES = [
    ("pcrel", 0x1F000000, 0x10000000, 150),
    ("addsub_imm", 0x1F800000, 0x11000000, 250),
    ("logical_imm", 0x1F800000, 0x12000000, 300),
    ("move_wide", 0x1F800000, 0x12800000, 250),
    ("bitfield", 0x1F800000, 0x13000000, 400),
    ("extract", 0x1F800000, 0x13800000, 120),
    ("b_bl", 0x7C000000, 0x14000000, 120),
    ("cbz", 0x7E000000, 0x34000000, 100),
    ("tbz", 0x7E000000, 0x36000000, 100),
    ("bcond", 0xFF000010, 0x54000000, 100),
    ("exception", 0xFF00001C, 0xD4000000, 80),
    ("hint", 0xFFFFF01F, 0xD503201F, 80),
    ("barrier", 0xFFFFF01F, 0xD503301F, 60),
    ("ld_literal", 0x3B000000, 0x18000000, 150),
    ("ld_pair", 0x3A000000, 0x28000000, 400),
    ("ld_imm9", 0x3B200000, 0x38000000, 400),
    ("ld_regoff", 0x3B200C00, 0x38200800, 300),
    ("ld_uimm", 0x3B000000, 0x39000000, 400),
    ("atomic", 0x3F200C00, 0x38200000, 300),
    ("cas", 0x3FA07C00, 0x08A07C00, 100),
    ("logical_reg", 0x1F000000, 0x0A000000, 300),
    ("addsub_shift", 0x1F200000, 0x0B000000, 250),
    ("addsub_ext", 0x1F200000, 0x0B200000, 250),
    ("carry", 0x1FE0FC00, 0x1A000000, 60),
    ("ccmp", 0x1FE00000, 0x1A400000, 120),
    ("csel", 0x1FE00000, 0x1A800000, 300),
    ("dp3", 0x1F000000, 0x1B000000, 250),
    ("fp_scalar", 0xFF200000, 0x1E200000, 500),
    ("fp_3src", 0xFF000000, 0x1F000000, 100),
    ("fp_int", 0x7F20FC00, 0x1E200000, 300),
    ("fp_fixed", 0x7F200000, 0x1E000000, 150),
    ("simd_modimm", 0x9FF80400, 0x0F000400, 250),
    ("simd_logical", 0x9F20FC00, 0x0E201C00, 120),
    ("simd_copy", 0x9FE08400, 0x0E000400, 250),
]

DP2_OPCODES = [0b000010, 0b000011, 0b001000, 0b001001, 0b001010, 0b001011]
DP1_OPCODES = [0, 1, 2, 3, 4, 5]
# (op0, op1, CRn, CRm, op2) of the system registers the decoder names
SYSREGS = [(3, 3, 13, 0, 2), (3, 3, 13, 0, 3), (3, 3, 4, 2, 0), (3, 3, 4, 4, 0),
           (3, 3, 4, 4, 1), (3, 3, 14, 0, 0), (3, 3, 14, 0, 2)]


def special_words(rng):
    words = []
    for _ in range(60):  # data processing, two source
        sf = rng.randint(0, 1)
        op = rng.choice(DP2_OPCODES)
        words.append((sf << 31) | 0x1AC00000 | (rng.randrange(32) << 16) | (op << 10) |
                     (rng.randrange(32) << 5) | rng.randrange(32))
    for _ in range(40):  # data processing, one source
        sf = rng.randint(0, 1)
        op = rng.choice(DP1_OPCODES)
        words.append((sf << 31) | 0x5AC00000 | (op << 10) | (rng.randrange(32) << 5) | rng.randrange(32))
    for _ in range(30):  # mrs / msr on the named registers
        op0, op1, crn, crm, op2 = rng.choice(SYSREGS)
        load = rng.randint(0, 1)
        key = (op0 - 2) << 19 | op1 << 16 | crn << 12 | crm << 8 | op2 << 5
        words.append(0xD5100000 | (load << 21) | (1 << 20) | key | rng.randrange(31))
    for rn in [0, 1, 8, 16, 17, 30]:  # br, blr, ret
        for base in (0xD61F0000, 0xD63F0000, 0xD65F0000):
            words.append(base | (rn << 5))
    for _ in range(120):  # exclusives and ordered, valid shapes only
        size = rng.randrange(4)
        kind = rng.randrange(6)
        rn = rng.randrange(32)
        rt = rng.randrange(32)
        rs = rng.randrange(32)
        rt2 = rng.randrange(32)
        o0 = rng.randint(0, 1)
        base = (size << 30) | 0x08000000 | (rn << 5) | rt | (o0 << 15)
        if kind == 0:    # stxr / stlxr
            words.append(base | (rs << 16) | (31 << 10))
        elif kind == 1:  # ldxr / ldaxr
            words.append(base | (1 << 22) | (31 << 16) | (31 << 10))
        elif kind == 2:  # stlr / stllr
            words.append(base | (1 << 23) | (31 << 16) | (31 << 10))
        elif kind == 3:  # ldar / ldlar
            words.append(base | (1 << 23) | (1 << 22) | (31 << 16) | (31 << 10))
        elif kind == 4 and size >= 2:  # stxp
            words.append(base | (1 << 21) | (rs << 16) | (rt2 << 10))
        elif kind == 5 and size >= 2:  # ldxp
            words.append(base | (1 << 22) | (1 << 21) | (31 << 16) | (rt2 << 10))
    return words


def random_words():
    rng = random.Random(0xA64)
    words = []
    for _name, mask, value, count in TEMPLATES:
        for _ in range(count):
            words.append((rng.getrandbits(32) & ~mask & 0xFFFFFFFF) | value)
    words.extend(special_words(rng))
    return words


def run(cmd):
    return subprocess.run(cmd, check=True, capture_output=True, text=True).stdout


LINE = re.compile(r"^\s*([0-9a-f]+):\s+([0-9a-f]{8})\s+(.*)$")


def disassemble(source_text, workdir, name):
    src = os.path.join(workdir, name + ".s")
    obj = os.path.join(workdir, name + ".o")
    with open(src, "w") as f:
        f.write(source_text)
    run(["aarch64-linux-gnu-as", "-march=armv8.5-a+fp16+rcpc+sme", src, "-o", obj])
    out = run(["llvm-objdump", "-d", "--adjust-vma=0x%x" % BASE, obj])
    rows = []
    for line in out.splitlines():
        m = LINE.match(line)
        if not m:
            continue
        address, word, text = m.groups()
        text = re.sub(r"\s*//.*$", "", text)
        if text.strip() != "<unknown>":
            text = re.sub(r"\s+<[^>]*>$", "", text)
        text = text.strip().replace("\t", " ")
        text = re.sub(r" +", " ", text)
        rows.append((int(address, 16), int(word, 16), text))
    return rows


def main():
    output = sys.argv[1]
    with open(os.path.join(HERE, "hand_written.s")) as f:
        hand = f.read()
    words = random_words()
    random_source = ".text\n" + "".join(".inst 0x%08x\n" % w for w in words)
    with tempfile.TemporaryDirectory() as workdir:
        rows = disassemble(hand, workdir, "hand") + disassemble(random_source, workdir, "random")
    with open(output, "w") as f:
        f.write("# address word llvm-objdump-18 text; generated by tools/a64corpus/gen_corpus.py\n")
        for address, word, text in rows:
            f.write("%x\t%08x\t%s\n" % (address, word, text))
    print("%d rows" % len(rows))


if __name__ == "__main__":
    main()
