package com.forgemind.app

import com.forgemind.app.data.sync.*
import kotlinx.coroutines.*
import okhttp3.mockwebserver.*
import okio.Buffer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit

class HistorySyncTransportTests {
    @get:Rule val temp=TemporaryFolder()
    private fun config(server:MockWebServer)=HistorySyncRemoteConfig(server.url("/").toString(),"user",UUID.randomUUID().toString())
    private fun ref(bytes:ByteArray)=HistorySyncObjectRef(UUID.randomUUID().toString()+".snapshot",HistorySyncHashes.bytes(bytes),bytes.size.toLong())
    @Test fun productionConfigRefusesHttpUrlCredentialsQueryAndFragment() {
        val id=UUID.randomUUID().toString()
        for(url in listOf("http://example.com/","https://user:pass@example.com/","https://example.com/?token=x","https://example.com/#x")) {
            try{HistorySyncRemoteConfig(url,workspace=id).validate();fail()}catch(_:IllegalArgumentException){}
        }
        HistorySyncRemoteConfig("https://example.com/dav/",workspace=id).validate()
    }
    @Test fun missingOrWeakEtagsNeverAuthorizeAnUnconditionalRootWrite()=runBlocking {
        MockWebServer().use{server->server.start();val transport=HistorySyncTransport(allowLoopbackForTests=true);val config=config(server)
            for(tag in listOf(null,"W/\"old\"","unquoted","\"bad\nvalue\"")) {
                if(tag?.contains('\n')==true){try{transport.validateEtag(tag);fail()}catch(_:IllegalArgumentException){};continue}
                val response=MockResponse().setBody("cipher");if(tag!=null)response.setHeader("ETag",tag);server.enqueue(response)
                try{transport.root(config,"private");fail()}catch(_:Exception){}
            }
        }
    }
    @Test fun redirectsDoNotForwardCredentialsOrFollowAnotherLocation()=runBlocking {
        MockWebServer().use{server->server.start();server.enqueue(MockResponse().setResponseCode(302).setHeader("Location","https://example.invalid/private"))
            try{HistorySyncTransport(allowLoopbackForTests=true).root(config(server),"private-password");fail()}catch(e:HistorySyncHttpFailure){assertEquals(302,e.code)}
            assertEquals(1,server.requestCount);assertTrue(server.takeRequest().getHeader("Authorization")!!.startsWith("Basic "))
        }
    }
    @Test fun rootCasUsesStrongIfMatchAndReadbackBeforeReportingPublication()=runBlocking {
        MockWebServer().use{server->server.start();server.enqueue(MockResponse().setResponseCode(204));server.enqueue(MockResponse().setBody("new").setHeader("ETag","\"next\""))
            val transport=HistorySyncTransport(allowLoopbackForTests=true)
            assertEquals("\"next\"",transport.compareAndSetRoot(config(server),"password","\"old\"","new".toByteArray()))
            val put=server.takeRequest();assertEquals("\"old\"",put.getHeader("If-Match"));assertNull(put.getHeader("If-None-Match"));assertEquals("GET",server.takeRequest().method)
        }
    }
    @Test fun initialRootCreationAnd412HaveNoBlindOverwriteFallback()=runBlocking {
        MockWebServer().use{server->server.start();server.enqueue(MockResponse().setResponseCode(412));val transport=HistorySyncTransport(allowLoopbackForTests=true)
            try{transport.compareAndSetRoot(config(server),"",null,byteArrayOf(1));fail()}catch(_:HistorySyncHeadChanged){}
            assertEquals("*",server.takeRequest().getHeader("If-None-Match"));assertEquals(1,server.requestCount)
        }
    }
    @Test fun corruptedOrTruncatedDownloadRemovesOnlyTheNewOwnedTemporaryFile()=runBlocking {
        MockWebServer().use{server->server.start();server.enqueue(MockResponse().setBody("wrong"));val destination=File(temp.root,"new")
            try{HistorySyncTransport(allowLoopbackForTests=true).download(config(server),"",ref("right".toByteArray()),destination);fail()}catch(_:IllegalStateException){}
            assertFalse(destination.exists())
            destination.writeText("EXISTING_END")
            try{HistorySyncTransport(allowLoopbackForTests=true).download(config(server),"",ref("right".toByteArray()),destination);fail()}catch(_:IllegalArgumentException){}
            assertEquals("EXISTING_END",destination.readText());assertEquals(1,server.requestCount)
        }
    }
    @Test fun immutableUploadRetryRequiresExactReadbackEvenAfter412()=runBlocking {
        MockWebServer().use{server->server.start();val bytes="ciphertext".toByteArray();val file=temp.newFile().also{it.writeBytes(bytes)}
            server.enqueue(MockResponse().setResponseCode(412));server.enqueue(MockResponse().setBody(Buffer().write(bytes)))
            HistorySyncTransport(allowLoopbackForTests=true).upload(config(server),"",ref(bytes),file)
            assertEquals("*",server.takeRequest().getHeader("If-None-Match"));assertEquals("GET",server.takeRequest().method)
        }
    }
    @Test fun cancellationJoinsTheResponseConsumerBeforeOwnedFileCleanup()=runBlocking {
        MockWebServer().use{server->server.start();val bytes=ByteArray(200000)
            server.enqueue(MockResponse().setBody(Buffer().write(bytes)).throttleBody(1024,50,TimeUnit.MILLISECONDS))
            val destination=File(temp.root,"cancelled")
            val task=launch(Dispatchers.IO){HistorySyncTransport(allowLoopbackForTests=true).download(config(server),"",ref(bytes),destination)}
            assertNotNull(server.takeRequest(5,TimeUnit.SECONDS));task.cancelAndJoin()
            assertFalse(destination.exists());delay(100);assertFalse(destination.exists())
        }
    }
    @Test fun genuineSocketFailureIsNotMisreportedAsUserCancellation()=runBlocking {
        MockWebServer().use{server->server.start();val bytes=ByteArray(100000)
            server.enqueue(MockResponse().setBody(Buffer().write(bytes)).setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY))
            val destination=File(temp.root,"network-failure")
            try{HistorySyncTransport(allowLoopbackForTests=true).download(config(server),"",ref(bytes),destination);fail()}catch(_:java.io.IOException){}
            currentCoroutineContext().ensureActive();assertFalse(destination.exists())
        }
    }

}
