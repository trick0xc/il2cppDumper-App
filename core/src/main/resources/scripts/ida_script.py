# il2cppdumper - aplica o script.json no IDA (7.4+, 8.x, 9.x, IDAPython 3).
#
# Uso: abra a lib (%LIBRARY%) no IDA, espere a analise inicial e rode
# File > Script file... com este arquivo. Ele procura o script.json na mesma
# pasta; se nao achar, pergunta onde esta.
#
#  - nomeia os metodos (Classe$$Metodo) e poe a assinatura como comentario;
#  - nomeia string literals, TypeInfo, MethodInfo e metadados usados no codigo;
#  - com APLICAR_TIPOS = True e o il2cpp.h na pasta, aplica tambem os tipos
#    das funcoes (mais lento).

import json
import os

import ida_auto
import ida_bytes
import ida_funcs
import ida_kernwin
import ida_name
import idaapi
import idc

APLICAR_TIPOS = False

here = os.path.dirname(os.path.abspath(__file__)) if "__file__" in globals() else os.getcwd()
path = os.path.join(here, "script.json")
if not os.path.exists(path):
    path = ida_kernwin.ask_file(False, "script.json", "Escolha o script.json")
if not path:
    raise SystemExit("script.json nao escolhido")

with open(path, "rb") as f:
    data = json.load(f)

base = idaapi.get_imagebase()
FLAGS = ida_name.SN_NOWARN | ida_name.SN_NOCHECK | ida_name.SN_FORCE


def ea(rva):
    return base + int(rva)


def set_name(addr, text):
    ida_name.set_name(addr, text, FLAGS)


def clean(text):
    return "".join(c if c.isalnum() or c in "_$.:" else "_" for c in text)[:500]


if APLICAR_TIPOS:
    header = os.path.join(here, "il2cpp.h")
    if os.path.exists(header):
        print("[il2cppdumper] importando il2cpp.h (pode demorar)...")
        idc.parse_decls(header, idc.PT_FILE)

methods = data.get("ScriptMethod", [])
print("[il2cppdumper] %d metodos" % len(methods))
for i, m in enumerate(methods):
    addr = ea(m["Address"])
    ida_funcs.add_func(addr)
    set_name(addr, clean(m["Name"]))
    sig = m.get("Signature")
    if sig:
        idc.set_func_cmt(addr, sig, 1)
        if APLICAR_TIPOS:
            idc.SetType(addr, sig)
    if i % 20000 == 0:
        ida_kernwin.replace_wait_box("metodos %d/%d" % (i, len(methods)))

for s in data.get("ScriptString", []):
    addr = ea(s["Address"])
    value = s.get("Value", "")
    set_name(addr, "StringLiteral_" + clean(value)[:60])
    idc.set_cmt(addr, value[:500], 1)

for m in data.get("ScriptMetadata", []):
    addr = ea(m["Address"])
    set_name(addr, clean(m["Name"]))
    idc.set_cmt(addr, m["Name"], 1)
    if APLICAR_TIPOS and m.get("Signature"):
        idc.SetType(addr, m["Signature"])

for m in data.get("ScriptMetadataMethod", []):
    addr = ea(m["Address"])
    set_name(addr, clean(m["Name"]))
    idc.set_cmt(addr, m["Name"], 1)

for addr in data.get("Addresses", []):
    ida_funcs.add_func(ea(addr))

ida_kernwin.hide_wait_box()
print("[il2cppdumper] pronto")
