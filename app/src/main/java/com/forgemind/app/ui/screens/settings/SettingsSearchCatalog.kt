package com.forgemind.app.ui.screens.settings

import com.forgemind.app.setup.BuiltInConnectionShortcuts
import com.forgemind.app.setup.ConnectionShortcut
import com.forgemind.app.setup.TermuxHelperSetup

enum class SettingsSearchActionType {
    OPEN_TAB,
    OPEN_SETUP_WIZARD,
    OPEN_LANGUAGE_DIALOG,
    OPEN_ASSISTANTS_DIALOG,
    OPEN_MEMORY_DIALOG,
    OPEN_KNOWLEDGE_DIALOG,
    OPEN_SCHEDULES_DIALOG,
    OPEN_API_JOURNAL,
    RUN_SHORTCUT
}

data class SettingsSearchEntry(
    val id: String,
    val titleEn: String,
    val titleRu: String,
    val pathEn: String,
    val pathRu: String,
    val keywords: String,
    val actionType: SettingsSearchActionType,
    val target: String,
    val hideInPlayStore: Boolean = false
)

/**
 * Deep parameter-level search catalog across all ForgeMind settings, dialogs, and combo shortcuts.
 * Keeps results relevant for both English and Russian queries regardless of active locale.
 */
object SettingsSearchCatalog {
    val entries: List<SettingsSearchEntry> = listOf(
        // Shortcuts & Connections
        SettingsSearchEntry(
            id = "shortcut_all",
            titleEn = "Reconnect entire stack (1-tap)",
            titleRu = "Переподключить весь стек (1 тап)",
            pathEn = "Connections → Quick Reconnect",
            pathRu = "Подключения → Центр переподключения",
            keywords = "reconnect all stack termux ssh mcp edge reboot переподключить стек всё разом шорткат",
            actionType = SettingsSearchActionType.RUN_SHORTCUT,
            target = BuiltInConnectionShortcuts.ID_ALL_STACK
        ),
        SettingsSearchEntry(
            id = "shortcut_coding",
            titleEn = "Reconnect Termux + MCP coding stack",
            titleRu = "Переподключить кодинг-стек (Termux + MCP)",
            pathEn = "Connections → Quick Reconnect",
            pathRu = "Подключения → Шорткат",
            keywords = "coding termux helper mcp host saf кодинг термукс хелпер мцп",
            actionType = SettingsSearchActionType.RUN_SHORTCUT,
            target = BuiltInConnectionShortcuts.ID_CODING_TERMUX
        ),
        SettingsSearchEntry(
            id = "shortcut_server",
            titleEn = "Reconnect remote SSH + MCP servers",
            titleRu = "Переподключить удалённый сервер (SSH + MCP)",
            pathEn = "Connections → Quick Reconnect",
            pathRu = "Подключения → Шорткат",
            keywords = "ssh remote homelab server mcp сервер хоумлаб ссш",
            actionType = SettingsSearchActionType.RUN_SHORTCUT,
            target = BuiltInConnectionShortcuts.ID_REMOTE_SERVER
        ),
        SettingsSearchEntry(
            id = "shortcut_screen_edge",
            titleEn = "Reconnect Screen Control + Edge buttons",
            titleRu = "Переподключить экран и кнопки Edge",
            pathEn = "Connections → Quick Reconnect",
            pathRu = "Подключения → Шорткат",
            keywords = "screen edge overlay accessibility buttons экран кнопки оверлей спецвозможности",
            actionType = SettingsSearchActionType.RUN_SHORTCUT,
            target = BuiltInConnectionShortcuts.ID_SCREEN_EDGE
        ),
        SettingsSearchEntry(
            id = "shortcut_after_reboot",
            titleEn = "Restore stack after device reboot",
            titleRu = "Восстановить всё после перезагрузки",
            pathEn = "Connections → Quick Reconnect",
            pathRu = "Подключения → Шорткат",
            keywords = "reboot restart boot restore hyperos miui после перезагрузки восстановить стек",
            actionType = SettingsSearchActionType.RUN_SHORTCUT,
            target = BuiltInConnectionShortcuts.ID_AFTER_REBOOT
        ),
        SettingsSearchEntry(
            id = "reconnect_center",
            titleEn = "Connection & shortcut center",
            titleRu = "Центр подключений и комбо-шорткаты",
            pathEn = "Connections",
            pathRu = "Подключения и права",
            keywords = "diagnostics status health shortcut custom preset диагностика статус шорткаты переподключение",
            actionType = SettingsSearchActionType.OPEN_TAB,
            target = "RECONNECT_CENTER"
        ),
        SettingsSearchEntry(
            id = "permissions_recovery",
            titleEn = "Permissions, Guided Recovery & Local ADB",
            titleRu = "Разрешения, Guided Recovery и Local ADB",
            pathEn = "Connections → Permissions",
            pathRu = "Подключения и права → Разрешения",
            keywords = "permission overlay battery accessibility hyperos miui adb wireless debugging pm grant disclosure права разрешения восстановление сброс",
            actionType = SettingsSearchActionType.OPEN_TAB,
            target = "PERMISSIONS_RECOVERY"
        ),
        SettingsSearchEntry(
            id = "termux_setup",
            titleEn = "Termux Helper ${TermuxHelperSetup.VERSION} & Wireless ADB",
            titleRu = "Настройка Termux Helper ${TermuxHelperSetup.VERSION} и Wireless ADB",
            pathEn = "Connections → Termux & ADB",
            pathRu = "Подключения → Termux и ADB",
            keywords = "termux helper allow-external-apps run_command tmux rish adb pairing port термукс демон отладка",
            actionType = SettingsSearchActionType.OPEN_TAB,
            target = "TERMUX_SETUP"
        ),
        SettingsSearchEntry(
            id = "environments_ssh_saf",
            titleEn = "SSH profiles, SAF folder & workspaces",
            titleRu = "SSH-профили, папка SAF и рабочие среды",
            pathEn = "Connections → Environments",
            pathRu = "Подключения → Рабочие среды",
            keywords = "ssh cloudflare access key saf folder device storage workspace среды ссш папка ключ",
            actionType = SettingsSearchActionType.OPEN_TAB,
            target = "ENVIRONMENTS"
        ),
        SettingsSearchEntry(
            id = "mcp_clients",
            titleEn = "External MCP servers (HTTP / SSE / SSH stdio)",
            titleRu = "Внешние MCP-серверы (клиенты)",
            pathEn = "Connections → MCP Clients",
            pathRu = "Подключения → MCP-клиенты",
            keywords = "mcp client server sse streamable http stdio tools мцп клиент сервер инструменты",
            actionType = SettingsSearchActionType.OPEN_TAB,
            target = "MCP"
        ),
        SettingsSearchEntry(
            id = "mcp_host",
            titleEn = "Built-in Phone MCP Host (port 8765 / 8766)",
            titleRu = "Встроенный MCP-сервер телефона (порт 8765 / 8766)",
            pathEn = "Connections → Phone MCP Host",
            pathRu = "Подключения → Встроенный MCP Host",
            keywords = "mcp host 8765 8766 token bearer local server phone сервер телефон порт токен",
            actionType = SettingsSearchActionType.OPEN_TAB,
            target = "MCP_HOST"
        ),
        SettingsSearchEntry(
            id = "setup_wizard",
            titleEn = "First-run setup assistant",
            titleRu = "Помощник первоначальной установки",
            pathEn = "Setup Wizard",
            pathRu = "Мастер запуска",
            keywords = "wizard onboarding setup first run profile quick start мастер установка онбординг быстрый старт",
            actionType = SettingsSearchActionType.OPEN_SETUP_WIZARD,
            target = "SETUP_WIZARD"
        ),

        // Models & Providers
        SettingsSearchEntry(
            id = "providers_keys",
            titleEn = "AI providers, API keys & LAN scanner",
            titleRu = "Провайдеры ИИ, API-ключи и сканер LAN",
            pathEn = "Models → Providers",
            pathRu = "Модели → Провайдеры",
            keywords = "provider api key openrouter openai anthropic gemini ollama lm studio lan custom модель ключ провайдер",
            actionType = SettingsSearchActionType.OPEN_TAB,
            target = "PROVIDERS"
        ),
        SettingsSearchEntry(
            id = "provider_proxy",
            titleEn = "Per-provider proxy (HTTP CONNECT / SOCKS5)",
            titleRu = "Прокси для отдельного провайдера (HTTP / SOCKS5)",
            pathEn = "Models → Providers → Proxy",
            pathRu = "Модели → Провайдеры → Прокси",
            keywords = "proxy socks5 http connect vpn route прокси маршрут",
            actionType = SettingsSearchActionType.OPEN_TAB,
            target = "PROVIDERS"
        ),
        SettingsSearchEntry(
            id = "parallel_chats",
            titleEn = "Parallel chats (multiple models simultaneously)",
            titleRu = "Параллельные чаты (несколько моделей одновременно)",
            pathEn = "Agent → Permissions & Limits",
            pathRu = "Агент → Права и лимиты",
            keywords = "parallel chats concurrent multiple models simultaneous multi chat параллельные чаты одновременно несколько моделей слоты",
            actionType = SettingsSearchActionType.OPEN_TAB,
            target = "AGENT_PERMISSIONS"
        ),
        SettingsSearchEntry(
            id = "usage_budget",
            titleEn = "Spend & Budget Dashboard (USD limits)",
            titleRu = "Расходы и бюджет (лимиты USD)",
            pathEn = "Models → Spend & Budget",
            pathRu = "Модели → Расходы и бюджет",
            keywords = "budget spend cost usd limit daily per run dashboard usage tokens money расходы бюджет лимит траты статистика деньги токены",
            actionType = SettingsSearchActionType.OPEN_TAB,
            target = "USAGE_BUDGET"
        ),
        SettingsSearchEntry(
            id = "provider_pricing",
            titleEn = "Model token pricing & usage rates",
            titleRu = "Тарифы моделей и подсчёт расходов",
            pathEn = "Models → Providers → Pricing",
            pathRu = "Модели → Провайдеры → Тарифы",
            keywords = "pricing cost usd token rate budget spend цена тариф стоимость токены расходы",
            actionType = SettingsSearchActionType.OPEN_TAB,
            target = "PROVIDERS"
        ),
        SettingsSearchEntry(
            id = "local_ai",
            titleEn = "On-device Local AI models (LiteRT-LM)",
            titleRu = "Локальные модели на телефоне (LiteRT-LM)",
            pathEn = "Models → Local AI",
            pathRu = "Модели → Локальный ИИ",
            keywords = "local ai offline litert internvl vision text gpu cpu ram guard офлайн локальная модель зрение озу",
            actionType = SettingsSearchActionType.OPEN_TAB,
            target = "LOCAL_AI"
        ),
        SettingsSearchEntry(
            id = "media_gen",
            titleEn = "Image & Video Generation API endpoints",
            titleRu = "Генерация изображений и видео (API-эндпоинты)",
            pathEn = "Models → Image & Video API",
            pathRu = "Модели → Изображения и видео (API)",
            keywords = "image video generate openai dall-e gpt-image sora venice openrouter flux imagen veo comfyui sdapi trace discover scan models картинки видео генерация эндпоинт трассировка анализ модели",
            actionType = SettingsSearchActionType.OPEN_TAB,
            target = "MEDIA_GEN"
        ),
        SettingsSearchEntry(
            id = "assistants",
            titleEn = "Assistant profiles & model presets",
            titleRu = "Профили ассистентов и пресеты моделей",
            pathEn = "Models → Assistants",
            pathRu = "Модели → Ассистенты",
            keywords = "assistant profile preset team role ассистент профиль пресет команда",
            actionType = SettingsSearchActionType.OPEN_ASSISTANTS_DIALOG,
            target = "ASSISTANTS"
        ),

        // Agent, Memory, Security
        SettingsSearchEntry(
            id = "agent_permissions",
            titleEn = "Tool permissions, Autopilot & Code Mode",
            titleRu = "Разрешения инструментов, Автопилот и Code Mode",
            pathEn = "Agent → Permissions",
            pathRu = "Агент → Разрешения инструментов",
            keywords = "tool permission autopilot code mode approve shell browser screen 81 инструменты автопилот разрешения",
            actionType = SettingsSearchActionType.OPEN_TAB,
            target = "AGENT_PERMISSIONS"
        ),
        SettingsSearchEntry(
            id = "agent_local_only",
            titleEn = "Local-only mode & cloud fallback protection",
            titleRu = "Только локальные модели и защита от ухода в облако",
            pathEn = "Agent → Permissions",
            pathRu = "Агент → Разрешения инструментов",
            keywords = "local only offline lan privacy block cloud fallback только локально офлайн приватность облако переключение",
            actionType = SettingsSearchActionType.OPEN_TAB,
            target = "AGENT_PERMISSIONS"
        ),
        SettingsSearchEntry(
            id = "agent_context",
            titleEn = "Context limit, auto-compaction & chat database mode",
            titleRu = "Лимит контекста, автосжатие и режим базы чата",
            pathEn = "Agent → Context",
            pathRu = "Агент → Контекст и сжатие",
            keywords = "context compact compaction summary database mode history limit tokens контекст сжатие автосжатие база чата лимит",
            actionType = SettingsSearchActionType.OPEN_TAB,
            target = "AGENT_CONTEXT"
        ),
        SettingsSearchEntry(
            id = "agent_prompt",
            titleEn = "Global system prompt & instruction library",
            titleRu = "Глобальная системная инструкция и пресеты",
            pathEn = "Agent → Instructions",
            pathRu = "Агент → Системная инструкция",
            keywords = "system prompt instruction global preset системный промпт инструкция библиотека",
            actionType = SettingsSearchActionType.OPEN_TAB,
            target = "AGENT_PROMPT"
        ),
        SettingsSearchEntry(
            id = "skills",
            titleEn = "Skills library (SKILL.md / bundles)",
            titleRu = "Библиотека навыков (SKILL.md / плагины)",
            pathEn = "Agent → Skills",
            pathRu = "Агент → Навыки",
            keywords = "skill plugin bundle github trust навыки скиллы плагины",
            actionType = SettingsSearchActionType.OPEN_TAB,
            target = "SKILLS"
        ),
        SettingsSearchEntry(
            id = "credentials_vault",
            titleEn = "Encrypted credential vault (autofill)",
            titleRu = "Хранилище паролей и учётных данных (Vault)",
            pathEn = "Agent → Credentials",
            pathRu = "Агент → Учётные данные",
            keywords = "credential vault password autofill keystore секреты пароли хранилище",
            actionType = SettingsSearchActionType.OPEN_TAB,
            target = "CREDENTIALS"
        ),
        SettingsSearchEntry(
            id = "memory_manager",
            titleEn = "Memory (Global user profile vs Chat notes)",
            titleRu = "Память (профиль пользователя и заметки чата)",
            pathEn = "Agent → Memory",
            pathRu = "Агент → Память",
            keywords = "memory notes global profile semantic onnx recall память заметки профиль семантика",
            actionType = SettingsSearchActionType.OPEN_MEMORY_DIALOG,
            target = "MEMORY"
        ),
        SettingsSearchEntry(
            id = "knowledge_rag",
            titleEn = "Knowledge base & Local Document RAG (PDF / Office)",
            titleRu = "База знаний и локальный RAG по документам (PDF / Office)",
            pathEn = "Agent → Knowledge base · RAG",
            pathRu = "Агент → База знаний · RAG",
            keywords = "rag knowledge base documents pdf docx xlsx pptx odt semantic onnx embeddings база знаний документы фрагменты",
            actionType = SettingsSearchActionType.OPEN_KNOWLEDGE_DIALOG,
            target = "KNOWLEDGE"
        ),
        SettingsSearchEntry(
            id = "schedules",
            titleEn = "Scheduled prompts & background triggers",
            titleRu = "Расписания и отложенные запуски",
            pathEn = "Agent → Schedules",
            pathRu = "Агент → Расписания",
            keywords = "schedule cron timer workmanager расписание таймер",
            actionType = SettingsSearchActionType.OPEN_SCHEDULES_DIALOG,
            target = "SCHEDULES"
        ),
        SettingsSearchEntry(
            id = "web_search",
            titleEn = "Web search engine & scraper settings",
            titleRu = "Поиск в интернете и парсинг сайтов",
            pathEn = "Tools → Web Search",
            pathRu = "Инструменты → Веб-поиск",
            keywords = "web search duckduckgo tavily brave searxng scrape поиск интернет",
            actionType = SettingsSearchActionType.OPEN_TAB,
            target = "WEB_SEARCH"
        ),
        SettingsSearchEntry(
            id = "screen_control",
            titleEn = "Screen control (Accessibility & Window-Tag DOM)",
            titleRu = "Управление экраном (Accessibility и теги окон)",
            pathEn = "Tools → Screen Control",
            pathRu = "Инструменты → Управление экраном",
            keywords = "screen control accessibility dom gesture swipe overlay shield экран клики свайп",
            actionType = SettingsSearchActionType.OPEN_TAB,
            target = "SCREEN_CONTROL"
        ),

        // Interface & Voice
        SettingsSearchEntry(
            id = "edge_workspace",
            titleEn = "Edge buttons, floating windows & AI ticker (X1/X2/X3)",
            titleRu = "Кнопки у края, окна и бегущая строка (X1/X2/X3)",
            pathEn = "Interface → Edge Workspace",
            pathRu = "Интерфейс → Кнопки у края",
            keywords = "edge floating window trigger ticker marquee tutorial overlay кнопки край окна бегущая строка обучение",
            actionType = SettingsSearchActionType.OPEN_TAB,
            target = "EDGE_WORKSPACE"
        ),
        SettingsSearchEntry(
            id = "voice_tts_stt",
            titleEn = "Voice: speech playback and dictation",
            titleRu = "Голос: озвучка и диктовка",
            pathEn = "Voice",
            pathRu = "Голос",
            keywords = "voice tts stt edge microsoft whisper xtts speech microphone barge-in голос озвучка микрофон",
            actionType = SettingsSearchActionType.OPEN_TAB,
            target = "VOICE"
        ),
        SettingsSearchEntry(
            id = "voice_connections",
            titleEn = "Saved speech connections, models and voices",
            titleRu = "Подключения голоса, модели и голоса",
            pathEn = "Voice → Speech connections → Edit",
            pathRu = "Голос → Подключения озвучки → Редактировать",
            keywords = "tts stt speech provider custom local server saved catalog models voices bearer cloudflare access authorization подключения сервис провайдер свой локальный сервер сохранить каталог модели голоса авторизация ключ",
            actionType = SettingsSearchActionType.OPEN_TAB,
            target = "VOICE"
        ),
        SettingsSearchEntry(
            id = "voice_audio_stream",
            titleEn = "Speech audio streaming, format and service limits",
            titleRu = "Поток озвучки, формат звука и лимиты сервиса",
            pathEn = "Voice → Speech connections → Edit → Audio streaming and timing",
            pathRu = "Голос → Подключения озвучки → Редактировать → Поток звука и синхронизация",
            keywords = "tts stream streaming http websocket pcm pcm16 wav mp3 sample rate channels mono stereo base64 json input limit audio поток потоковая озвучка формат звук частота гц каналы моно стерео адрес лимит символы задержка буферизация",
            actionType = SettingsSearchActionType.OPEN_TAB,
            target = "VOICE"
        ),
        SettingsSearchEntry(
            id = "voice_word_timings",
            titleEn = "Speech word timestamps and text synchronization",
            titleRu = "Метки слов и синхронизация озвучки с текстом",
            pathEn = "Voice → Speech connections → Edit → Audio streaming and timing",
            pathRu = "Голос → Подключения озвучки → Редактировать → Поток звука и синхронизация",
            keywords = "tts timestamps timing alignment words labels query body response speech метки слова время подсветка синхронизация озвучка текст параметр запрос ответ",
            actionType = SettingsSearchActionType.OPEN_TAB,
            target = "VOICE"
        ),
        SettingsSearchEntry(
            id = "voice_hands_free",
            titleEn = "Hands-free: Live model, connection and context",
            titleRu = "Без рук: Live-модель, подключение и контекст",
            pathEn = "Voice → Hands-free",
            pathRu = "Голос → Без рук",
            keywords = "hands-free realtime live gemini openai grok spark voice model context pause resume без рук голосовой разговор спарк модель контекст пауза продолжить",
            actionType = SettingsSearchActionType.OPEN_TAB,
            target = "VOICE"
        ),
        SettingsSearchEntry(
            id = "theme_palette",
            titleEn = "Theme, palette, transparency & terminal colors",
            titleRu = "Тема, палитра, прозрачность и цвета терминала",
            pathEn = "Interface → Theme",
            pathRu = "Интерфейс → Тема",
            keywords = "theme palette graphite dark light color accent alpha тема палитра цвет прозрачность",
            actionType = SettingsSearchActionType.OPEN_TAB,
            target = "THEME"
        ),
        SettingsSearchEntry(
            id = "chat_reading",
            titleEn = "Chat reading, markdown & scroll behavior",
            titleRu = "Чтение чата, прокрутка и отображение ответов",
            pathEn = "Interface → Chat Reading",
            pathRu = "Интерфейс → Чтение чата",
            keywords = "reading scroll markdown thinking code blocks чтение прокрутка мысли",
            actionType = SettingsSearchActionType.OPEN_TAB,
            target = "CHAT_READING"
        ),
        SettingsSearchEntry(
            id = "language",
            titleEn = "App language (13 bundled languages)",
            titleRu = "Язык интерфейса (13 языков)",
            pathEn = "Interface → Language",
            pathRu = "Интерфейс → Язык",
            keywords = "language locale english russian ukrainian язык локаль перевод",
            actionType = SettingsSearchActionType.OPEN_LANGUAGE_DIALOG,
            target = "LANGUAGE"
        ),

        // Data, Backups, Diagnostics, License
        SettingsSearchEntry(
            id = "api_journal",
            titleEn = "HTTP API request journal & latency diagnostics",
            titleRu = "Журнал HTTP API-запросов и задержек",
            pathEn = "Data → API Journal",
            pathRu = "Данные → Журнал API",
            keywords = "api journal http log latency errors retry журнал запросы ошибки задержки",
            actionType = SettingsSearchActionType.OPEN_API_JOURNAL,
            target = "API_JOURNAL"
        ),
        SettingsSearchEntry(
            id = "storage_temp",
            titleEn = "Temporary files (_temp/), browser cache & cleanup",
            titleRu = "Временные файлы (_temp/), кэш и очистка памяти",
            pathEn = "Data → Storage",
            pathRu = "Данные → Хранилище",
            keywords = "storage temp cache cleanup screenshots downloads память кэш очистка файлы",
            actionType = SettingsSearchActionType.OPEN_TAB,
            target = "STORAGE"
        ),
        SettingsSearchEntry(
            id = "chat_folder_archive_context",
            titleEn = "Chat & folder auto-archiving and shared folder context",
            titleRu = "Автоархивация чатов и папок, общий контекст папки-базы",
            pathEn = "Agent → Context & History",
            pathRu = "Агент → Контекст и история",
            keywords = "archive folder database shared context auto archive unfiled папки архив база общий контекст автоархивация",
            actionType = SettingsSearchActionType.OPEN_TAB,
            target = "AGENT_CONTEXT"
        ),
        SettingsSearchEntry(
            id = "backups_sync",
            titleEn = "Backups (ZIP10 / .fms), WebDAV & History Sync",
            titleRu = "Бэкапы (ZIP10 / .fms), WebDAV и синхронизация",
            pathEn = "Data → Backups & Sync",
            pathRu = "Данные → Бэкапы и синк",
            keywords = "backup export import zip fms webdav sync recovery restore бэкап экспорт импорт синхронизация восстановление",
            actionType = SettingsSearchActionType.OPEN_TAB,
            target = "BACKUPS"
        ),
        SettingsSearchEntry(
            id = "license_sf1",
            titleEn = "Direct SF1 License & Demo limits",
            titleRu = "Прямая лицензия SF1 и лимиты Demo",
            pathEn = "Data → License",
            pathRu = "Данные → Лицензия",
            keywords = "license sf1 demo activate key paypal лицензия демо ключ активация",
            actionType = SettingsSearchActionType.OPEN_TAB,
            target = "LICENSE",
            hideInPlayStore = true
        )
    )

