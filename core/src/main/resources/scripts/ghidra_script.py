# il2cppdumper - aplica o script.json no Ghidra (Jython ou PyGhidra).
#
# Uso: importe a lib (%LIBRARY%), deixe a analise rodar e execute este script
# no Script Manager. Ele pede o script.json.
#
# Nomeia os metodos (Classe$$Metodo) e poe a assinatura como comentario,
# e nomeia string literals e metadados usados no codigo.
# @category il2cppdumper

import json

from ghidra.program.model.symbol import SourceType

path = askFile("script.json do il2cppdumper", "Abrir").getAbsolutePath()
with open(path) as f:
    data = json.load(f)

base = currentProgram.getImageBase()
listing = currentProgram.getListing()
functions = currentProgram.getFunctionManager()


def addr(rva):
    return base.add(int(rva))


def clean(text):
    return "".join(c if c.isalnum() or c in "_$.:" else "_" for c in text)[:500]


def label(a, name):
    try:
        createLabel(a, clean(name), True, SourceType.USER_DEFINED)
    except Exception:
        pass


methods = data.get("ScriptMethod", [])
monitor.initialize(len(methods))
for m in methods:
    if monitor.isCancelled():
        break
    a = addr(m["Address"])
    func = functions.getFunctionAt(a)
    if func is None:
        func = createFunction(a, None)
    if func is not None:
        try:
            func.setName(clean(m["Name"]), SourceType.USER_DEFINED)
        except Exception:
            label(a, m["Name"])
    else:
        label(a, m["Name"])
    if m.get("Signature"):
        setPlateComment(a, m["Signature"])
    monitor.incrementProgress(1)

for s in data.get("ScriptString", []):
    a = addr(s["Address"])
    label(a, "StringLiteral_" + clean(s.get("Value", ""))[:60])
    setEOLComment(a, s.get("Value", "")[:500])

for m in data.get("ScriptMetadata", []) + data.get("ScriptMetadataMethod", []):
    a = addr(m["Address"])
    label(a, m["Name"])
    setEOLComment(a, m["Name"])

print("il2cppdumper: %d metodos aplicados" % len(methods))
