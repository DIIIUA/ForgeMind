package com.forgemind.app.voice

import com.forgemind.app.data.model.*

/** An editor action only. Never run as a migration or while opening/saving a stored connection. */
object SpeechCatalogFormatChange {
    fun hasOverrides(o: SpeechHttpOptions): Boolean = listOf(o.modelsPath, o.voicesPath,
        o.modelsListPath, o.voicesListPath, o.modelIdField, o.voiceIdField, o.labelField).any(String::isNotBlank) ||
        o.catalogDialect != SpeechCatalogDialect.AUTO

    fun apply(o: SpeechHttpOptions, protocol: SpeechHttpProtocol, resetCatalogs: Boolean): SpeechHttpOptions =
        if(!resetCatalogs) o.copy(protocol = protocol,
            catalogDialect = if(protocol != o.protocol) SpeechCatalogDialect.AUTO else o.catalogDialect) else o.copy(protocol = protocol,
            catalogDialect = SpeechCatalogDialect.AUTO, modelsPath = "", voicesPath = "",
            modelsListPath = "", voicesListPath = "", modelIdField = "", voiceIdField = "", labelField = "")
}
