package com.forgemind.app.llm

import java.io.IOException
import okhttp3.Interceptor
import okhttp3.Response

/** Explicit HTTP endpoints remain supported. An HTTPS call must never replay over HTTP. */
internal object HttpsRedirectPolicy : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        if (chain.call().request().url.isHttps && !chain.request().url.isHttps) {
            // Do not quote a URL, headers or a server response in this diagnostic.
            throw IOException("HTTPS_DOWNGRADE_BLOCKED")
        }
        return chain.proceed(chain.request())
    }
}
