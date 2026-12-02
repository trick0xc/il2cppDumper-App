#!/usr/bin/env python3
# ff_decrypt.py
#
# Decripta o `global-metadata.dat` e a secao .rodata do `libil2cpp.so`
# do Free Fire, produzindo copias byte-identicas ao que o app Il2CppDumper
# emite no celular.
#
# Portado de:
#   core/src/main/kotlin/com/dhg0x/il2cpp/metadata/Metadata.kt
#   core/src/main/kotlin/com/dhg0x/il2cpp/protector/FFProtector.kt
#   core/src/main/kotlin/com/dhg0x/il2cpp/protector/Crc32Affine.kt
#
# Uso:
#   python3 ff_decrypt.py --metadata global-metadata.dat
#   python3 ff_decrypt.py --lib libil2cpp.so
#   python3 ff_decrypt.py --metadata global-metadata.dat --lib libil2cpp.so --out-dir out/
#
# Depende de pycryptodome para o AES da janela 0:
#   pip install pycryptodome

import argparse
import base64
import binascii
import struct
import sys
import zlib
from pathlib import Path

try:
    from Crypto.Cipher import AES  # pycryptodome
except ImportError:
    AES = None


# ---------------------------------------------------------------------------
# global-metadata.dat: XOR de 1 byte deduzido do magic 0xFAB11BAF.
# ---------------------------------------------------------------------------

SANITY_BYTES = bytes([0xAF, 0x1B, 0xB1, 0xFA])
MIN_METADATA_VERSION = 16
MAX_METADATA_VERSION = 31


def detect_metadata_key(blob):
    if len(blob) < 0x110:
        return 0
    k = blob[0] ^ SANITY_BYTES[0]
    if k == 0:
        return 0
    for i in range(4):
        if (blob[i] ^ SANITY_BYTES[i]) != k:
            return 0
    version = int.from_bytes(bytes(b ^ k for b in blob[4:8]), "little", signed=True)
    if not (MIN_METADATA_VERSION <= version <= MAX_METADATA_VERSION):
        return 0
    return k


def decrypt_metadata(blob):
    k = detect_metadata_key(blob)
    if k == 0:
        return blob, 0
    return bytes(b ^ k for b in blob), k


# ---------------------------------------------------------------------------
# libil2cpp.so .rodata: descritor + janelas AES/XOR permutadas.
# ---------------------------------------------------------------------------

MAGIC = 0x12345678
OBFUSCATION_CONSTANT = 0x4F

GROUP_SIZE = 8
FIRST_GROUP_INDEX = 2
WINDOW_SIZE = 0x4000
SLOT_STRIDE = 0x10000
FIRST_WINDOW_PHASE = 0x2000
SMALL_SECTION_LIMIT = 0x100000

KEY_BYTE_OFFSET = 0x186
ALGO_OFFSET = 0x188
KEY_BLOB_OFFSET = 0x1A8

MIN_KEY_BLOB_CHARS = 28
MAX_KEY_BLOB_CHARS = 64
MIN_KEY_MATERIAL_SIZE = 16
AES_KEY_SIZE = 16
BUILD_YEAR_PREFIX = 0x20
FALLBACK_XOR_KEY = 0x87

WINDOW0_CHUNK_SIZE = 0x800
WINDOW0_IV = bytes([2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17])

IDENTITY = (0, 1, 2, 3, 4, 5, 6, 7)
KNOWN_PERMUTATIONS = [
    (4, 0, 6, 2, 1, 3, 5, 7),
    (3, 4, 0, 2, 6, 1, 5, 7),
    IDENTITY,
]


def _u32(data, at):
    return struct.unpack_from("<I", data, at)[0]


def _read_name(data, at):
    out = []
    for k in range(16):
        if at + k >= len(data):
            return None
        b = data[at + k]
        if b == 0:
            break
        if b < 0x20 or b > 0x7E:
            return None
        out.append(chr(b))
    if len(out) < 2 or out[0] != ".":
        return None
    return "".join(out)


