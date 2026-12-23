package com.forgemind.app

import com.forgemind.app.data.db.ChatSessionEntity
import com.forgemind.app.ui.ChatInteractionRouter
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class ChatInteractionRouterTests {
    @Test fun forwardingReturnsTheNativeResultAndNeverCallsTheLegacyProvider()=runBlocking {
        var forwards=0; var ordinaryCalls=0
        val result=ChatInteractionRouter.dispatch("spark",{spark()},
            spark={forwards++; "forwarded_to_live"},ordinary={ordinaryCalls++; "text"})
        assertEquals("forwarded_to_live",result)
        assertEquals(1,forwards);assertEquals(0,ordinaryCalls)
    }
    private fun spark()=ChatSessionEntity(id="spark",title="Live",chatMode="spark",providerId="openrouter",modelId="legacy-text")
    @Test fun loadingSparkNeverFallsBackToItsLegacyTextProvider()=runBlocking {
        val header=CompletableDeferred<ChatSessionEntity>();val calls=mutableListOf<String>()
        val work=launch {ChatInteractionRouter.dispatch("spark",{header.await()},
            spark={calls.add("live")},ordinary={calls.add("ordinary")})}
        yield();assertTrue(calls.isEmpty())
        header.complete(spark());work.join()
        assertEquals(listOf("live"),calls)
    }
    @Test fun aDeletedChatOrWrongIdentityCannotSelectAnOrdinaryFallback()=runBlocking {
        for(target in listOf(null,spark().copy(id="other"))) {
            var called=false
            try {
                ChatInteractionRouter.dispatch("spark",{target},spark={called=true},ordinary={called=true})
                fail("Missing/wrong identity must fail before either sender")
            } catch(_:IllegalStateException) { }
            assertFalse(called)
        }
    }
    @Test fun ordinaryChatStillSelectsOnlyItsNormalSender()=runBlocking {
        val target=spark().copy(chatMode="chat");val calls=mutableListOf<String>()
        ChatInteractionRouter.dispatch("spark",{target},spark={calls.add("live")},ordinary={calls.add(it.providerId)})
        assertEquals(listOf("openrouter"),calls)
    }
    @Test fun awaitedDatabaseReadRetainsTheCapturedTargetRatherThanTheForegroundChat()=runBlocking {
        val target=spark();var foreground="spark";val captured=foreground
        val header=CompletableDeferred<ChatSessionEntity>();var delivered=""
        val work=launch {ChatInteractionRouter.dispatch(captured,{id->assertEquals("spark",id);header.await()},
            spark={delivered=it.id},ordinary={fail("Wrong runtime")})}
        yield();foreground="ordinary";header.complete(target);work.join()
        assertEquals("ordinary",foreground);assertEquals("spark",delivered)
    }
}
