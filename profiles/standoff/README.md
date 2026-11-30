# Perfis do Standoff 2

O app baixa daqui (branch `main`) os arquivos listados em `index.txt`, no máximo a cada 12 horas.
Assim um perfil novo chega sem precisar atualizar o app.

Cada perfil é o JSON que o próprio app grava em `standoff_profile.json` na pasta de saída do dump.
Quando o jogo atualiza e nenhum perfil serve, o app deduz o layout sozinho e grava esse arquivo.
Para publicar o perfil para todo mundo:

1. Copie o `standoff_profile.json` para esta pasta com um nome descritivo (ex.: `standoff2-0.33.0.json`).
2. Acrescente o nome em `index.txt`.

Um perfil que não fecha com o metadata do jogo é simplesmente pulado: não gera dump errado.
