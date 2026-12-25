<p align="center"><img src="assets/logo.png" alt="open-xCloud" width="320"></p>

<h1 align="center">open-xCloud</h1>

<p align="center"><b>🎮 Xbox Cloud Gaming, nativo no Android.</b><br>
Sem WebView. Sem Chromium. Sem browser pelo meio — só WebRTC, descodificação por hardware e o teu comando.</p>

<p align="center">
  <a href="https://github.com/DarkevilPT/open-xCloud/releases/latest"><img src="https://img.shields.io/github/v/release/DarkevilPT/open-xCloud?label=download&style=for-the-badge&color=107C10" alt="Última versão"></a>
  <img src="https://img.shields.io/badge/Android-11%2B-3DDC84?style=for-the-badge" alt="Android 11+">
  <img src="https://img.shields.io/badge/licen%C3%A7a-GPL--3.0--ou--superior-0F62FE?style=for-the-badge" alt="Licença GPL-3.0">
</p>

<p align="center"><a href="README.md">🇬🇧 Read in English</a></p>

<p align="center"><img src="docs/media/readme-hero.png" alt="Biblioteca do open-xCloud e uma sessão de cloud gaming nativa" width="100%"></p>

---

## ✨ Porquê o open-xCloud?

- 🎮 **Cloud gaming nativo** — serviços da Xbox, WebRTC e o descodificador de hardware do dispositivo. Sem motor de browser.
- 📚 **Os teus jogos organizados** — catálogo na nuvem, jogos que possuis na biblioteca Xbox, favoritos e pesquisa.
- 🕹️ **Feito para comando** — dashboard, definições, submenus e painel de sessão controláveis com gamepad.
- 🌍 **29 idiomas** — português, inglês, espanhol, francês, alemão, 日本語, 한국어, العربية e muitos mais.
- 🎨 **Três visuais** — Clássico, Vidro Líquido e Material You.
- 📱 **Telemóvel, tablet ou TV** — vertical, horizontal e streaming em ecrã inteiro.
- 🔔 **Atualizações integradas** — canais estável e beta diretamente nas Definições.
- 🧩 **Controlos no ecrã** — pad tátil estilo Xbox com presets, tamanho, opacidade, cor e editor.

## 🖼️ Ecrãs

<table>
<tr>
<td width="60%" align="center"><img src="docs/media/library-landscape.jpg" alt="Biblioteca do open-xCloud num tablet"><br><b>A tua biblioteca</b> — capas, etiquetas, favoritos e pesquisa instantânea.</td>
<td width="40%" align="center"><img src="docs/media/library-portrait.jpg" alt="Biblioteca do open-xCloud num telemóvel"><br><b>No telemóvel</b> — os separadores viram ícones Xbox.</td>
</tr>
<tr>
<td align="center"><img src="docs/media/session-icons.jpg" alt="Sessão de cloud gaming em direto"><br><b>No jogo</b> — controlos de ajuste, telemetria e menu de sessão.</td>
<td align="center"><img src="docs/media/session-portrait.jpg" alt="Um jogo a correr no open-xCloud"><br><b>Streaming imersivo</b> — sem browser, sem margens desnecessárias.</td>
</tr>
</table>

<div align="center"><img src="docs/media/session.gif" alt="Sessão de cloud gaming gravada" width="760"><br><i>Gravado num telemóvel. Não é uma maquete.</i></div>

## 🚀 Instalar

1. ⬇️ Descarrega o APK da [última versão](https://github.com/DarkevilPT/open-xCloud/releases/latest).
2. 📂 Permite a instalação de apps desconhecidas no browser ou gestor de ficheiros e abre o APK.
3. 🔐 Abre o open-xCloud e inicia sessão com a tua conta Microsoft.

> 💡 Já usas o open-xCloud? Vai a **Definições → Atualizar app** e escolhe **Estável** ou **Beta**. As atualizações instalam por cima da app e mantêm sessão, favoritos e definições.

## 🎮 Comando e menus

| Ação | O que faz |
| --- | --- |
| **D-pad / stick esquerdo** | Mover entre capas, definições, opções e controlos de sessão |
| **A** | Abrir / selecionar / alternar |
| **B** | Voltar / fechar o painel atual |
| **X** | Pesquisar |
| **Y / Menu** | Abrir Definições no dashboard |
| **L3 + R3** | Abrir o painel de sessão |
| **View + Menu / Back** | Abrir o Menu Xbox (guardar / sair no jogo) |
| **LB / RB** | Trocar de separador na biblioteca |

As **Definições** e o **painel de sessão** permitem controlar submenus com o comando. O foco volta à opção que acabaste de alterar em vez de saltar para o topo.

## 🌍 Idiomas e temas

A interface segue o idioma do dispositivo no primeiro arranque e pode ser alterada em **Definições → Idioma**.

**Idiomas:** English · Português (Brasil) · Português (Portugal) · Español (España) · Español (México) · Français · Deutsch · Italiano · Nederlands · Dansk · Norsk · Svenska · Suomi · Polski · Čeština · Slovenčina · Magyar · Română · Български · Hrvatski · Ελληνικά · Русский · Українська · Türkçe · 日本語 · 한국어 · 中文（简体） · 中文（繁體） · العربية

**Temas:** Clássico · Vidro Líquido · Material You

## 🛠️ Compilar

```bash
./gradlew :app:assembleDebug
./gradlew :app:testDebugUnitTest
```

Requisitos: JDK 17, Android SDK 34 e NDK 28.2. APK gerado em `app/build/outputs/apk/debug/app-debug.apk`.

<details>
<summary>Assinatura das releases</summary>

Define `OPENXCLOUD_KEYSTORE` (ou coloca a chave em `keystore/open-xcloud.jks`) antes de compilar. Sem chave, o Gradle usa a chave debug do Android — serve para testes, mas não consegue atualizar uma versão instalada.

</details>

## 🙏 Créditos

- [OpenCloudGaming/OpenNOW](https://github.com/OpenCloudGaming/OpenNOW) — conhecimento e inspiração para streaming nativo.
- [kazar-root/LunaONE](https://github.com/kazar-root/LunaONE) — o projeto que empurrou esta ideia.
- [The412Banner/BannerCloud](https://github.com/The412Banner/BannerCloud) — o compositor Vulkan por trás do caminho Vulkan opcional.
- [zortos293](https://github.com/zortos293), [Kief5555](https://github.com/Kief5555) e [kazar-root](https://github.com/kazar-root) — trabalho partilhado que tornou isto possível.

## ⚖️ Aviso legal

O open-xCloud é **gratuito e open source ao abrigo da [GNU GPL v3](LICENSE)**. É um cliente não oficial e não está afiliado nem patrocinado pela Microsoft ou Xbox. Inicias sessão com a tua própria conta e usas apenas os jogos e assinaturas que já tens. Os termos de serviço da Microsoft continuam a aplicar-se.
