# Pasta `free` — arquivos manuais de dump

Esta pasta é para quem quer dumpar um jogo **sem ele estar instalado**, fornecendo
os arquivos à mão (modo "Arquivos" / Manual do il2cppDumper-App).

## Estrutura

```
free/
  lib/          <- coloque a biblioteca IL2CPP aqui (ex: libil2cpp.so, libUE4.so, libunity.so)
  metadata/     <- coloque o metadata aqui (ex: global-metadata.dat)
```

## Como usar no app

1. Abra o il2cppDumper-App e vá na tela **"Dumpar arquivos"** (ícone de pasta).
2. Escolha a **biblioteca** (lib) e o **metadata** (global-metadata.dat).
3. O app copia cada um para o armazenamento privado (`filesDir/manual/lib` e
   `filesDir/manual/meta`) e, a partir daí, faz o dump normalmente.
4. Você também pode informar `CodeRegistration` e `MetadataRegistration` manualmente,
   se o app não conseguir localizá-los sozinho.

## O que o app gera no outputDir

Quando o dump termina, a pasta de saída contém:

- `dump.cs` — C# decompilado
- `il2cpp.h` — cabeçalho C/C++ com offsets
- `script.json` / `stringliteral.json` — dados para scripts (IDA, Ghidra, Frida)
- `DummyDll/` — assemblies do dummy DLL (se habilitado)
- `dump.log` — log do processo de dump

O zip do resultado pode ser salvo em qualquer lugar que o Android deixar, incluindo
`/storage/emulated/0/Download/` (usa o seletor "Salvar como" do sistema).

## Observação

Os arquivos reais desta pasta (`free/lib/libil2cpp.so` e
`free/metadata/global-metadata.dat`) são um par de exemplo (Free Fire) em Git LFS;
você também pode substituí-los pelos seus.