    fun search(
        query: String,
        isPlayStoreBuild: Boolean,
        customShortcuts: List<ConnectionShortcut> = emptyList()
    ): List<SettingsSearchEntry> {
        val tokens = query.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return emptyList()
        val dynamicShortcuts = customShortcuts.map { sc ->
            SettingsSearchEntry(
                id = "custom_shortcut_${sc.id}",
                titleEn = sc.title,
                titleRu = sc.title,
                pathEn = "Connections → Custom Shortcut",
                pathRu = "Подключения → Свой шорткат",
                keywords = "shortcut custom reconnect шорткат переподключение " +
                    sc.targets.joinToString(" ") { it.name.lowercase().replace('_', ' ') },
                actionType = SettingsSearchActionType.RUN_SHORTCUT,
                target = sc.id
            )
        }
        return (entries + dynamicShortcuts)
            .asSequence()
            .filter { !(isPlayStoreBuild && it.hideInPlayStore) }
            .mapNotNull { entry ->
                val haystack = "${entry.titleEn} ${entry.titleRu} ${entry.pathEn} ${entry.pathRu} ${entry.keywords}".lowercase()
                if (!tokens.all { haystack.contains(it) }) return@mapNotNull null
                val titleLower = "${entry.titleEn} ${entry.titleRu}".lowercase()
                val score = tokens.sumOf { tok ->
                    when {
                        titleLower.startsWith(tok) -> 10
                        titleLower.contains(tok) -> 5
                        else -> 2
                    }
                }
                entry to score
            }
            .sortedByDescending { it.second }
            .map { it.first }
            .toList()
    }
}
