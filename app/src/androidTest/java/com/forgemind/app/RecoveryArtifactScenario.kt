package com.forgemind.app

import android.app.Activity
import android.app.Instrumentation
import android.content.Context
import android.content.ContextWrapper
import android.os.Bundle
import com.forgemind.app.data.archive.ArchiveImportActivity
import com.forgemind.app.data.recovery.*
import kotlinx.coroutines.*
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID

/** Compiled scenario only until explicitly run. Isolated paths; all chat-database callbacks must remain unused. */
class RecoveryArtifactScenarioRunner:Instrumentation() {
    override fun onCreate(arguments:Bundle?){super.onCreate(arguments);start()}
    override fun onStart() {
        val report=Bundle()
        try {
            check(android.os.Build.HARDWARE in setOf("ranchu","goldfish")){"Synthetic data: emulator only"}
            runBlocking(Dispatchers.IO) {
                val root=File(targetContext.noBackupFilesDir,"qa-retained-${UUID.randomUUID()}").apply{check(mkdirs())}
                val isolated=object:ContextWrapper(targetContext) {
                    override fun getApplicationContext():Context=this
                    override fun getFilesDir()=File(root,"files").apply{mkdirs()}
                    override fun getCacheDir()=File(root,"cache").apply{mkdirs()}
                    override fun getNoBackupFilesDir()=File(root,"no-backup").apply{mkdirs()}
                    override fun getDatabasePath(name:String)=File(File(root,"databases").apply{mkdirs()},name)
                }
                try {
                    val privateRoot=File(isolated.noBackupFilesDir,"storage-recovery").apply{mkdirs()}
                    val body="Длинный текст🧠".repeat(30_000)+"RECOVERY_END"
                    File(privateRoot,"volatile-state.json").writeText(body)
                    val recovery=DatabaseRecoveryManager(isolated,db={error("Active DB must not be accessed")},
                        features={error("Feature state must not be read")},quiesce={error("Agent must not be stopped")},
                        closeDatabase={error("Active DB must not be closed")},onBlocked={error("Must not block healthy storage")})
                    val item=recovery.retainedArtifacts().single();check(item.token.kind==RecoveryArtifactKind.LEGACY)
                    val out=ByteArrayOutputStream();recovery.exportArtifact(item.token,out);check(out.toString("UTF-8")==body)
                    val text=recovery.artifactText(item.token)
                    try {var offset=0L;val assembled=StringBuilder()
                        do{val page=RecoveryTextPages.read(text,offset);assembled.append(page.text);offset=page.nextOffset?:-1L}while(offset>=0)
                        check(assembled.toString()==body)
                    }finally{text.delete()}
                    val imports=File(isolated.filesDir,"archive_import_staging").apply{mkdirs()}
                    val file=File(imports,"incoming-native.zip").apply{writeText("preserved incomplete import")}
                    ArchiveImportActivity.begin(file).use{check(recovery.retainedArtifacts().none{it.token.kind==RecoveryArtifactKind.IMPORT})}
                    check(recovery.retainedArtifacts().any{it.token.kind==RecoveryArtifactKind.IMPORT})
                    check(File(privateRoot,"volatile-state.json").readText()==body)
                    report.putBoolean("active_database_untouched",true);report.putBoolean("raw_and_paged_text_preserved",true)
                } finally {check(root.canonicalFile.parentFile==targetContext.noBackupFilesDir.canonicalFile);root.deleteRecursively()}
            }
            finish(Activity.RESULT_OK,report)
        }catch(error:Throwable){report.putString("failure",error.javaClass.simpleName);finish(Activity.RESULT_CANCELED,report)}
    }
}
