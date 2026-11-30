package com.forgemind.app

import com.forgemind.app.data.model.*
import com.forgemind.app.llm.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.toList
import okhttp3.*
import okhttp3.mockwebserver.*
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.Assert.*
import org.junit.Test
import java.net.*
import java.util.concurrent.TimeUnit

class ProviderProxyTests {
    private fun proxy(server: MockWebServer,auth: Boolean=false)=ProviderProxyConfig(ProviderProxyMode.HTTP,"127.0.0.1",server.port,auth,
        if(auth) "synthetic-user" else "",if(auth) "synthetic-password" else "")
    private fun config(server: MockWebServer,auth: Boolean=false)=ProviderConfig("custom_proxy",baseUrl="http://provider.invalid/v1",modelId="test-model",authMode=ProviderAuthMode.NONE,
        wireProtocolOverride=WireProtocol.OPENAI_COMPAT,proxy=proxy(server,auth))
    private fun client(cfg: ProviderConfig,base: OkHttpClient=OkHttpClient())=LlmHttpFactory.clientForConfig(cfg,base)
    private fun take(server: MockWebServer)=server.takeRequest(5,TimeUnit.SECONDS) ?: error("Expected proxy request")
    private fun failed(block: ()->Unit) {try {block()} catch(_: Exception){return};error("Expected failure")}
    @Test fun explicitHttpProxyReceivesAbsoluteOriginUrlWithoutResolvingOriginLocally() {
        MockWebServer().use { server -> server.start();server.enqueue(MockResponse().setBody("via-proxy"))
            client(config(server)).newCall(Request.Builder().url("http://provider.invalid/v1/chat").build()).execute().use {assertEquals("via-proxy",it.body!!.string())}
            assertEquals("GET http://provider.invalid/v1/chat HTTP/1.1",take(server).requestLine)
        }
    }
    @Test fun directRouteOverridesAnInjectedProxyOnlyForThatProvider() {
        MockWebServer().use { proxy -> MockWebServer().use { origin ->
            proxy.start();origin.start();origin.enqueue(MockResponse().setBody("direct"))
            val base=OkHttpClient.Builder().proxy(Proxy(Proxy.Type.HTTP,InetSocketAddress("127.0.0.1",proxy.port))).build()
            val cfg=ProviderConfig("direct",proxy=ProviderProxyConfig(mode=ProviderProxyMode.DIRECT))
            client(cfg,base).newCall(Request.Builder().url(origin.url("/direct")).build()).execute().use {assertEquals("direct",it.body!!.string())}
            assertEquals("/direct",take(origin).path);assertEquals(0,proxy.requestCount)
            assertEquals(proxy.port,(base.proxy!!.address() as InetSocketAddress).port)
        } }
    }
    @Test fun systemRouteKeepsTheExistingBaseClientPolicy() {
        MockWebServer().use { server -> server.start();server.enqueue(MockResponse().setBody("system"))
            val base=OkHttpClient.Builder().proxy(Proxy(Proxy.Type.HTTP,InetSocketAddress("127.0.0.1",server.port))).build()
            val cfg=ProviderConfig("system")
            client(cfg,base).newCall(Request.Builder().url("http://provider.invalid/system").build()).execute().use {assertEquals("system",it.body!!.string())}
            assertEquals("GET http://provider.invalid/system HTTP/1.1",take(server).requestLine)
        }
    }
    @Test fun refusedProxyNeverFallsBackToReachableDirectOrigin() {
        MockWebServer().use { origin -> origin.start();origin.enqueue(MockResponse().setBody("must not be reached"))
            val closedPort=java.net.ServerSocket(0).use {it.localPort}
            val cfg=ProviderConfig("blocked",proxy=ProviderProxyConfig(ProviderProxyMode.HTTP,"127.0.0.1",closedPort))
            failed {client(cfg).newCall(Request.Builder().url(origin.url("/private")).build()).execute().close()}
            assertEquals(0,origin.requestCount)
        }
    }
    @Test fun http407AuthenticatesOnceAndWrongCredentialsStopWithoutLooping() {
        MockWebServer().use { server -> server.start()
            repeat(2){server.enqueue(MockResponse().setResponseCode(407).setHeader("Proxy-Authenticate","Basic realm=\"test\""))}
            client(config(server,true)).newCall(Request.Builder().url("http://provider.invalid/chat").build()).execute().use {assertEquals(407,it.code)}
            assertNull(take(server).getHeader("Proxy-Authorization"))
            assertEquals(Credentials.basic("synthetic-user","synthetic-password"),take(server).getHeader("Proxy-Authorization"))
            assertEquals(2,server.requestCount)
        }
    }
    @Test fun proxyCredentialCannotAnswerAnOrigin401Challenge() {
        MockWebServer().use { server -> server.start();server.enqueue(MockResponse().setResponseCode(401).setHeader("WWW-Authenticate","Basic realm=\"origin\""))
            client(config(server,true)).newCall(Request.Builder().url("http://provider.invalid/chat").build()).execute().use {assertEquals(401,it.code)}
            val request=take(server);assertNull(request.getHeader("Proxy-Authorization"));assertNull(request.getHeader("Authorization"));assertEquals(1,server.requestCount)
        }
    }
    @Test fun httpsConnectUsesProxyLoginButInnerTlsRequestCannotLeakIt() {
        val held=HeldCertificate.Builder().commonName("provider.invalid").addSubjectAlternativeName("provider.invalid").build()
        val serverCertificates=HandshakeCertificates.Builder().heldCertificate(held).build()
        val clientCertificates=HandshakeCertificates.Builder().addTrustedCertificate(held.certificate).build()
        MockWebServer().use { server ->
            server.useHttps(serverCertificates.sslSocketFactory(),true);server.protocols=listOf(Protocol.HTTP_1_1);server.start()
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.UPGRADE_TO_SSL_AT_END))
            server.enqueue(MockResponse().setBody("secure-result"))
            val base=OkHttpClient.Builder().sslSocketFactory(clientCertificates.sslSocketFactory(),clientCertificates.trustManager).build()
            client(config(server,true),base).newCall(Request.Builder().url("https://provider.invalid/chat")
                .header("Authorization","Bearer synthetic-provider-key").header("Proxy-Authorization","must-not-reach-origin").build()).execute().use {
                assertEquals("secure-result",it.body!!.string())
            }
            val connect=take(server);assertEquals("CONNECT",connect.method)
            assertEquals(Credentials.basic("synthetic-user","synthetic-password"),connect.getHeader("Proxy-Authorization"))
            val origin=take(server);assertEquals("GET",origin.method);assertNull(origin.getHeader("Proxy-Authorization"))
            assertEquals("Bearer synthetic-provider-key",origin.getHeader("Authorization"))
        }
    }
    @Test fun clientCacheSeparatesChangedProxyEndpointCredentialsAndProvider() {
        MockWebServer().use { one -> MockWebServer().use { two ->
            one.start();two.start();val cfg=config(one,true)
            val a=LlmHttpFactory.clientForConfig(cfg);assertSame(a,LlmHttpFactory.clientForConfig(cfg))
            assertNotSame(a,LlmHttpFactory.clientForConfig(cfg.copy(proxy=proxy(two,true))))
            assertNotSame(a,LlmHttpFactory.clientForConfig(cfg.copy(proxy=cfg.proxy.copy(password="changed"))))
            assertNotSame(a,LlmHttpFactory.clientForConfig(cfg.copy(providerId="other")))
            assertSame(LlmHttpFactory.streamingClient,LlmHttpFactory.clientForConfig(ProviderConfig("legacy")))
        } }
    }
    @Test fun everyModelWireProtocolAndAuxiliaryRequestUsesItsOwnProxy()=runBlocking {
        val bodies=linkedMapOf(
            WireProtocol.OPENAI_COMPAT to "data: {\"choices\":[{\"delta\":{\"content\":\"OK\"}}]}\n\ndata: [DONE]\n\n",
            WireProtocol.OPENAI_RESPONSES to "event: response.output_text.delta\ndata: {\"type\":\"response.output_text.delta\",\"delta\":\"OK\"}\n\nevent: response.completed\ndata: {\"type\":\"response.completed\",\"response\":{\"status\":\"completed\"}}\n\n",
            WireProtocol.ANTHROPIC to "event: content_block_delta\ndata: {\"type\":\"content_block_delta\",\"index\":0,\"delta\":{\"type\":\"text_delta\",\"text\":\"OK\"}}\n\nevent: message_stop\ndata: {\"type\":\"message_stop\"}\n\n",
            WireProtocol.GEMINI to "data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"OK\"}]},\"finishReason\":\"STOP\"}]}\n\n",
            WireProtocol.OLLAMA_NATIVE to "{\"message\":{\"content\":\"OK\"},\"done\":true}\n")
        for((protocol,body) in bodies) MockWebServer().use { server ->
            server.start();server.enqueue(MockResponse().setHeader("Content-Type",if(protocol==WireProtocol.OLLAMA_NATIVE) "application/x-ndjson" else "text/event-stream").setBody(body))
            val cfg=config(server).copy(wireProtocolOverride=protocol)
            val result=LlmRouter().completeOnce(cfg,"system","question",allowPartial=false)
            assertEquals("protocol=$protocol ${result.exceptionOrNull()}","OK",result.getOrNull())
            assertTrue(take(server).requestLine.contains("provider.invalid"))
        }
    }
    @Test fun modelDiscoveryUsesTheSelectedProxyForACustomModelsEndpoint()=runBlocking {
        MockWebServer().use { server -> server.start();server.enqueue(MockResponse().setBody("""{"data":[{"id":"synthetic-model"}]}"""))
            val result=ModelScanner().scanModels(config(server).copy(modelsEndpointUrl="http://catalog.invalid/models"))
            assertEquals("synthetic-model",result.getOrThrow().single().id)
            assertEquals("GET http://catalog.invalid/models HTTP/1.1",take(server).requestLine)
        }
    }
    @Test fun proxyCredentialsAreRedactedFromUpstreamErrorsAndModelDiscoveryFailures()=runBlocking {
        MockWebServer().use { server -> server.start()
            server.enqueue(MockResponse().setResponseCode(400).setBody("synthetic-user synthetic-password "+Credentials.basic("synthetic-user","synthetic-password")))
            val events=LlmRouter().streamChat(config(server,true),listOf(LlmWireMessage(LlmRole.USER,"hello")),emptyList()).toList()
            val error=events.filterIsInstance<LlmStreamEvent.Error>().single();assertFalse(error.message.contains("synthetic-password"));assertFalse(error.message.contains("synthetic-user"))
            server.enqueue(MockResponse().setResponseCode(400).setBody("synthetic-password"))
            val failure=ModelScanner().scanModels(config(server,true).copy(modelsEndpointUrl="http://provider.invalid/models")).exceptionOrNull()
            assertNotNull(failure);assertFalse(failure!!.toString().contains("synthetic-password"))
        }
    }
    @Test fun stoppingProxiedModelRequestCancelsTheSocket()=runBlocking {
        MockWebServer().use { server -> server.start();server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            val task=async(Dispatchers.IO) {LlmRouter().completeOnce(config(server),"s","q")}
            withContext(Dispatchers.IO) {take(server)}
            withTimeout(5000) {task.cancelAndJoin()};assertTrue(task.isCancelled)
        }
    }
    @Test fun generatedImageDownloadUsesTheRequestOwningProviderProxy() {
        MockWebServer().use { server -> server.start();val bytes=byteArrayOf(0x89.toByte(),0x50,0x4e,0x47,13,10,26,10)+ByteArray(32)
            server.enqueue(MockResponse().setBody(okio.Buffer().write(bytes)))
            val root=java.nio.file.Files.createTempDirectory("fm-proxy-media").toFile()
            try {
                val context=object:android.content.ContextWrapper(null){override fun getFilesDir()=root}
                val attachment=LlmHttpFactory.saveGeneratedImageAttachment(context,"http://media.invalid/image.png",httpClient=client(config(server)))
                assertNotNull(attachment);assertArrayEquals(bytes,java.io.File(attachment!!.localPath).readBytes())
                assertEquals("GET http://media.invalid/image.png HTTP/1.1",take(server).requestLine)
            } finally {root.deleteRecursively()}
        }
    }
    @Test fun stoppingGeneratedImageDownloadCancelsTheReadWithoutSavingAPartialFile()=runBlocking {
        MockWebServer().use { server -> server.start();server.enqueue(MockResponse().setBody("x".repeat(64)).throttleBody(1,1,TimeUnit.SECONDS))
            val root=java.nio.file.Files.createTempDirectory("fm-proxy-media-stop").toFile()
            try {
                val context=object:android.content.ContextWrapper(null){override fun getFilesDir()=root}
                val task=async(Dispatchers.IO) {LlmHttpFactory.saveGeneratedImageAttachment(context,"http://media.invalid/image.png",httpClient=client(config(server)),requestJob=currentCoroutineContext()[Job])}
                withContext(Dispatchers.IO) {take(server)}
                withTimeout(5000) {task.cancelAndJoin()};assertTrue(task.isCancelled)
                assertTrue(root.walkTopDown().none {it.isFile})
            } finally {root.deleteRecursively()}
        }
    }
    @Test fun explicitProxyDoesNotChangeJvmWideNetworkingPolicy() {
        val selector=ProxySelector.getDefault();val authenticatorGetter=java.net.Authenticator::class.java.getMethod("getDefault")
        val authenticator=authenticatorGetter.invoke(null)
        val properties=listOf("http.proxyHost","http.proxyPort","https.proxyHost","socksProxyHost").associateWith(System::getProperty)
        MockWebServer().use { server ->server.start();client(config(server,true));client(config(server).copy(proxy=ProviderProxyConfig(ProviderProxyMode.SOCKS5,"127.0.0.1",server.port)))}
        assertSame(selector,ProxySelector.getDefault());assertSame(authenticator,authenticatorGetter.invoke(null))
        for((name,value) in properties) assertEquals(value,System.getProperty(name))
    }    @Test fun socks5ForwardsAnUnresolvedDestinationToTheProxyWithoutGlobalAuthentication() {
        val listener=java.net.ServerSocket(0,1,InetAddress.getByName("127.0.0.1"))
        val received=java.util.concurrent.CompletableFuture<Pair<String,String>>()
        val worker=Thread {
            try { listener.accept().use { socket ->
                socket.soTimeout=5000
                val input=java.io.DataInputStream(socket.getInputStream());val output=socket.getOutputStream()
                assertEquals(5,input.readUnsignedByte());val methods=ByteArray(input.readUnsignedByte());input.readFully(methods)
                assertTrue(methods.contains(0.toByte()));output.write(byteArrayOf(5,0));output.flush()
                assertEquals(5,input.readUnsignedByte());assertEquals(1,input.readUnsignedByte());assertEquals(0,input.readUnsignedByte())
                assertEquals(3,input.readUnsignedByte());val name=ByteArray(input.readUnsignedByte());input.readFully(name)
                input.readUnsignedShort()
                output.write(byteArrayOf(5,0,0,1,127,0,0,1,0,80));output.flush()
                val reader=socket.getInputStream().bufferedReader();val request=reader.readLine()
                while(reader.readLine().orEmpty().isNotEmpty()) { }
                output.write("HTTP/1.1 200 OK\r\nContent-Length: 8\r\nConnection: close\r\n\r\nvia-sock".toByteArray());output.flush()
                received.complete(name.toString(Charsets.UTF_8) to request)
            } } catch(error: Throwable) {received.completeExceptionally(error)}
        }.apply {isDaemon=true;start()}
        try {
            val cfg=ProviderConfig("socks",proxy=ProviderProxyConfig(ProviderProxyMode.SOCKS5,"127.0.0.1",listener.localPort))
            client(cfg).newCall(Request.Builder().url("http://unresolved-provider.invalid/chat").build()).execute().use {assertEquals("via-sock",it.body!!.string())}
            val (host,request)=received.get(5,TimeUnit.SECONDS)
            assertEquals("unresolved-provider.invalid",host);assertEquals("GET /chat HTTP/1.1",request)
        } finally {listener.close();worker.join(5000)}
    }

}
