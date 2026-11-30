package com.forgemind.app

import com.forgemind.app.data.sync.*
import org.junit.Assert.*
import org.junit.Test
import java.io.*
import java.util.UUID

class HistorySyncCipherTests {
    private fun key()=HistorySyncKey.fromMaterial(ByteArray(32){it.toByte()})
    private fun encrypt(bytes:ByteArray,context:String="workspace/snapshot/object")=key().use{key->
        ByteArrayOutputStream().use{out->HistorySyncCipher.encrypt(bytes.inputStream(),out,key,context);out.toByteArray()}}
    private fun decrypt(bytes:ByteArray,context:String="workspace/snapshot/object")=key().use{key->
        ByteArrayOutputStream().use{out->HistorySyncCipher.decrypt(bytes.inputStream(),out,key,context);out.toByteArray()}}
    private fun rejected(bytes:ByteArray,context:String="workspace/snapshot/object") {
        try{decrypt(bytes,context);fail("Expected authenticated rejection")}catch(_:Exception){}
    }
    @Test fun emptyAndExactChunkBoundariesRequireAndVerifyTheFinalFrame() {
        for(size in listOf(0,1,65535,65536,65537,131072)){val bytes=ByteArray(size){(it*37).toByte()};assertArrayEquals(bytes,decrypt(encrypt(bytes)))}
    }
    @Test fun longUnicodeContentAndThinkingBeyondSettingsCipherLimitRemainExact() {
        val body=("回答🙂Размышление\n".repeat(700000)+"BODY_THINKING_END").toByteArray()
        assertTrue(body.size>16*1024*1024);assertArrayEquals(body,decrypt(encrypt(body)))
    }
    @Test fun everyTruncationOfSmallCiphertextIsRejected() {
        val bytes=encrypt("complete response".toByteArray());for(length in bytes.indices)rejected(bytes.copyOf(length))
    }
    @Test fun wrongObjectPurposeAndWorkspaceCannotReuseAnAuthenticatedSnapshot() {
        val bytes=encrypt(ByteArray(90000));rejected(bytes,"other/snapshot/object");rejected(bytes,"workspace/head/object")
    }
    @Test fun changedHeaderCiphertextAndFinalTagAllFail() {
        val bytes=encrypt(ByteArray(90000){it.toByte()})
        for(position in listOf(0,8,24,32,500,bytes.lastIndex)){val changed=bytes.copyOf();changed[position]=(changed[position].toInt() xor 1).toByte();rejected(changed)}
    }
    @Test fun appendedBytesAndDroppedFinalFrameAreRejected() {
        val bytes=encrypt(ByteArray(100));rejected(bytes+byteArrayOf(0));rejected(bytes.copyOf(bytes.size-20))
    }
    @Test fun swappingOrRepeatingChunksCannotProduceAValidDifferentHistory() {
        val bytes=encrypt(ByteArray(131072){(it/65536).toByte()});val frame=65536+20
        val swapped=bytes.copyOfRange(0,28)+bytes.copyOfRange(28+frame,28+2*frame)+bytes.copyOfRange(28,28+frame)+bytes.copyOfRange(28+2*frame,bytes.size)
        rejected(swapped)
        rejected(bytes.copyOfRange(0,28+frame)+bytes.copyOfRange(28,28+frame)+bytes.copyOfRange(28+2*frame,bytes.size))
    }
    @Test fun eachEncryptionUsesFreshObjectKeyMaterialAndNoncePrefix() {
        val plain="same record".toByteArray();val a=encrypt(plain);val b=encrypt(plain);assertFalse(a.contentEquals(b));assertArrayEquals(plain,decrypt(a));assertArrayEquals(plain,decrypt(b))
    }
    @Test fun closedKeyCannotBeUsedAndToStringContainsNoMaterial() {
        val k=key();assertEquals("HistorySyncKey(redacted)",k.toString());k.close()
        try{HistorySyncCipher.encrypt(ByteArrayInputStream(byteArrayOf(1)),ByteArrayOutputStream(),k,"context");fail()}catch(_:IllegalStateException){}
    }
    @Test fun workspacePasswordDerivationIsPortableAndDoesNotConsumeTheBorrowedPassword() {
        val workspace=UUID.randomUUID().toString();val password="synthetic-owner-password".toCharArray()
        val encrypted=HistorySyncKey.fromPassword(workspace,password).use{key->ByteArrayOutputStream().use{out->
            HistorySyncCipher.encrypt("END".byteInputStream(),out,key,"context");out.toByteArray()}}
        HistorySyncKey.fromPassword(workspace,password).use{key->val out=ByteArrayOutputStream();HistorySyncCipher.decrypt(encrypted.inputStream(),out,key,"context");assertEquals("END",out.toString("UTF-8"))}
        assertEquals("synthetic-owner-password",String(password));password.fill('\u0000')
    }
    @Test fun cancellationDoesNotReportAnAuthenticatedCompleteStream() {
        var calls=0
        try{key().use{HistorySyncCipher.encrypt(ByteArrayInputStream(ByteArray(200000)),ByteArrayOutputStream(),it,"context"){if(++calls>3)throw InterruptedIOException()}};fail()}catch(_:InterruptedIOException){}
    }
}
