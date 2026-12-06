package com.forgemind.app.localai

import kotlinx.serialization.Serializable

@Serializable
enum class LocalAiTaskKind {
    VISION,
    TEXT
}

@Serializable
enum class LocalAiBackendPref {
    AUTO_GPU,
    CPU_ONLY
}

@Serializable
data class LocalAiSettings(
    val activeVisionModelId: String = "",
    val activeTextModelId: String = "",
    val backendPref: LocalAiBackendPref = LocalAiBackendPref.AUTO_GPU,
    val maxTokens: Int = 2048,
    val enforceRamGuard: Boolean = true
)

@Serializable
data class CustomLocalAiModelRecord(
    val id: String,
    val title: String,
    val kind: LocalAiTaskKind,
    val fileName: String,
    val sizeBytes: Long,
    val importedAtMs: Long = System.currentTimeMillis()
)

data class LocalAiModelSpec(
    val id: String,
    val title: String,
    val kind: LocalAiTaskKind,
    val supportsVision: Boolean,
    val supportsText: Boolean,
    val fileName: String,
    val downloadUrl: String,
    val sizeBytes: Long,
    val sha256: String,
    val minRamGb: Int,
    val defaultMaxTokens: Int,
    val summaryEn: String,
    val summaryRu: String,
    val isCustom: Boolean = false,
    val preferCpuVision: Boolean = false
)

data class LocalAiModelEntryState(
    val spec: LocalAiModelSpec,
    val installed: Boolean,
    val installedBytes: Long,
    val isActiveForVision: Boolean,
    val isActiveForText: Boolean,
    val isLoadedInRam: Boolean,
    val isDownloading: Boolean,
    val downloadPercent: Int,
    val partialBytes: Long = 0L
)

data class LocalAiRuntimeState(
    val entries: List<LocalAiModelEntryState> = emptyList(),
    val activeVisionModelId: String = "",
    val activeTextModelId: String = "",
    val backendPref: LocalAiBackendPref = LocalAiBackendPref.AUTO_GPU,
    val enforceRamGuard: Boolean = true,
    val deviceTotalRamBytes: Long = 0L,
    val deviceAvailableRamBytes: Long = 0L,
    val loadedModelId: String? = null,
    val loadedBackend: String? = null,
    val downloadingModelId: String? = null,
    val downloadPercent: Int = 0,
    val downloadedBytes: Long = 0L,
    val totalDownloadBytes: Long = 0L,
    val busy: Boolean = false,
    val statusText: String = "",
    val lastError: String? = null,
    val totalStorageBytes: Long = 0L
) {
    val visionReady: Boolean
        get() = entries.any { it.installed && it.spec.supportsVision && it.isActiveForVision } ||
            entries.any { it.installed && it.spec.supportsVision }

    val textReady: Boolean
        get() = entries.any { it.installed && it.spec.supportsText && it.isActiveForText } ||
            entries.any { it.installed && it.spec.supportsText }
}

data class LocalAiInferenceResult(
    val ok: Boolean,
    val text: String,
    val modelId: String,
    val modelTitle: String,
    val backend: String,
    val durationMs: Long,
    val error: String? = null,
    val imageWidth: Int = 0,
    val imageHeight: Int = 0,
    val imageBytes: Long = 0L,
    val imageSha256: String = "",
    val sessionId: String = "",
    val turnCount: Int = 1,
    val maxEdgeUsed: Int = 0
)

data class LocalAiBatchItemInput(
    val path: String,
    val imageBytes: ByteArray? = null,
    val imageFilePath: String? = null,
    val prompt: String? = null,
    val cropBox: String? = null
)

data class LocalAiBatchItemResult(
    val index: Int,
    val path: String,
    val ok: Boolean,
    val analysis: String = "",
    val durationMs: Long = 0L,
    val error: String? = null,
    val imageWidth: Int = 0,
    val imageHeight: Int = 0,
    val imageBytes: Long = 0L,
    val imageSha256: String = ""
)

