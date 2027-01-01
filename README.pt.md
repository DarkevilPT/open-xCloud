<p align="center"><img src="assets/logo.png" alt="open-xCloud" width="300"></p>

<h1 align="center">open-xCloud</h1>

<p align="center"><b>🎮 Xbox Cloud Gaming, nativo no Android e no Linux.</b><br>
Sem WebView. Sem Chromium. Sem browser pelo meio — só WebRTC, um descodificador a sério e o teu comando.</p>

<p align="center">
  <a href="https://github.com/DarkevilPT/open-xCloud/releases/latest"><img src="https://img.shields.io/github/v/release/DarkevilPT/open-xCloud?label=download&style=for-the-badge&color=107C10" alt="Última versão"></a>
  <img src="https://img.shields.io/badge/Android-11%2B-3DDC84?style=for-the-badge" alt="Android 11+">
  <img src="https://img.shields.io/badge/Linux-ARM64-8CCF4D?style=for-the-badge" alt="Linux ARM64">
  <img src="https://img.shields.io/badge/licen%C3%A7a-GPL--3.0--ou--superior-0F62FE?style=for-the-badge" alt="Licença GPL-3.0">
</p>

<p align="center"><a href="README.md">🇬🇧 Read in English</a></p>

<p align="center"><img src="docs/media/readme-hero.png" alt="Biblioteca do open-xCloud e uma sessão de cloud gaming nativa" width="100%"></p>

---

## 🎬 Jogo a sério

<div align="center"><img src="docs/media/session-linux.gif" alt="Path of Exile 2 a correr no open-xCloud para Linux" width="820"><br><i>Path of Exile 2 no cliente Linux. Gravado, não é uma maquete.</i></div>

## ✨ O que tens

- 🎮 **Cloud gaming nativo** — serviços da Xbox por WebRTC, descodificados nativamente. Sem motor de browser.
- 🕹️ **Feito para comando** — dashboard, definições, menus e o painel de sessão movem-se com gamepad, com foco visível e scroll automático.
- 📚 **A tua biblioteca** — catálogo na nuvem, jogos Xbox que possuis, favoritos e pesquisa instantânea.
- 🎨 **Quatro visuais** — Clássico, Vidro Líquido, Material You e OpenGamepadUI.
- 🌍 **29 idiomas** — português, inglês, espanhol, francês, alemão, 日本語, 한국어, العربية e mais.
- 📱 **Qualquer ecrã** — telemóvel, tablet, TV e Linux, com ou sem controlos no ecrã.
- 🔔 **Atualizações integradas** — instala a estável ou a beta nas Definições.

## 🖼️ Ecrãs

<table>
<tr>
<td width="60%" align="center"><img src="docs/media/library-landscape.jpg" alt="A biblioteca do open-xCloud"><br><b>A tua biblioteca</b> — capas, etiquetas, favoritos e pesquisa.</td>
<td width="40%" align="center"><img src="docs/media/session-linux.jpg" alt="Uma sessão em direto com controlos no ecrã"><br><b>No jogo</b> — pad tátil, estatísticas e a barra da sessão.</td>
</tr>
</table>

## 🚀 Instalar

1. ⬇️ Descarrega o APK da [última versão](https://github.com/DarkevilPT/open-xCloud/releases/latest).
2. 📂 Permite instalações de aplicações desconhecidas e abre o APK.
3. 🔐 Inicia sessão com a tua conta Microsoft e carrega em **Jogar**.

**Linux ARM64:** usa o `open-xCloud-linux-arm64.AppImage` da mesma versão, corre `chmod +x` e abre-o. Precisa de glibc 2.35+ e de um driver Vulkan/OpenGL. Detalhes em [`linux/README.md`](linux/README.md).

> 💡 Já o usas? **Definições → Atualizar app** instala por cima e mantém a sessão, favoritos e definições.

## 🎮 Comando

| Ação | O que faz |
| --- | --- |
| **D-pad / stick esquerdo** | Mover entre capas, definições e controlos de sessão |
| **A** | Abrir / selecionar / alternar |
| **B** | Voltar / fechar o painel atual |
| **X** | Pesquisar |
| **Y / Menu** | Abrir as Definições |
| **LB / RB** | Mudar de separador |
| **L3 + R3** | Abrir o painel da sessão |
| **View + Menu** | Abrir o menu Xbox (guardar / sair no jogo) |

## 🛠️ Compilar

```bash
./gradlew :app:assembleDebug
./gradlew :app:testDebugUnitTest
```

JDK 17, Android SDK 34, NDK 28.2. APK: `app/build/outputs/apk/debug/app-debug.apk`.

<details>
<summary>Assinatura da versão</summary>

Define `OPENXCLOUD_KEYSTORE` (ou coloca a chave em `keystore/open-xcloud.jks`) antes de compilar. Sem chave, o Gradle usa a chave de debug do Android, que serve para testes mas não atualiza uma versão instalada.

</details>

## 🙏 Créditos

- [OpenCloudGaming/OpenNOW](https://github.com/OpenCloudGaming/OpenNOW) — conhecimento e inspiração para o streaming nativo.
- [kazar-root/LunaONE](https://github.com/kazar-root/LunaONE) — o projeto que empurrou esta ideia para a frente.
- [The412Banner/BannerCloud](https://github.com/The412Banner/BannerCloud) — o compositor Vulkan por trás do caminho Vulkan opcional.
- [zortos293](https://github.com/zortos293), [Kief5555](https://github.com/Kief5555) e [kazar-root](https://github.com/kazar-root) — trabalho partilhado que tornou isto possível.

## ⚖️ Aviso legal

O open-xCloud é **gratuito e de código aberto ao abrigo da [GNU GPL v3](LICENSE)**. É um cliente não oficial, sem ligação nem apoio da Microsoft ou da Xbox. Entra com a tua conta e joga apenas os jogos e subscrições que tens. Os termos de serviço da Microsoft continuam a aplicar-se.