class Descriptor:
    __slots__ = ("file_position", "name", "offset", "virtual_address",
                 "size", "checksum", "first_load_file_size", "kind", "algo")

    def __init__(self, data, pos, name):
        self.file_position = pos
        self.name = name
        self.offset = _u32(data, pos + 0x14)
        self.virtual_address = _u32(data, pos + 0x18)
        self.size = _u32(data, pos + 0x1C)
        self.checksum = _u32(data, pos + 0x20)
        self.first_load_file_size = _u32(data, pos + 0x28)
        self.kind = _u32(data, pos + 0x2C)
        self.algo = _u32(data, pos + ALGO_OFFSET) if pos + ALGO_OFFSET + 4 <= len(data) else 0


def find_descriptor(data):
    i = 0
    n = len(data)
    while i + 0x34 <= n:
        if _u32(data, i) == MAGIC:
            name = _read_name(data, i + 4)
            if name is not None:
                offset = _u32(data, i + 0x14)
                size = _u32(data, i + 0x1C)
                if size != 0 and offset != 0 and offset + size <= n:
                    return Descriptor(data, i, name)
        i += 4
    return None


def read_key_blob(data, desc):
    at = desc.file_position + KEY_BLOB_OFFSET
    if at < 0 or at + MIN_KEY_BLOB_CHARS > len(data):
        return None
    chars = []
    i = at
    while i < len(data) and i < at + MAX_KEY_BLOB_CHARS:
        b = data[i]
        if b == 0:
            break
        if b < 0x20 or b > 0x7E:
            return None
        if b != 0x20:
            chars.append(chr(b))
        i += 1
    try:
        raw = bytearray(base64.b64decode("".join(chars)))
    except (ValueError, binascii.Error):
        return None
    if len(raw) < MIN_KEY_MATERIAL_SIZE:
        return None
    for j in range(len(raw)):
        raw[j] ^= OBFUSCATION_CONSTANT
    if raw[0] != BUILD_YEAR_PREFIX:
        return None
    return bytes(raw)


def key_from_descriptor_byte(data, desc):
    at = desc.file_position + KEY_BYTE_OFFSET
    if at < 0 or at >= len(data):
        return 0
    return data[at] ^ OBFUSCATION_CONSTANT


def enumerate_windows(section_start, section_end):
    w = (section_start & ~0xFFF) + FIRST_WINDOW_PHASE
    windows = []
    while w < section_end:
        windows.append(w)
        w += SLOT_STRIDE
    return windows


def most_frequent_byte(data, windows, end):
    hist = [0] * 256
    for at in windows:
        length = min(WINDOW_SIZE, end - at)
        chunk = data[at:at + length]
        for b in chunk:
            hist[b] += 1
    best = 0
    for i in range(1, 256):
        if hist[i] > hist[best]:
            best = i
    return best


def best_by_text_score(data, windows, end):
    sample = 512
    sources = [at for at in windows if at + sample <= end]
    best = 0
    best_score = -1
    for k in range(256):
        score = 0
        for base_at in sources:
            for i in range(sample):
                v = (data[base_at + i] ^ k) & 0xFF
                if v == 0:
                    score += 4
                elif 0x20 <= v <= 0x7E:
                    score += 1
        if score > best_score:
            best_score = score
            best = k
    return best


# ---------------------------------------------------------------------------
# CRC32 afim (porte do Crc32Affine.kt). Precisamos de crc32_combine porque a
# zlib do Python nao expoe isso. O algoritmo e o padrao da zlib.c.
# ---------------------------------------------------------------------------

_CRC32_POLY = 0xEDB88320


def _crc32_times(matrix, vector):
    s = 0
    v = vector
    i = 0
    while v:
        if v & 1:
            s ^= matrix[i]
        v >>= 1
        i += 1
    return s


def _crc32_square(target, source):
    for i in range(32):
        target[i] = _crc32_times(source, source[i])


