package com.forgemind.termuxbridge

import java.io.File

object BridgeEnvironment {
    private val ephemeral = setOf("TMUX", "TMUX_PANE", "SHLVL", "OLDPWD")
    private val inherited = setOf("ANDROID_ROOT", "ANDROID_DATA", "ANDROID_STORAGE", "ANDROID_ART_ROOT",
        "ANDROID_I18N_ROOT", "ANDROID_TZDATA_ROOT", "ANDROID_RUNTIME_ROOT", "BOOTCLASSPATH",
        "DEX2OATBOOTCLASSPATH", "EXTERNAL_STORAGE", "SECONDARY_STORAGE", "ASEC_MOUNTPOINT",
        "TERMUX_VERSION", "TERMUX_APK_RELEASE", "TZ")
    private val reserved = setOf("HOME", "PREFIX", "TMPDIR", "PATH", "ENV", "BASH_ENV", "IFS")
    fun clean(values: Map<String, String>) = values.filterKeys { it !in ephemeral }
    fun build(extra: Map<String, String> = emptyMap()): Map<String, String> =
        compose(System.getenv(), extra, File("${TermuxBridgeService.PREFIX}/lib/libtermux-exec.so").isFile)

    internal fun compose(parent: Map<String,String>, extra: Map<String,String>, termuxExec: Boolean): Map<String,String> {
        require(extra.size <= 128 && extra.entries.sumOf { it.key.length + it.value.length } <= 64_000)
        require(extra.all { (key,value) -> key.matches(Regex("[A-Za-z_][A-Za-z0-9_]*")) && '\u0000' !in value })
        val prefix = TermuxBridgeService.PREFIX
        return parent.filterKeys { it in inherited }.toMutableMap().apply {
            put("TERM", "xterm-256color"); put("COLORTERM", "truecolor"); put("LANG", "en_US.UTF-8")
            putAll(clean(extra).filterKeys { it !in reserved && it !in inherited && !it.startsWith("LD_") })
            put("HOME", TermuxBridgeService.HOME); put("PREFIX", prefix)
            put("TMPDIR", "$prefix/tmp"); put("PATH", "$prefix/bin:/system/bin:/system/xbin")
            if (termuxExec) put("LD_PRELOAD", "$prefix/lib/libtermux-exec.so")
        }
    }
}