data class LocalAiBatchResult(
    val ok: Boolean,
    val mode: String,
    val modelId: String,
    val modelTitle: String,
    val backend: String,
    val totalDurationMs: Long,
    val maxEdge: Int,
    val totalCount: Int,
    val succeededCount: Int,
    val failedCount: Int,
    val results: List<LocalAiBatchItemResult> = emptyList(),
    val comparisonText: String? = null,
    val sessionId: String = "",
    val turnCount: Int = 0,
    val error: String? = null
)

/**
 * Verified catalog of public, ungated LiteRT-LM (.litertlm) models hosted on Hugging Face
 * (`litert-community`). All models are static data weights executed by the bundled Google
 * LiteRT-LM runtime (Apache 2.0, 16 KB page-size aligned).
 */
object LocalAiCatalog {

    val BUILTIN_MODELS: List<LocalAiModelSpec> = listOf(
        // ---- Vision + Text (from smallest usable 782 MB up to 15.3 GB flagship) ----
        LocalAiModelSpec(
            id = "internvl3.5-1b",
            title = "InternVL3.5 1B (Smallest Usable Vision + Text)",
            kind = LocalAiTaskKind.VISION,
            supportsVision = true,
            supportsText = true,
            fileName = "InternVL3_5-1B.litertlm",
            downloadUrl = "https://huggingface.co/litert-community/InternVL3_5-1B/resolve/main/model.litertlm",
            sizeBytes = 819_838_976L,
            sha256 = "f861075ddc32895ae9e3f395889e0eba25ab99afd3a9596041ca3d1737cbd689",
            minRamGb = 4,
            defaultMaxTokens = 2048,
            summaryEn = "Smallest genuinely usable Vision+Text VLM (782 MB / 0.82 GB): InternViT (int8) + Qwen3-0.6B (int4 OCTAV). Grounded image descriptions & OCR on 4–8 GB RAM phones (uses hybrid GPU text + CPU vision).",
            summaryRu = "Самая маленькая реально рабочая Vision+Text модель (782 МБ / 0.82 ГБ): InternViT (Int8) + Qwen3-0.6B (Int4 OCTAV). Чёткое описание кадров и OCR даже на 4–8 ГБ ОЗУ (гибрид GPU-текст + CPU-vision).",
            preferCpuVision = true
        ),
        LocalAiModelSpec(
            id = "qwen3.5-0.8b-vl",
            title = "Qwen3.5 0.8B VL Int8 (Compact RU/EN Vision + Text)",
            kind = LocalAiTaskKind.VISION,
            supportsVision = true,
            supportsText = true,
            fileName = "Qwen3.5-0.8B-VL_int8.litertlm",
            downloadUrl = "https://huggingface.co/litert-community/Qwen3.5-0.8B/resolve/main/Qwen3.5-0.8B-VL_int8.litertlm",
            sizeBytes = 1_303_724_032L,
            sha256 = "7413f51eafb82e7cf0b707fa506eddfc76c10433b26fa8f0dc2f051970d2feb5",
            minRamGb = 4,
            defaultMaxTokens = 2048,
            summaryEn = "Compact 1.21 GiB (1.30 GB) Int8 hybrid Qwen3.5-0.8B VL. Strong multilingual RU/EN descriptions and OCR with minimal RAM growth.",
            summaryRu = "Компактная Int8-модель Qwen3.5 0.8B VL (1.21 GiB / 1.30 ГБ): уверенное понимание русского и английского, OCR и низкий расход ОЗУ."
        ),
        LocalAiModelSpec(
            id = "minicpm-v-4.7-1b",
            title = "MiniCPM-V 4.7 1B Int8Vis (Mali/8 GB Vision + Text)",
            kind = LocalAiTaskKind.VISION,
            supportsVision = true,
            supportsText = true,
            fileName = "MiniCPM-V-4.7-1B-VL_int8vis.litertlm",
            downloadUrl = "https://huggingface.co/litert-community/MiniCPM-V-4.7-1B/resolve/main/MiniCPM-V-4.7-1B-VL_int8vis.litertlm",
            sizeBytes = 1_698_202_736L,
            sha256 = "20c73b5a1e48a315974cff1853535ff5d017100b6420d5ef221b9dd1b955dd7c",
            minRamGb = 6,
            defaultMaxTokens = 2048,
            summaryEn = "Accurate 1.58 GiB (1.70 GB) OpenBMB MiniCPM-V 4.7 1B with Int8 vision encoder specifically tuned for 8 GB Android phones with Arm Mali GPUs. Direct answers, strong RU/EN vocab (248k).",
            summaryRu = "Точная 1.58 GiB (1.70 ГБ) OpenBMB MiniCPM-V 4.7 1B с Int8-vision специально под 8 ГБ смартфоны с Arm Mali GPU (MediaTek/Exynos). Прямые ответы без воды, сильный русский словарь.",
            preferCpuVision = true
        ),
        LocalAiModelSpec(
            id = "lfm3-vl-2b-int4",
            title = "LFM3-VL 2B Int4 (Fast Accurate Vision + Text)",
            kind = LocalAiTaskKind.VISION,
            supportsVision = true,
            supportsText = true,
            fileName = "LFM3-VL-2B_int4.litertlm",
            downloadUrl = "https://huggingface.co/litert-community/LFM3-VL-2B-LiteRT/resolve/main/LFM3-VL-2B_int4.litertlm",
            sizeBytes = 2_071_658_496L,
            sha256 = "94ae3287c3fd09983dc549d16e81404fc0d8d47a37f4ccc3247b0b8e0a6959d0",
            minRamGb = 6,
            defaultMaxTokens = 2048,
            summaryEn = "Fast 1.93 GiB (2.07 GB) Liquid AI LFM3-VL 2B Int4 with high factual visual accuracy (100% verified QA accuracy in litert-community benchmarks) and low RAM footprint.",
            summaryRu = "Быстрая 1.93 GiB (2.07 ГБ) Liquid AI LFM3-VL 2B Int4: высокая фактическая точность распознавания изображений и экономный расход ОЗУ."
        ),
        LocalAiModelSpec(
            id = "gemma4-e2b",
            title = "Gemma 4 E2B (Compact Vision + Text)",
            kind = LocalAiTaskKind.VISION,
            supportsVision = true,
            supportsText = true,
            fileName = "gemma-4-E2B-it.litertlm",
            downloadUrl = "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/main/gemma-4-E2B-it.litertlm",
            sizeBytes = 2_588_147_712L,
            sha256 = "181938105e0eefd105961417e8da75903eacda102c4fce9ce90f50b97139a63c",
            minRamGb = 6,
            defaultMaxTokens = 2048,
            summaryEn = "Compact 2.41 GiB (2.59 GB) Google Gemma 4 E2B multimodal model — safest fast Vision+Text choice for 6–8 GB RAM phones without triggering Android LMK.",
            summaryRu = "Компактная Google Gemma 4 E2B (2.41 GiB / 2.59 ГБ): оптимальная быстрая Vision+Text модель для смартфонов с 6–8 ГБ ОЗУ без перегрузки памяти."
        ),
        LocalAiModelSpec(
            id = "gemma4-e4b",
            title = "Gemma 4 E4B (Dense ~4 GB Vision + Text)",
            kind = LocalAiTaskKind.VISION,
            supportsVision = true,
            supportsText = true,
            fileName = "gemma-4-E4B-it.litertlm",
            downloadUrl = "https://huggingface.co/litert-community/gemma-4-E4B-it-litert-lm/resolve/main/gemma-4-E4B-it.litertlm",
            sizeBytes = 3_659_530_240L,
            sha256 = "0b2a8980ce155fd97673d8e820b4d29d9c7d99b8fa6806f425d969b145bd52e0",
            minRamGb = 8,
            defaultMaxTokens = 2048,
            summaryEn = "Dense ~4 GB class (3.41 GiB / 3.66 GB). Google Gemma 4 E4B multimodal model for high-quality photo, UI screenshot, and text analysis on 8–12 GB phones.",
            summaryRu = "Плотная модель класса ~4 ГБ (3.41 GiB / 3.66 ГБ). Google Gemma 4 E4B: высокое качество анализа фото, скриншотов и текста на 8–12 ГБ ОЗУ."
        ),
        LocalAiModelSpec(
            id = "wevisone-vl-4b-int8",
            title = "WeVisOne-VL 4B Int8 (Qwen3-VL Vision)",
            kind = LocalAiTaskKind.VISION,
            supportsVision = true,
            supportsText = true,
            fileName = "WeVisOne-VL-4B_int8.litertlm",
            downloadUrl = "https://huggingface.co/litert-community/WeVisOne-VL-4B/resolve/main/WeVisOne-VL-4B_int8.litertlm",
            sizeBytes = 5_359_046_656L,
            sha256 = "c288209eb368095d71bc26e9d75d88b42252000b886c02fc2cd0d773679a9adf",
            minRamGb = 10,
            defaultMaxTokens = 2048,
            summaryEn = "High-precision 5.0 GB Int8 VLM built on Qwen3-VL (verified on LiteRT-LM 0.19.1). Strong OCR, object counting, charts, and dense UI layouts.",
            summaryRu = "Точная Int8-модель зрения (4.99 GiB / 5.36 ГБ) на базе Qwen3-VL. Сильный OCR, подсчёт объектов, графики и сложные интерфейсы."
        ),
        LocalAiModelSpec(
            id = "gemma4-12b",
            title = "Gemma 4 12B (Vision + Text)",
            kind = LocalAiTaskKind.VISION,
            supportsVision = true,
            supportsText = true,
            fileName = "gemma-4-12B-it.litertlm",
            downloadUrl = "https://huggingface.co/litert-community/gemma-4-12B-it-litert-lm/resolve/main/gemma-4-12B-it.litertlm",
            sizeBytes = 6_883_278_368L,
            sha256 = "58fd31b778ca2c21c80d634fb34fc5a89d11d563a38dfd3cbf1b40dbf252a8b6",
            minRamGb = 12,
            defaultMaxTokens = 4096,
            summaryEn = "Heavyweight 6.4 GB Google Gemma 4 12B multimodal model with vision, text, and MTP acceleration. Deep reasoning over documents and images.",
            summaryRu = "Мощная мультимодальная Google Gemma 4 12B (6.41 GiB / 6.88 ГБ) с vision и ускорением MTP: глубокий разбор изображений, таблиц и документов."
        ),
        LocalAiModelSpec(
            id = "gemma4-26b-a4b",
            title = "Gemma 4 26B-A4B MoE (Vision + Text)",
            kind = LocalAiTaskKind.VISION,
            supportsVision = true,
            supportsText = true,
            fileName = "gemma-4-26B-A4B-it-gpu.litertlm",
            downloadUrl = "https://huggingface.co/litert-community/gemma-4-26B-A4B-it-litert-lm/resolve/main/gemma-4-26B-A4B-it-gpu.litertlm",
            sizeBytes = 16_391_646_836L,
            sha256 = "9a321665dcac4ce322ffd974c2f0e2ddbc51c90a346fcae83c4d3470e698cd1d",
            minRamGb = 20,
            defaultMaxTokens = 4096,
            summaryEn = "Flagship 15.3 GB (16.4 GB decimal) Mixture-of-Experts VLM (26B total / 4B active) with native LiteRT-LM 0.19.1 vision. For 16-24 GB RAM flagships.",
            summaryRu = "Флагманская MoE-модель (15.27 GiB / 16.4 ГБ, 26B всего / 4B активных) с нативным vision в LiteRT-LM 0.19.1. Для флагманов с 20–24 ГБ ОЗУ."
        ),

        // ---- Text-only (from smallest usable 328 MB up to 14.3 GB flagship) ----
        LocalAiModelSpec(
            id = "qwen3-0.6b-int4",
            title = "Qwen3 0.6B Int4 (Smallest Usable Text)",
            kind = LocalAiTaskKind.TEXT,
            supportsVision = false,
            supportsText = true,
            fileName = "Qwen3-0.6B_dynamic_wi4b32_afp32.litertlm",
            downloadUrl = "https://huggingface.co/litert-community/Qwen3-0.6B/resolve/main/Qwen3-0.6B_dynamic_wi4b32_afp32.litertlm",
            sizeBytes = 343_490_560L,
            sha256 = "bf1aba9ce8d963124407353c6aa4cbf72eba78db21ae133de983eac672ce83e0",
            minRamGb = 3,
            defaultMaxTokens = 2048,
            summaryEn = "Smallest genuinely usable text model (328 MB / 0.34 GB, 4K context, LiteRT-LM 0.19 GPU/CPU). Fast summaries, extraction, classification, and short RU/EN answers without sub-300M gibberish.",
            summaryRu = "Самая маленькая реально рабочая текстовая модель (328 МБ / 0.34 ГБ, контекст 4K): быстрые сводки, классификация, извлечение фактов и короткие ответы без «каши» 135M–360M моделей."
        ),
        LocalAiModelSpec(
            id = "qwen3.5-0.8b-int8",
            title = "Qwen3.5 0.8B Int8 (Compact High-Precision Text)",
            kind = LocalAiTaskKind.TEXT,
            supportsVision = false,
            supportsText = true,
            fileName = "Qwen3.5-0.8B_int8.litertlm",
            downloadUrl = "https://huggingface.co/litert-community/Qwen3.5-0.8B/resolve/main/Qwen3.5-0.8B_int8.litertlm",
            sizeBytes = 964_657_152L,
            sha256 = "d6702088983b3a997db5299558a37d2fd924a94daf2b09bd42c4e618c6f694a4",
            minRamGb = 4,
            defaultMaxTokens = 2048,
            summaryEn = "Compact 920 MB (0.96 GB) near-lossless Int8 Qwen3.5 0.8B hybrid model: clean Russian/English comprehension, JSON extraction, and flat memory use.",
            summaryRu = "Компактная 920 МБ (0.96 ГБ) Int8-модель Qwen3.5 0.8B: почти без потерь квантования, чистый русский/английский, извлечение JSON и стабильный расход ОЗУ."
        ),
        LocalAiModelSpec(
            id = "qwen3-1.7b-int4",
            title = "Qwen3 1.7B Int4 (Best <1 GB RU/EN Text)",
            kind = LocalAiTaskKind.TEXT,
            supportsVision = false,
            supportsText = true,
            fileName = "Qwen3-1.7B_dynamic_wi4b32_afp32.litertlm",
            downloadUrl = "https://huggingface.co/litert-community/Qwen3-1.7B/resolve/main/Qwen3-1.7B_dynamic_wi4b32_afp32.litertlm",
            sizeBytes = 977_184_032L,
            sha256 = "2a72330b504a6596d53a2c00923c57173b10f1b83e6a541213ffec08d1fc5de8",
            minRamGb = 4,
            defaultMaxTokens = 2048,
            summaryEn = "Sweet-spot 932 MB (0.98 GB) 1.7B Qwen3 Int4 (4K context): noticeably smarter reasoning, reliable Russian/English summaries, logs, and structured JSON under 1 GB.",
            summaryRu = "Золотая середина до 1 ГБ (932 МБ / 0.98 ГБ): 1.7B Qwen3 Int4 с контекстом 4K — надёжный русский/английский, точные сводки, разбор логов и JSON без галлюцинаций."
        ),
        LocalAiModelSpec(
            id = "lfm3-1.7b-int4",
            title = "LFM3 1.7B Mixed Int4 (16-Lang Compact Text)",
            kind = LocalAiTaskKind.TEXT,
            supportsVision = false,
            supportsText = true,
            fileName = "LFM3-1.7B_mixed_int4_ekv4096.litertlm",
            downloadUrl = "https://huggingface.co/litert-community/LFM3-1.7B-LiteRT/resolve/main/LFM3-1.7B_mixed_int4_ekv4096.litertlm",
            sizeBytes = 1_441_693_696L,
            sha256 = "662dd1c3d844081ccfaaac8ee26daf477788f08aedbc7588d52465296064de64",
            minRamGb = 4,
            defaultMaxTokens = 2048,
            summaryEn = "Compact 1.34 GiB (1.44 GB) Liquid AI LFM3 1.7B trained across 16 languages including Russian, with 4K context and fast hybrid decode.",
            summaryRu = "Компактная 1.34 GiB (1.44 ГБ) Liquid AI LFM3 1.7B с официальной поддержкой 16 языков (включая русский), контекстом 4K и быстрой генерацией."
        ),
        LocalAiModelSpec(
            id = "qwen3.5-4b-int4",
            title = "Qwen3.5 4B Mixed Int4 (Compact Text)",
            kind = LocalAiTaskKind.TEXT,
            supportsVision = false,
            supportsText = true,
            fileName = "Qwen3.5-4B_mixed_int4.litertlm",
            downloadUrl = "https://huggingface.co/litert-community/Qwen3.5-4B/resolve/main/Qwen3.5-4B_mixed_int4.litertlm",
            sizeBytes = 2_754_166_784L,
            sha256 = "878e5d1926ecc4930e24c62de43a7038edeeb0c57446231086b139892984a5fd",
            minRamGb = 6,
            defaultMaxTokens = 2048,
            summaryEn = "Ultra-dense 2.57 GiB (2.75 GB) next-gen hybrid Qwen3.5 4B Int4. Runs smoothly on 6–8 GB RAM phones with strong Russian/English reasoning and extraction.",
            summaryRu = "Сверхплотная гибридная Qwen3.5 4B Int4 (2.57 GiB / 2.75 ГБ): стабильно работает на 6–8 ГБ ОЗУ, сильна в русском/английском анализе и извлечении данных."
        ),
        LocalAiModelSpec(
            id = "qwen3.5-4b-int8",
            title = "Qwen3.5 4B Int8 (Dense ~4 GB Text)",
            kind = LocalAiTaskKind.TEXT,
            supportsVision = false,
            supportsText = true,
            fileName = "Qwen3.5-4B_int8.litertlm",
            downloadUrl = "https://huggingface.co/litert-community/Qwen3.5-4B/resolve/main/Qwen3.5-4B_int8.litertlm",
            sizeBytes = 4_418_863_104L,
            sha256 = "f04cff86142c0ce56b767f655ab41c20f41ce6c3373a053eb717939ec5e27242",
            minRamGb = 8,
            defaultMaxTokens = 2048,
            summaryEn = "Near-lossless ~4 GB class (4.12 GiB / 4.42 GB) Int8 quantization of Qwen3.5 4B. Maximum precision per gigabyte for structured JSON, code, and Russian/English text.",
            summaryRu = "Максимально плотная модель класса ~4 ГБ (4.12 GiB / 4.42 ГБ): почти без потерь Int8-версия Qwen3.5 4B для точной аналитики, JSON, кода и текста."
        ),
        LocalAiModelSpec(
            id = "qwen3-8b-int4",
            title = "Qwen3 8B Mixed Int4 (Text)",
            kind = LocalAiTaskKind.TEXT,
            supportsVision = false,
            supportsText = true,
            fileName = "qwen3_8b_mixed_int4.litertlm",
            downloadUrl = "https://huggingface.co/litert-community/Qwen3-8B/resolve/main/qwen3_8b_mixed_int4.litertlm",
            sizeBytes = 4_887_412_736L,
            sha256 = "cb4e6d0de4bbf6656d177812cf0c6a983967dedd17e7f88e84b901c3a9862a42",
            minRamGb = 8,
            defaultMaxTokens = 2048,
            summaryEn = "Strong 4.55 GiB multilingual 8B text analyzer for accurate summaries, structured JSON extraction, translation, and log inspection.",
            summaryRu = "Сильная многоязычная 8B-модель (4.55 GiB / 4.89 ГБ): точные сводки, структурированный JSON, перевод и разбор логов."
        ),
        LocalAiModelSpec(
            id = "qwen3.5-9b-int4",
            title = "Qwen3.5 9B Mixed Int4 (Text)",
            kind = LocalAiTaskKind.TEXT,
            supportsVision = false,
            supportsText = true,
            fileName = "Qwen3.5-9B_mixed_int4.litertlm",
            downloadUrl = "https://huggingface.co/litert-community/Qwen3.5-9B/resolve/main/Qwen3.5-9B_mixed_int4.litertlm",
            sizeBytes = 6_060_425_216L,
            sha256 = "52261a4bf8bf8f5a9da2a55373868da7c89fa083911ea571c71744a5d88222c4",
            minRamGb = 10,
            defaultMaxTokens = 4096,
            summaryEn = "Next-gen 5.64 GiB hybrid GatedDeltaNet 9B model (95/100 GSM8K). Fast long-document analysis, reasoning, and code review.",
            summaryRu = "Новейшая гибридная 9B-модель Qwen3.5 (5.64 GiB / 6.06 ГБ, 95/100 GSM8K): быстрый анализ длинных текстов, рассуждения и код."
        ),
        LocalAiModelSpec(
            id = "qwen3-14b-int4",
            title = "Qwen3 14B Mixed Int4 (Text)",
            kind = LocalAiTaskKind.TEXT,
            supportsVision = false,
            supportsText = true,
            fileName = "qwen3_14b_mixed_int4.litertlm",
            downloadUrl = "https://huggingface.co/litert-community/Qwen3-14B/resolve/main/qwen3_14b_mixed_int4.litertlm",
            sizeBytes = 8_655_863_808L,
            sha256 = "71de7d58f1b46a3fcba2f7bb700ebcc3c3715877d9a7028d93dd1bcd89bbe946",
            minRamGb = 12,
            defaultMaxTokens = 2048,
            summaryEn = "Heavy 8.06 GiB 14B-parameter text model for deep analytical synthesis, complex Russian/English documents, and multi-step logic.",
            summaryRu = "Тяжёлая 14B-модель (8.06 GiB / 8.66 ГБ) для глубокого анализа сложных документов, русского/английского текста и многошаговой логики."
        ),
        LocalAiModelSpec(
            id = "qwen3.5-9b-int8",
            title = "Qwen3.5 9B Int8 High-Precision (Text)",
            kind = LocalAiTaskKind.TEXT,
            supportsVision = false,
            supportsText = true,
            fileName = "Qwen3.5-9B_int8.litertlm",
            downloadUrl = "https://huggingface.co/litert-community/Qwen3.5-9B/resolve/main/Qwen3.5-9B_int8.litertlm",
            sizeBytes = 9_200_910_336L,
            sha256 = "93b43cc888ab1d59de09acf5f72023ea7dd75657f90924c3d632e323e867cf9e",
            minRamGb = 12,
            defaultMaxTokens = 4096,
            summaryEn = "Near-lossless 8.57 GiB Int8 quantization of Qwen3.5 9B (98/100 GSM8K). Maximum precision for technical, legal, and code analysis.",
            summaryRu = "Высокоточная Int8-версия Qwen3.5 9B (8.57 GiB / 9.20 ГБ, 98/100 GSM8K): минимум потерь при квантовании для точной аналитики и кода."
        ),
        LocalAiModelSpec(
            id = "qwen3.8-27b-int4",
            title = "Qwen3.8 27B Mixed Int4 (Text)",
            kind = LocalAiTaskKind.TEXT,
            supportsVision = false,
            supportsText = true,
            fileName = "Qwen3.8-27B_mixed_int4.litertlm",
            downloadUrl = "https://huggingface.co/litert-community/Qwen3.8-27B/resolve/main/Qwen3.8-27B_mixed_int4.litertlm",
            sizeBytes = 15_379_595_264L,
            sha256 = "c3a33a2c17b57d198849adda94298728375e4d30d5fa522b03e8a5ccb620032e",
            minRamGb = 18,
            defaultMaxTokens = 4096,
            summaryEn = "Desktop-class 14.32 GiB (15.4 GB decimal) Qwen3.8 27B flagship built for LiteRT-LM 0.19.1. Top-tier offline reasoning and analysis on 16-24 GB RAM devices.",
            summaryRu = "Флагманская Qwen3.8 27B (14.32 GiB / 15.4 ГБ, совместима с LiteRT-LM 0.19.1): десктопный уровень офлайн-анализа на устройствах с 18–24 ГБ ОЗУ."
        )
    )

    fun byId(id: String): LocalAiModelSpec? = BUILTIN_MODELS.firstOrNull { it.id == id }
}