def crc32_combine(first, second, second_length):
    if second_length <= 0:
        return first
    odd = [_CRC32_POLY] + [1 << (i - 1) for i in range(1, 32)]
    even = [0] * 32
    _crc32_square(even, odd)
    _crc32_square(odd, even)
    crc = first
    length = second_length
    while True:
        _crc32_square(even, odd)
        if length & 1:
            crc = _crc32_times(even, crc)
        length >>= 1
        if length == 0:
            break
        _crc32_square(odd, even)
        if length & 1:
            crc = _crc32_times(odd, crc)
        length >>= 1
        if length == 0:
            break
    return crc ^ second


def solve_permutation(data, out, windows, start, end, last_group_start, key, target):
    count = last_group_start - FIRST_GROUP_INDEX
    if count <= 0:
        return None
    n = len(windows)

    def length_of(index):
        at = windows[index]
        if index == n - 1:
            return end - at
        return min(WINDOW_SIZE, end - at)

    for k in range(count):
        length = length_of(FIRST_GROUP_INDEX + k)
        if length <= 0:
            return None
        group_base = FIRST_GROUP_INDEX + GROUP_SIZE * (k // GROUP_SIZE)
        for j in range(GROUP_SIZE):
            if group_base + j >= n:
                return None
            if windows[group_base + j] + length > end:
                return None

    total = end - start

    zero_cache = {}
    key_cache = {}

    def zero_crc(length):
        v = zero_cache.get(length)
        if v is None:
            v = zlib.crc32(b"\x00" * length)
            zero_cache[length] = v
        return v

    def key_crc(length):
        v = key_cache.get(length)
        if v is None:
            v = zlib.crc32(bytes([key]) * length)
            key_cache[length] = v
        return v

    base = zlib.crc32(bytes(out[start:start + total]))
    rests = [0] * count
    lens = [0] * count
    for k in range(count):
        at = windows[FIRST_GROUP_INDEX + k]
        length = length_of(FIRST_GROUP_INDEX + k)
        rests[k] = total - (at - start) - length
        lens[k] = length
        present = zlib.crc32(bytes(out[at:at + length])) ^ zero_crc(length)
        base ^= crc32_combine(present, 0, rests[k])

    aggregate = [[0] * GROUP_SIZE for _ in range(GROUP_SIZE)]
    for k in range(count):
        group_base = FIRST_GROUP_INDEX + GROUP_SIZE * (k // GROUP_SIZE)
        p = k % GROUP_SIZE
        for j in range(GROUP_SIZE):
            at = windows[group_base + j]
            term = zlib.crc32(bytes(data[at:at + lens[k]])) ^ key_crc(lens[k])
            aggregate[p][j] ^= crc32_combine(term, 0, rests[k])

    def evaluate(sigma):
        acc = base
        for p in range(GROUP_SIZE):
            acc ^= aggregate[p][sigma[p]]
        return acc

    for known in KNOWN_PERMUTATIONS:
        if evaluate(known) == target:
            source = ("identity, CRC32 verified"
                      if known is IDENTITY else "known table, CRC32 verified")
            return list(known), source

    sigma = [0] * GROUP_SIZE
    used = [False] * GROUP_SIZE

    def search(p, acc):
        if p == GROUP_SIZE:
            return acc == target
        for j in range(GROUP_SIZE):
            if used[j]:
                continue
            used[j] = True
            sigma[p] = j
            if search(p + 1, acc ^ aggregate[p][j]):
                return True
            used[j] = False
        return False

    if search(0, base):
        return list(sigma), "solved from CRC32"
    return None


def decrypt_window0(src, dst, offset, length, seed):
    if length < WINDOW0_CHUNK_SIZE or offset + length > len(src):
        return False
    material = f"{seed:08x}{seed:08x}".encode("ascii")
    if len(material) != AES_KEY_SIZE:
        return False
    if AES is None:
        raise RuntimeError(
            "pycryptodome e obrigatorio para decriptar a janela 0: "
            "pip install pycryptodome")
    try:
        off = 0
        while off + WINDOW0_CHUNK_SIZE <= length:
            cipher = AES.new(material, AES.MODE_CBC, WINDOW0_IV)
            block = bytes(src[offset + off:offset + off + WINDOW0_CHUNK_SIZE])
            plain = cipher.decrypt(block)
            dst[offset + off:offset + off + WINDOW0_CHUNK_SIZE] = plain
            off += WINDOW0_CHUNK_SIZE
        return True
    except Exception:
        return False


def decrypt_library(data):
    desc = find_descriptor(data)
    if desc is None:
        return bytes(data), None

    start = desc.offset
    end = start + desc.size
    windows = enumerate_windows(start, end)
    n = len(windows)
    if n == 0:
        return bytes(data), {"descriptor": desc, "status": "no windows"}

    dominant = most_frequent_byte(data, windows, end)
    blob = read_key_blob(data, desc)
    from_byte = key_from_descriptor_byte(data, desc)
    from_blob = blob[13] if blob is not None else 0

    if from_byte != 0 and from_byte == from_blob:
        key_source = "descriptor"
        selected = from_byte
    elif from_byte != 0 and from_byte == dominant:
        key_source = "descriptor + histogram"
        selected = from_byte
    elif from_blob != 0 and from_blob == dominant:
        key_source = "key blob + histogram"
        selected = from_blob
    elif dominant != 0 and best_by_text_score(data, windows, end) == dominant:
        key_source = "histogram"
        selected = dominant
    else:
        raise RuntimeError("as fontes nao concordaram em uma chave XOR para .rodata")

    key = selected if selected else FALLBACK_XOR_KEY

    out = bytearray(data)
    aes_seed = 0
    window0_method = "not attempted"
    sigma = list(IDENTITY)
    sigma_source = "identity"
    recovered = 0
    skipped = 0

    if desc.size < SMALL_SECTION_LIMIT:
        # Secao pequena: XOR puro da primeira janela ate o fim.
        for i in range(windows[0], end):
            out[i] = data[i] ^ key
        recovered = n
        window0_method = "n/a (small section, plain XOR)"
        sigma_source = "n/a (small section)"
    else:
        # Janela 0: AES-128-CBC, chave derivada do seed de 32 bits do blob.
        w0 = windows[0]
        w0_len = min(WINDOW_SIZE, end - w0)
        seed = 0
        if blob is not None:
            seed = (blob[12] << 24) | (blob[13] << 16) | (blob[14] << 8) | blob[15]
        if seed != 0 and decrypt_window0(data, out, w0, w0_len, seed):
            aes_seed = seed
            window0_method = "AES-128-CBC"
            recovered += 1
        else:
            window0_method = "failed"
            skipped += 1

        last_group_start = FIRST_GROUP_INDEX + GROUP_SIZE * ((n - FIRST_GROUP_INDEX) // GROUP_SIZE)

        def window_length(index):
            at = windows[index]
            if index == n - 1:
                return end - at
            return min(WINDOW_SIZE, end - at)

        # Janelas fora da faixa permutada (indice 1 e qualquer cauda apos o
        # ultimo grupo completo): XOR direto com a chave.
        for index in range(1, n):
            if FIRST_GROUP_INDEX <= index < last_group_start:
                continue
            dst = windows[index]
            length = window_length(index)
            if length <= 0:
                skipped += 1
                continue
            for i in range(length):
                out[dst + i] = data[dst + i] ^ key
            recovered += 1

        # Permutacao: tenta a tabela conhecida; se nao fecha, resolve via CRC32.
        solved = solve_permutation(
            data, out, windows, start, end, last_group_start, key, desc.checksum
        )
        if solved is not None:
            sigma, sigma_source = solved
        elif desc.algo != 2:
            sigma = list(KNOWN_PERMUTATIONS[0])
            sigma_source = "fallback table"
        else:
            sigma_source = "identity (algo 2)"

        # Aplica sigma em cada grupo de 8 janelas, XORando com a chave.
        index = FIRST_GROUP_INDEX
        while index < last_group_start:
            group_end = min(index + GROUP_SIZE, last_group_start)
            members = group_end - index

            # Snapshot do grupo em ciphertext para nao sobrescrever uma origem
            # antes de ela ser consumida.
            scratch = [None] * GROUP_SIZE
            for p in range(members):
                src_index = index + sigma[p]
                if src_index >= n:
                    continue
                length = window_length(index + p)
                at = windows[src_index]
                if length > 0 and at + length <= end:
                    scratch[p] = data[at:at + length]

            for p in range(members):
                member = index + p
                src_index = index + sigma[p]
                length = window_length(member)
                at = windows[src_index] if src_index < n else -1
                if length <= 0 or at < start or at + length > end or scratch[p] is None:
                    skipped += 1
                else:
                    dst = windows[member]
                    for i in range(length):
                        out[dst + i] = scratch[p][i] ^ key
                    recovered += 1
            index = group_end

    actual_crc = zlib.crc32(bytes(out[start:end]))
    info = {
        "descriptor": desc,
        "key": key,
        "key_source": key_source,
        "aes_seed": aes_seed,
        "window0_method": window0_method,
        "permutation": sigma,
        "permutation_source": sigma_source,
        "windows_total": n,
        "windows_recovered": recovered,
        "windows_skipped": skipped,
        "expected_crc": desc.checksum,
        "actual_crc": actual_crc,
        "checksum_verified": actual_crc == desc.checksum,
    }
    return bytes(out), info


# ---------------------------------------------------------------------------
# CLI
# ---------------------------------------------------------------------------

def main(argv):
    ap = argparse.ArgumentParser(
        description="Decripta global-metadata.dat e .rodata do libil2cpp.so (Free Fire)."
    )
    ap.add_argument("--metadata", help="caminho do global-metadata.dat")
    ap.add_argument("--lib", help="caminho do libil2cpp.so")
    ap.add_argument("--out-dir", default=".", help="pasta de saida (padrao: .)")
    args = ap.parse_args(argv)

    if not args.metadata and not args.lib:
        ap.error("informe --metadata e/ou --lib")

    out_dir = Path(args.out_dir)
    out_dir.mkdir(parents=True, exist_ok=True)

    if args.metadata:
        blob = Path(args.metadata).read_bytes()
        plain, k = decrypt_metadata(blob)
        dst = out_dir / "global-metadata.dec.dat"
        dst.write_bytes(plain)
        if k == 0:
            print(f"metadata: ja em claro -> {dst}")
        else:
            print(f"metadata: XOR 0x{k:02X} -> {dst}")

    if args.lib:
        data = Path(args.lib).read_bytes()
        out, info = decrypt_library(data)
        dst = out_dir / "libil2cpp.dec.so"
        dst.write_bytes(out)
        if info is None:
            print(f"library: sem descritor, copia -> {dst}")
        else:
            d = info["descriptor"]
            print(f"library: secao {d.name} offset=0x{d.offset:x} size=0x{d.size:x}")
            seed_part = f" seed=0x{info['aes_seed']:08x}" if info["aes_seed"] else ""
            print(f"         chave=0x{info['key']:02X} ({info['key_source']}), "
                  f"janela 0 via {info['window0_method']}{seed_part}")
            print(f"         permutacao {info['permutation']} ({info['permutation_source']})")
            print(f"         janelas {info['windows_recovered']}/{info['windows_total']}"
                  f" (puladas {info['windows_skipped']})")
            tag = "OK" if info["checksum_verified"] else "DIVERGE"
            print(f"         CRC32 0x{info['actual_crc']:08X} vs descritor "
                  f"0x{info['expected_crc']:08X}  [{tag}]")
            print(f"         -> {dst}")
            if not info["checksum_verified"]:
                print("         !! dump pode estar parcial; use dump de memoria.")

    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
