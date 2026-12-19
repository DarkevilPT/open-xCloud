<p align="center"><img src="assets/logo.png" alt="open-xCloud" width="360"></p>

<h1 align="center">open-xCloud</h1>

<p align="center"><b>Xbox Cloud Gaming, nativo no Android.</b> Sem WebView, sem browser, sem elemento
de vídeo do Chromium — apenas os serviços da Xbox, WebRTC, o descodificador de hardware do
dispositivo e um comando.</p>

<p align="center">
  <a href="https://github.com/DarkevilPT/open-xCloud/releases/latest"><img src="https://img.shields.io/github/v/release/DarkevilPT/open-xCloud?label=download&style=for-the-badge&color=107C10" alt="Última versão"></a>
  <img src="https://img.shields.io/badge/Android-11%2B-3DDC84?style=for-the-badge" alt="Android 11+">
  <img src="https://img.shields.io/badge/licen%C3%A7a-MIT-0F62FE?style=for-the-badge" alt="Licença MIT">
  <img src="https://img.shields.io/badge/estado-em%20desenvolvimento-E8A33D?style=for-the-badge" alt="Em desenvolvimento">
</p>

<p align="center"><a href="README.md">🇬🇧 Read in English</a></p>

---

O open-xCloud fala diretamente com os serviços da Xbox, abre o stream por WebRTC, descodifica-o no
descodificador de hardware do dispositivo e envia o input do comando pelo canal binário do xCloud.
Inicias sessão uma vez com um código da Microsoft, navegas na tua biblioteca na nuvem, carregas em
Jogar e jogas com um comando, teclado e rato, ou com os controlos no ecrã.

<p align="center"><img src="docs/media/session-menu.png" alt="Menu de sessão sobre um jogo a correr" width="820"></p>

## A história breve

> A app Xbox no Android não permite cloud gaming. Só faz streaming da tua própria consola.
>
> Mas se abrires `xbox.com` no browser, o cloud gaming funciona.

É essa lacuna que este projeto fecha. O open-xCloud dá à experiência do browser uma casa nativa no
Android: a mesma biblioteca na nuvem, os mesmos jogos, a mesma conta — sem um separador de browser,
sem um Chromebook ou um PC pelo meio.

**Quanto custa, em termos simples.** O nível gratuito da Xbox permite jogar alguns jogos free-to-play
na nuvem em sessões curtas com anúncios, cerca de 30 minutos de cada vez. Para sessões mais longas e
o catálogo completo é preciso o Xbox Game Pass Ultimate, à volta de $11 por mês no momento em que isto
foi escrito — os preços mudam, por isso confirma o valor atual na Microsoft antes de subscrever.
**O open-xCloud em si é gratuito e será sempre:** não tem anúncios, não faz tracking, não tem compras
e nunca te pede dinheiro por nada. A subscrição, se a quiseres ter, é um assunto entre ti e a
Microsoft.

## Instalação

