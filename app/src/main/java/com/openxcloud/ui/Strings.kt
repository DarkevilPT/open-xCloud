package com.openxcloud.ui

/** The handful of labels the shell draws itself; the catalogue is already localized by Xbox. */
object Strings {
    private val en = mapOf(
        "app.tagline" to "PLAY ANYWHERE",
        "library.all" to "All cloud games",
        "library.recent" to "Recently played",
        "library.count" to "%d games",
        "search.hint" to "Search cloud games",
        "signin" to "Sign in",
        "signout" to "Sign out",
        "settings" to "Settings",
        "guest.title" to "Your cloud library lives here",
        "guest.body" to "Browse every game available on Xbox Cloud Gaming. Sign in when you want to play.",
        "retry" to "Try again",
        "loading" to "Loading the Xbox catalogue…",
        "settings.quality" to "Stream quality",
        "settings.region" to "Region",
        "settings.region.auto" to "Automatic",
        "settings.language" to "Language",
        "settings.market" to "Storefront",
        "settings.hud" to "Stats overlay in game",
        "settings.rumble" to "Controller rumble",
        "settings.deadzone" to "Stick deadzone",
        "settings.account" to "Account",
        "settings.notsigned" to "Not signed in",
        "settings.stream" to "Streaming",
        "settings.app" to "App",
        "settings.close" to "Close",
        "settings.about" to "open-xCloud 0.2.0 · native Xbox Cloud Gaming client",
        "signin.code" to "Sign in with your Microsoft account",
        "signin.step1" to "Tap Open login page",
        "signin.step2" to "Enter this code",
        "signin.step3" to "Come back to this app",
        "signin.open" to "Open login page",
        "signin.copy" to "Copy code",
        "signin.newcode" to "New code",
        "signin.waiting" to "Waiting for approval… the app signs in by itself.",
        "signin.contacting" to "Contacting Microsoft…",
        "signin.approved" to "Approved — syncing your library…",
        "signin.failed" to "Sign-in could not complete.",
        "signin.copied" to "Code copied",
        "status.notsigned" to "Not signed in",
        "status.silent" to "Signing in silently…",
        "status.loading" to "Loading library…",
        "favorites" to "Favourites",
        "back" to "Back",
    )

    private val pt = mapOf(
        "app.tagline" to "JOGAR EM QUALQUER LUGAR",
        "library.all" to "Todos os jogos cloud",
        "library.recent" to "Jogados recentemente",
        "library.count" to "%d jogos",
        "search.hint" to "Pesquisar jogos",
        "signin" to "Entrar",
        "signout" to "Sair",
        "settings" to "Definições",
        "guest.title" to "A tua biblioteca cloud está aqui",
        "guest.body" to "Explora todos os jogos disponíveis no Xbox Cloud Gaming. Entra quando quiseres jogar.",
        "retry" to "Tentar de novo",
        "loading" to "A carregar o catálogo Xbox…",
        "settings.quality" to "Qualidade do stream",
        "settings.region" to "Região",
        "settings.region.auto" to "Automática",
        "settings.language" to "Idioma",
        "settings.market" to "Loja",
        "settings.hud" to "Estatísticas em jogo",
        "settings.rumble" to "Vibração do comando",
        "settings.deadzone" to "Zona morta dos sticks",
        "settings.account" to "Conta",
        "settings.notsigned" to "Sessão não iniciada",
        "settings.stream" to "Streaming",
        "settings.app" to "App",
        "settings.close" to "Fechar",
        "settings.about" to "open-xCloud 0.2.0 · cliente nativo do Xbox Cloud Gaming",
        "signin.code" to "Entra com a tua conta Microsoft",
        "signin.step1" to "Toca em Abrir página de login",
        "signin.step2" to "Introduz este código",
        "signin.step3" to "Volta a esta app",
        "signin.open" to "Abrir página de login",
        "signin.copy" to "Copiar código",
        "signin.newcode" to "Novo código",
        "signin.waiting" to "À espera de aprovação… a app entra sozinha.",
        "signin.contacting" to "A contactar a Microsoft…",
        "signin.approved" to "Aprovado — a sincronizar a biblioteca…",
        "signin.failed" to "Não foi possível concluir a sessão.",
        "signin.copied" to "Código copiado",
        "status.notsigned" to "Sessão não iniciada",
        "status.silent" to "A entrar em silêncio…",
        "status.loading" to "A carregar biblioteca…",
        "favorites" to "Favoritos",
        "back" to "Voltar",
    )

    private val es = mapOf(
        "library.all" to "Todos los juegos en la nube",
        "library.recent" to "Jugados recientemente",
        "search.hint" to "Buscar juegos",
        "signin" to "Iniciar sesión",
        "settings" to "Ajustes",
        "guest.title" to "Tu biblioteca en la nube está aquí",
        "settings.quality" to "Calidad",
        "settings.language" to "Idioma",
    )

    private val fr = mapOf(
        "library.all" to "Tous les jeux cloud",
        "library.recent" to "Joués récemment",
        "search.hint" to "Rechercher des jeux",
        "signin" to "Se connecter",
        "settings" to "Réglages",
        "guest.title" to "Votre bibliothèque cloud est ici",
        "settings.quality" to "Qualité du flux",
        "settings.language" to "Langue",
    )

    fun of(language: AppLanguage): (String) -> String = { key ->
        when (language) {
            AppLanguage.ENGLISH -> en[key]
            AppLanguage.PORTUGUESE -> pt[key]
            AppLanguage.SPANISH -> es[key]
            AppLanguage.FRENCH -> fr[key]
        } ?: en[key] ?: key
    }
}
