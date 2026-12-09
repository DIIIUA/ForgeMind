package com.forgemind.app.llm

import com.forgemind.app.data.model.ProviderConfig
import com.forgemind.app.data.model.ProviderProxyConfig
import com.forgemind.app.data.model.ProviderProxyMode
import com.forgemind.app.data.model.ProviderType

/**
 * Determines whether a provider configuration targets only a local/private LAN endpoint
 * without routing through an external proxy.
 *
 * Unlike loose prefix checks, this strictly parses IPv4/IPv6 literals so hostnames like
 * `127.evil.com`, `10.example.com`, or public IPv6 literals are never misclassified as local.
 */
object ProviderLocalityPolicy {

    fun isLocalOrPrivate(config: ProviderConfig): Boolean {
        if (hasExternalProxy(config.proxy)) return false
        val defaultUrl = ProviderType.fromId(config.providerId).defaultBaseUrl
        val resolved = LlmHttpFactory.resolveEndpointUrl(config, defaultUrl) { it }
        return isStrictlyLocalHost(resolved)
    }

    fun hasExternalProxy(proxy: ProviderProxyConfig): Boolean {
        if (proxy.mode != ProviderProxyMode.HTTP && proxy.mode != ProviderProxyMode.SOCKS5) {
            return false
        }
        val host = proxy.host.trim()
        if (host.isEmpty()) return true
        return !isStrictlyLocalHost(host)
    }

    fun isStrictlyLocalHost(rawHostOrUrl: String): Boolean {
        val trimmed = rawHostOrUrl.trim().removeSuffix("#").trim()
        if (trimmed.isBlank()) return false

        // Bare IPv6 literal without brackets (e.g. from ProviderProxyConfig.host like "::1" or "2606:4700::1111")
        if (!trimmed.contains("://") && !trimmed.contains('/') && trimmed.count { it == ':' } >= 2) {
            return isLocalIpv6(trimmed.removePrefix("[").removeSuffix("]").lowercase())
        }

        val h = LlmHttpFactory.extractHostFromRawUrl(trimmed)
            .trim()
            .removePrefix("[")
            .removeSuffix("]")
            .trimEnd('.')
            .lowercase()
        if (h.isBlank()) return false

        if (h == "localhost" || h.endsWith(".localhost")) return true

        // IPv6 literal check (must NOT fall through to the single-label LAN name check)
        if (h.contains(':')) {
            return isLocalIpv6(h)
        }

        // Strict IPv4 literal check
        parseIpv4(h)?.let { octets ->
            return isLocalIpv4(octets)
        }

        // Reject spoofs that start with digits+dots followed by a public TLD (e.g. 127.evil.com)
        if (h.endsWith(".local") || h.endsWith(".lan") || h.endsWith(".home") ||
            h.endsWith(".internal") || h.endsWith(".home.arpa") || h.endsWith(".localdomain")
        ) {
            return true
        }

        // Single-label LAN hostname (e.g. "desktop-pc" or "ollama-box"), rejecting pure-numeric decimal IP tricks
        if (!h.contains('.') && h.any(Char::isLetter) && h.all { it.isLetterOrDigit() || it == '-' || it == '_' }) {
            return true
        }

        return false
    }

    fun blockedByLocalOnlyMessage(config: ProviderConfig): String =
        "Local-only mode blocked external provider '${config.providerId}' (0 requests sent)."

    /**
     * Resolves which provider/model compaction should use while guaranteeing that a local/LAN chat
     * (or any chat in local-only mode) never silently ships history to an external/cloud compaction provider.
     */
    fun resolveCompactionTarget(
        active: ProviderConfig,
        settings: com.forgemind.app.data.model.AgentSettings,
        providers: Map<String, ProviderConfig>
    ): Pair<String, String> {
        val rawId = settings.compactProviderId.ifBlank { active.providerId }
        val activeIsLocal = isLocalOrPrivate(active)
        val requestedCfg = providers[rawId]
        val blockedExternalCompact = settings.compactProviderId.isNotBlank() &&
            (settings.localOnlyMode || activeIsLocal) &&
            (requestedCfg == null || !isLocalOrPrivate(requestedCfg))
        val targetProviderId = if (blockedExternalCompact) active.providerId else rawId
        val targetConfigured = providers[targetProviderId]
        val targetModelId = if (blockedExternalCompact) {
            active.modelId
        } else {
            settings.compactModelId.ifBlank {
                if (settings.compactProviderId.isBlank()) active.modelId
                else targetConfigured?.modelId ?: active.modelId
            }
        }
        return targetProviderId to targetModelId
    }

