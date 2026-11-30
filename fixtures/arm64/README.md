# Fixtures arm64

Par de arquivos de um app IL2CPP arm64, enviado em 2026-11-30 para servir de
fixture aos testes byte a byte do modulo `core`.

Aponte os testes para a pasta `fixtures` deste repositorio:

```
./gradlew :core:test -Pil2cpp.fixtures="$PWD/fixtures"
# ou
IL2CPP_FIXTURES="$PWD/fixtures" ./gradlew :core:test
```

`TestData.path("arm64/libil2cpp.so")` resolve para `fixtures/arm64/libil2cpp.so`.

## Fatos medidos nos proprios arquivos

`libil2cpp.so` — 103516448 bytes. ELF64 LSB shared object, ARM aarch64,
dinamicamente ligado, stripped. BuildID sha1
`8e46aabb599126f8b4c968eddea0b14051509a26`. SONAME `libil2cpp.so`, flag
BIND_NOW. A secao dinamica lista como NEEDED: `libpairipcore.so`, `liblog.so`,
`libm.so`, `libdl.so`, `libc.so` — a dependencia de `libpairipcore.so` indica um
app empacotado com PairIP. Nenhuma string de versao do Unity no formato
`20xx.y.z` aparece no binario.
sha256 `66ddb13c84f67353614cdc05de331c615332b4999485721765b60019bd2274fd`

`global-metadata.dat` — 14586036 bytes. Os primeiros 4 bytes nao sao a sanity
`0xFAB11BAF` do IL2CPP: lidos em little-endian dao `0x91C707E5`, e o campo de
versao seguinte da `917362772`, que nao e uma versao de metadata valida. O
arquivo esta criptografado ou ofuscado no estado em que foi enviado.
sha256 `b012b7a672e7158713a4d5878158aa2bc2d9aff706c96d142dc8bae6c1751865`

## Nao medido

Build e nome do jogo, versao do Unity, versao real do metadata, e qual rotina do
`libpairipcore.so` descriptografa o header do metadata. Enquanto o header nao
for decifrado, os testes que esperam metadata em claro vao falhar nesta fixture.
