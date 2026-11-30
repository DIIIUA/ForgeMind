package com.forgemind.app

import com.forgemind.app.web.CredentialBrowserScripts
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class CredentialBrowserTests {
    @Test fun quotedValuesCannotEscapeTheSetterArgument() {
        val value="quote\";alert('unexpected');\\\n\t🚀"
        val selector="input[name=\"account\"]"
        val script=CredentialBrowserScripts.fill("https://example.org",selector,value,false)
        assertTrue(script.contains("setter.call(e,"+JsonPrimitive(value)+");"))
        assertTrue(script.contains("document.querySelector("+JsonPrimitive(selector)+")"))
        assertFalse(script.contains(".submit("));assertFalse(script.contains("console.log"))
    }
    @Test fun privateFieldDetectionAndScreenshotQueriesDoNotReadValues() {
        assertTrue(CredentialBrowserScripts.hasProtectedFields.contains("data-fm-private"))
        assertFalse(CredentialBrowserScripts.protectedRects.contains(".value"))
        assertTrue(CredentialBrowserScripts.protectedRects.contains("getBoundingClientRect"))
    }
    @Test fun browserContractFixturesUseTheActualScriptBuilder() {
        val value="SYNTHETIC\";globalThis.injected=true;//\n🚀"
        val fixtures=buildJsonObject {
            put("value",value)
            put("fill",CredentialBrowserScripts.fill("https://example.org","#login",value,false))
            put("password",CredentialBrowserScripts.fill("https://example.org","#login",value,true))
            put("protected",CredentialBrowserScripts.hasProtectedFields)
            put("rects",CredentialBrowserScripts.protectedRects)
        }
        val output=java.io.File("build/credential-contract-fixtures.json")
        output.parentFile?.mkdirs();output.writeText(fixtures.toString())
    }
}