1. Descarrega o APK da [última versão](https://github.com/DarkevilPT/open-xCloud/releases/latest).
2. Autoriza o browser ou o gestor de ficheiros a instalar apps desconhecidas e abre o APK.
3. Abre o open-xCloud e inicia sessão com a tua conta Microsoft (ver [Como iniciar sessão](#como-iniciar-sessão)).

A app atualiza-se a si própria: **Definições › Atualizar app** oferece o canal **estável** (versões
lançadas e testadas) e o canal **beta** (a compilação de debug mais recente no GitHub). Descarrega o
APK e entrega-o ao instalador do Android, portanto a confirmação do sistema continua a aparecer.

Todas as versões são assinadas com a mesma chave do projeto, por isso uma versão nova instala-se
**por cima da anterior**: a sessão, os favoritos, as definições e o layout dos controlos no ecrã
mantêm-se e não há passo de desinstalação. (As versões até à 0.9.0 usaram chaves de debug
descartáveis, portanto essa primeira atualização ainda pede uma desinstalação manual. Da 0.9.1 em
diante, as atualizações são no lugar.)

Se o Android recusar uma atualização, o ecrã Atualizar app verifica a chave da assinatura do download
antes de abrir o instalador e diz o motivo, em vez de falhar em silêncio, com um botão que remove o
pacote antigo.

## Funcionalidades

- **Painel primeiro.** A app abre diretamente no shell da biblioteca; iniciar sessão é um botão na
  barra superior, e uma sessão guardada é restaurada em silêncio, em segundo plano.
- **Início de sessão sem página de browser embutida.** O fluxo de código de dispositivo da Microsoft:
  a app mostra um código, aprovas num telemóvel ou computador qualquer, e ela inicia sessão sozinha e
  sincroniza a biblioteca. O ecrã do código tem Copiar código e Abrir página de login, e o polling
  começa no segundo seguinte ao aparecimento do código.
- **Rede resiliente.** Os pedidos recorrem a DNS-over-HTTPS quando o DNS do operador falha, e as
  falhas transitórias durante o início de sessão são repetidas em vez de abortar o fluxo.
- **O catálogo inteiro, com ou sem sessão.** Sem sessão iniciada, a biblioteca é a prateleira pública
  da Game Pass na nuvem (300+ jogos, cada um com o seu id de xCloud). Depois de iniciares sessão, a
  lista de jogos do serviço de sessão é juntada, por isso tudo o que a tua conta pode transmitir —
  incluindo títulos que a prateleira pública não tem — aparece também, com os teus jogos recentes
  primeiro.
- **Arte de capa** em cache com pouco peso em memória, pesquisa, filtros e favoritos locais, com os
  jogos que a conta não pode iniciar esbatidos em vez de escondidos.
- **Streaming nativo.** O `libwebrtc` desenha diretamente num `SurfaceView` através de um
  descodificador de hardware `MediaCodec`, com flags de baixa latência e hooks do fabricante quando o
  dispositivo os oferece — sem elemento `<video>` do Chromium no caminho.
- **Input nativo.** Os eventos de tecla e de movimento do Android são serializados no DataChannel
  binário little-endian do xCloud, com deadzone interno configurável e vibração através do
  vibrador. `Select + Start` mostra ou esconde a sobreposição em sessão.
- **Telemetria ao vivo.** Codec negociado (lido da resposta SDP), nome do descodificador, indicador
  de baixa latência, resolução, tempo de descodificação, FPS, ping, bitrate e perda de frames.
- **Uma sessão que ocupa o ecrã.** As barras de estado e de navegação escondem-se enquanto jogas, e a
  pílula da sessão oferece estatísticas, Ajustar / Esticar / Preencher, controlos no ecrã e sair sem
  nunca abandonar o stream.
- **Definições que funcionam.** Conta e atualizações primeiro, depois idioma, loja, qualidade do
  stream, região, estatísticas, vibração, deadzone dos analógicos e ajuste de ecrã — em menus
  dropdown, em 28 idiomas que o catálogo também oferece, escolhidos a partir do idioma do dispositivo
  no primeiro arranque. Nenhum ecrã volta a inglês a meio da página.
- **Três temas.** Definições › Tema mantém o shell azul-escuro original como **Clássico**, passa a
  app inteira a **Vidro líquido** — películas translúcidas, contornos suaves, um céu noturno com cor e
  fundo desfocado atrás de cada sobreposição no Android 12+ — ou a **Material You**, com superfícies
  e acentos tirados do teu wallpaper no Android 12+ e da base escura do Material 3 no Android 11.
- **Painel.** Separadores de secção (todos os jogos, jogados recentemente, favoritos) numa pílula no
  topo com pesquisa, conta e definições ao lado — texto em horizontal, ícones de casa e de biblioteca
  ao estilo Xbox em vertical, onde os nomes seriam cortados — uma parede de capas quadradas num céu
  noturno com o nome dentro da moldura, a marca e o ponto de ligação em baixo à esquerda, e glifos do
  comando que funcionam também como atalhos táteis em baixo à direita.
- **Menu atrás da marca.** Toca na marca para ver o teu gamertag e nível, Tornar predefinido,
  Definições e Fechar app. Faz pressão longa numa capa para Jogar e Adicionar ou Remover favorito.
- **Controlos no ecrã, com o layout de um comando Xbox.** Gatilhos e ombros nos cantos, D-pad e
  analógico esquerdo, ABXY e analógico direito, L3/R3, View/Menu e um comando no topo que arruma o
  painel. O tamanho e a opacidade são definições, e Editar controlos abre um editor onde cada
  controlo é arrastado para o seu lugar e dimensionado com − / +; Repor devolve o predefinido.
  Desligados por predefinição.
- **Diagnósticos.** Dispositivo, idioma, definições, hosts, tempos e um registo de eventos com
  data e hora, partilhável como ficheiro de texto a partir das Definições.
- **Telemóveis, tablets e TV.** Grelha de capas responsiva, sem bloqueio de orientação fora do
  stream, respeitando as barras do sistema, com entrada e banner leanback.

## Ecrãs

| Em sessão | O menu da sessão |
| --- | --- |
| ![Jogo com o painel de controlos no ecrã](docs/media/session-gameplay.png) | ![Menu da sessão com ajuste e controlos](docs/media/session-menu.png) |

O clipe abaixo é de uma sessão real num telemóvel, não é uma maquete.

<p align="center"><img src="docs/media/screen-fit.gif" alt="Uma sessão gravada a mostrar o painel de controlos e o menu de ajuste" width="820"></p>

## Problemas conhecidos

> **Isto está em desenvolvimento.** O open-xCloud é um cliente de hobby que cresce a partir do que
> realmente falha em dispositivos reais. Conta com arestas entre versões.

- **Ajuste de imagem e tamanhos de ecrã.** A forma como um stream se mapeia nos diferentes formatos
  de telemóvel, tablet e TV ainda está a ser afinada. Um dispositivo pode ficar com barras, cortar
  ligeiramente, ou precisar de escolher **Ajustar**, **Esticar** ou **Preencher** à mão no menu da
  sessão para ficar correto; rodar o ecrã a meio da sessão ou arrancar num painel invulgar pode deixar
  a imagem com a forma errada até a sessão reiniciar. O clipe em [Ecrãs](#ecrãs) mostra isto a ser
  trabalhado num telemóvel.
- **Os descodificadores de hardware variam.** A negociação de codec e resolução depende do
  descodificador do dispositivo (alguns anunciam HEVC e depois recusam 1080p). A app recorre a H.264,
  mas um descodificador teimoso pode precisar de um segundo Jogar.
- **Assinatura.** As versões são assinadas com uma única chave do projeto para que as atualizações se
  instalem no lugar. Uma versão de outra assinatura não pode ser instalada por cima desta, e o ecrã
  Atualizar app diz isso mesmo.
- **As atualizações precisam do GitHub.** O atualizador da app chama a API do GitHub. Em redes que a
  bloqueiem, o ecrã de atualização reporta a falha em vez de ficar pendurado, e o APK pode sempre ser
  instalado à mão.
- **Nem todos os jogos se comportam.** Alguns jogos mostram o seu próprio convite da Xbox Guide ou
  exigem um layout de input específico; reporta o título com os diagnósticos.

Encontraste outra coisa? Abre uma [issue](https://github.com/DarkevilPT/open-xCloud/issues) com o
modelo do dispositivo, a versão do Android e o texto dos diagnósticos de **Definições › Diagnósticos
› Partilhar diagnóstico**.

## Aviso

O open-xCloud é **gratuito e open source sob a [licença MIT](LICENSE)**. Qualquer pessoa pode usá-lo,
fazer fork, alterá-lo, desmontá-lo, lançar a sua própria versão ou abusar dele como quiser — é para
isso que a licença serve. Se fizeres fork, mantém o `LICENSE` e o `NOTICE` para que o trabalho de quem
veio antes de ti seja creditado.

É um **cliente não oficial**: sem qualquer afiliação, aval ou patrocínio da Microsoft ou da Xbox.
Inicias sessão com a tua própria conta Microsoft e jogas o que a tua própria subscrição inclui; nada
aqui dá acesso a jogos que não tens ou a uma subscrição que não pagas. Usá-lo contra os serviços da
Xbox é uma decisão e uma responsabilidade tuas — os autores não dão garantia de qualquer tipo, e os
termos de serviço da Microsoft continuam a aplicar-se à tua conta.

## Requisitos

- Android 11 (API 30) ou mais recente, `arm64-v8a` e/ou `armeabi-v7a`.
- Uma conta Xbox Game Pass Ultimate para os jogos na nuvem.
- Um comando (Bluetooth ou USB) é recomendado; um layout tátil também funciona.

## Compilar

```bash
./gradlew :app:assembleDebug
```

O APK fica em `app/build/outputs/apk/debug/app-debug.apk`. Requer JDK 17, Android SDK
`platforms;android-34` e `build-tools;34.0.0`.

```bash
./gradlew testDebugUnitTest     # serialização de input, SDP, filtros da biblioteca
./gradlew assembleDebug -Pabi=armeabi-v7a   # build de uma só ABI para dispositivos 32 bits
```

## Como iniciar sessão

1. Abre a app — aparece o shell da biblioteca. Toca em **Entrar** na barra superior.
2. Toca em **Abrir página de login**, inicia sessão e introduz o código mostrado na app (ou toca em
   **Copiar código**).
3. Volta ao open-xCloud — ele deteta a aprovação, inicia sessão e carrega a tua biblioteca.

## Versões e canais de atualização

O atualizador da app lê as releases do GitHub deste repositório, por isso as flags da release são o
contrato:

| Canal | GitHub | Tag |
| --- | --- | --- |
| Estável | uma release publicada **sem** a flag de pré-lançamento, com o APK testado | `vX.Y.Z` |
| Beta | a release publicada mais recente, pré-lançamentos incluídos | `vX.Y.Z-beta` |

```bash
# beta: uma compilação para experimentar no telemóvel
gh release create v0.9.2-beta ./open-xCloud-0.9.2-debug.apk --repo DarkevilPT/open-xCloud \
  --title "open-xCloud 0.9.2 beta (debug)" --prerelease --notes "..."

# estável: promover a compilação que se aguentou
gh release create v0.9.2 ./open-xCloud-0.9.2-debug.apk --repo DarkevilPT/open-xCloud \
  --title "open-xCloud 0.9.2" --notes "..."
```

### Assinatura das versões

As versões são assinadas com uma única chave do projeto para que o atualizador possa substituir a
app instalada. A chave nunca é commitada: coloca-a em `keystore/open-xcloud.jks` (ignorado pelo git)
ou aponta `OPENXCLOUD_KEYSTORE` para ela, com `OPENXCLOUD_STORE_PASSWORD`, `OPENXCLOUD_KEY_ALIAS` e
`OPENXCLOUD_KEY_PASSWORD` se os valores predefinidos não servirem. Sem chave, o Gradle recorre à
chave de debug do Android e cada build fica com uma assinatura diferente, o que serve para explorar o
código mas quebra as atualizações.

## Estrutura

| Caminho | Conteúdo |
| --- | --- |
| `app/src/main/java/com/openxcloud/auth` | Fluxo de código de dispositivo da Microsoft, renovação de tokens, login xCloud |
| `app/src/main/java/com/openxcloud/api` | Catálogo na nuvem, biblioteca, cliente da API de sessão e cliente de atualizações do GitHub |
| `app/src/main/java/com/openxcloud/webrtc` | Sessão WebRTC, tratamento de SDP, descodificador de baixa latência |
| `app/src/main/java/com/openxcloud/input` | Codificação de input de comando/teclado e vibração |
| `app/src/main/java/com/openxcloud/diagnostics` | Registo de eventos e relatório de diagnósticos partilhável |
| `app/src/main/java/com/openxcloud/ui` | Biblioteca, início de sessão, ecrã do stream, capas, favoritos, definições, atualizador |
| `docs/media` | Capturas de ecrã e o clipe de ajuste de imagem usados acima |