    /**
     * Live guard applied right before executing or prompting a fallback step:
     * - In local-only mode, any non-local target is unconditionally rejected (`null`).
     * - Outside local-only mode, crossing from local/LAN to an external/cloud provider
     *   always requires explicit user confirmation (`mandatoryGuard = true`, `crossesToExternal = true`),
     *   even when `askBeforeModelFallback == false`.
     */
    fun guardFallbackStep(
        fromConfig: ProviderConfig,
        toConfig: ProviderConfig,
        rawStep: com.forgemind.app.agent.FallbackStep,
        localOnlyMode: Boolean
    ): com.forgemind.app.agent.FallbackStep? {
        val fromIsLocal = isLocalOrPrivate(fromConfig)
        val toIsLocal = isLocalOrPrivate(toConfig)
        if (localOnlyMode && (!fromIsLocal || !toIsLocal)) return null
        val crossesToExternal = rawStep.crossesToExternal || (fromIsLocal && !toIsLocal)
        return if (crossesToExternal) {
            rawStep.copy(
                requiresConfirmation = true,
                mandatoryGuard = true,
                crossesToExternal = true
            )
        } else {
            rawStep
        }
    }

    private fun parseIpv4(host: String): IntArray? {
        val parts = host.split('.')
        if (parts.size != 4) return null
        val out = IntArray(4)
        for (i in 0 until 4) {
            val part = parts[i]
            if (part.isEmpty() || part.length > 3 || !part.all(Char::isDigit)) return null
            val v = part.toIntOrNull() ?: return null
            if (v !in 0..255) return null
            out[i] = v
        }
        return out
    }

    private fun isLocalIpv4(o: IntArray): Boolean {
        val a = o[0]
        val b = o[1]
        if (a == 127) return true                         // 127.0.0.0/8 loopback
        if (a == 10) return true                          // 10.0.0.0/8 RFC1918
        if (a == 192 && b == 168) return true             // 192.168.0.0/16 RFC1918
        if (a == 172 && b in 16..31) return true          // 172.16.0.0/12 RFC1918
        if (a == 169 && b == 254) return true             // 169.254.0.0/16 link-local
        if (a == 100 && b in 64..127) return true         // 100.64.0.0/10 Tailscale / CGNAT
        if (a == 0 && b == 0 && o[2] == 0 && o[3] == 0) return true // 0.0.0.0 local bind
        return false
    }

    private fun isLocalIpv6(raw: String): Boolean {
        // Strip optional IPv6 zone index (e.g. fe80::1%wlan0)
        val clean = raw.substringBefore('%')
        if (clean == "::1" || clean == "::" || clean == "0:0:0:0:0:0:0:1" || clean == "0:0:0:0:0:0:0:0") {
            return true
        }
        // IPv4-mapped IPv6 (e.g. ::ffff:127.0.0.1 or ::ffff:192.168.1.10)
        if (clean.startsWith("::ffff:")) {
            parseIpv4(clean.removePrefix("::ffff:"))?.let { return isLocalIpv4(it) }
        }
        val firstGroup = clean.substringBefore(':')
        if (firstGroup.length in 1..4 && firstGroup.all { it in '0'..'9' || it in 'a'..'f' }) {
            val v = firstGroup.toInt(16)
            // fc00::/7 Unique Local Address (fc00..fdff)
            if ((v and 0xfe00) == 0xfc00) return true
            // fe80::/10 Link-Local (fe80..febf)
            if ((v and 0xffc0) == 0xfe80) return true
        }
        return false
    }
}
