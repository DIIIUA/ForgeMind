package com.forgemind.app.ui.recovery

import android.app.Activity
import android.app.ActivityManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import com.forgemind.app.data.config.ConfigurationPreview
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.forgemind.app.ForgeMindApp
import com.forgemind.app.MainActivity
import com.forgemind.app.R
import com.forgemind.app.data.backup.LocalBackupCopy
import com.forgemind.app.data.recovery.*
import com.forgemind.app.edge.EdgeWorkspaceActivity
import com.forgemind.app.i18n.LocaleHelper
import com.forgemind.app.ui.theme.ForgeMindTheme
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import java.util.WeakHashMap

/** Installed before either shared chat ViewModel or the buttons-only fast path is entered. */
object StorageEntryGate {
    const val RETURN_INTENT = "storage_return_intent"
    private val watches = WeakHashMap<ComponentActivity, Job>()
    fun protect(activity: ComponentActivity): Boolean {
        val recovery = (activity.application as ForgeMindApp).container.databaseRecovery
        if (recovery.state.value.phase != StoragePhase.READY) { show(activity); return true }
        if (!watches.containsKey(activity)) {
            val job = activity.lifecycleScope.launch {
                recovery.state.first { it.phase == StoragePhase.BLOCKED || it.phase == StoragePhase.SWITCHED }
                if (!activity.isFinishing) show(activity)
            }
            watches[activity] = job
            job.invokeOnCompletion { watches.remove(activity) }
        }
        return false
    }
    private fun show(activity: ComponentActivity) {
        val original = Intent(activity.intent).setComponent(ComponentName(activity,activity.javaClass))
        val gate = Intent(activity,StorageRecoveryActivity::class.java).putExtra(RETURN_INTENT,original).apply {
            addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION)
            clipData = original.clipData; data = original.data
            addFlags(original.flags and (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION))
        }
        activity.startActivity(gate); activity.finish()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            activity.overrideActivityTransition(Activity.OVERRIDE_TRANSITION_CLOSE, 0, 0)
        } else {
            @Suppress("DEPRECATION") activity.overridePendingTransition(0, 0)
        }
    }
}

/** Emergency UI uses files and a separate Room database; never constructs MainViewModel. */
class StorageRecoveryActivity : ComponentActivity() {
    private val recovery get() = (application as ForgeMindApp).container.databaseRecovery
    private var preview by mutableStateOf<RecoveryPreview?>(null)
    private val configuration get()=(application as ForgeMindApp).container.configurationRecovery
    private var configurationPreview by mutableStateOf<ConfigurationPreview?>(null)
    private var configurationUri by mutableStateOf<android.net.Uri?>(null)
    private var configurationPassword by mutableStateOf("")
    private val pickConfiguration=registerForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        if(uri!=null){configurationUri=uri;configurationPassword=""}
    }
    private var attemptPreview by mutableStateOf<RecoveryAttemptPreview?>(null)
    private var copies by mutableStateOf<List<LocalBackupCopy>>(emptyList())
    private var busy by mutableStateOf(false)
    private var error by mutableStateOf("")
    private var artifactsOpen by mutableStateOf(false)
    private var ownerSnapshotsOpen by mutableStateOf(false)
    private var ownerIntentsOpen by mutableStateOf(false)
    private val pick = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) runOperation { preparePreview { recovery.uriPreview(uri) } }
    }
    private val export = registerForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) runOperation {
            withContext(Dispatchers.IO) { requireNotNull(contentResolver.openOutputStream(uri,"w")).use { recovery.exportOriginal(it) } }
        }
    }
    override fun attachBaseContext(newBase: Context) { super.attachBaseContext(LocaleHelper.wrapContext(newBase)) }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
        }
        lifecycleScope.launch { recovery.awaitReady(); copies = withContext(Dispatchers.IO) { recovery.copies() } }
        setContent {
            ForgeMindTheme {
                val state by recovery.state.collectAsState()
                val ownerState by (application as ForgeMindApp).container.historyOwner.state.collectAsState()
                val restoreState by recovery.restoreState.collectAsState()
                val running=busy || ownerState.busy || restoreState.running
                LaunchedEffect(restoreState.error) {
                    val err=restoreState.error ?: return@LaunchedEffect
                    error=getString(when(err) {
                        is javax.crypto.AEADBadTagException -> R.string.settings_transfer_bad_password
                        is IllegalArgumentException -> R.string.settings_transfer_bad_file
                        else -> R.string.storage_recovery_failure
                    })
                    recovery.clearRestoreError()
                }
                LaunchedEffect(state.phase) { if (state.phase == StoragePhase.READY) forward() }
                // Healthy cold starts remain transparent; the emergency surface appears only on failure.
                if (state.phase != StoragePhase.CHECKING && state.phase != StoragePhase.READY) {
                    Surface(Modifier.fillMaxSize()) {
                        Column(
                            Modifier
                                .fillMaxSize()
                                .systemBarsPadding()
                                .displayCutoutPadding()
                                .imePadding()
                                .verticalScroll(rememberScrollState())
                                .padding(20.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Text(stringResource(R.string.storage_recovery_title),style=MaterialTheme.typography.headlineSmall)
                            if (state.phase == StoragePhase.SWITCHED) {
                                Text(stringResource(R.string.storage_recovery_switched))
                                Button(onClick = { StorageRestartActivity.begin(this@StorageRecoveryActivity) },enabled=!running) {
                                    Text(stringResource(R.string.storage_recovery_restart))
                                }
                            } else {
                                Text(stringResource(when(state.problem) {
                                    StorageProblem.MISSING -> R.string.storage_recovery_missing
                                    StorageProblem.SELECTION -> R.string.storage_recovery_selection
                                    StorageProblem.CORRUPTION -> R.string.storage_recovery_corrupt
                                    StorageProblem.RECOVERY_FAILED -> R.string.recovery_attempt_incomplete
                                    StorageProblem.CONFIGURATION -> R.string.configuration_recovery_pending
                                    StorageProblem.PROTECTED_STORAGE -> R.string.protected_generation_pending
                                    StorageProblem.HISTORY_SYNC -> R.string.history_sync_recovery_pending
                                    StorageProblem.OWNER_RESTORE -> R.string.history_owner_restoring
                                    else -> R.string.storage_recovery_open_failed
                                }))
                                Text(stringResource(R.string.storage_recovery_description))
                                if(state.problem==StorageProblem.OPEN_FAILED)OutlinedButton(enabled=!running,onClick={runOperation {
                                    recovery.captureForRestart();StorageRestartActivity.begin(this@StorageRecoveryActivity)
                                }}) {Text(stringResource(R.string.recovery_artifacts_retry))}
                                if(state.problem==StorageProblem.OWNER_RESTORE)OutlinedButton(enabled=!running,onClick={StorageRestartActivity.begin(this@StorageRecoveryActivity)}) {
                                    Text(stringResource(R.string.storage_recovery_restart))
                                }
                                if(state.problem !in setOf(StorageProblem.CONFIGURATION,StorageProblem.PROTECTED_STORAGE,StorageProblem.HISTORY_SYNC)) {
                                OutlinedButton(enabled=!running,onClick={pick.launch(arrayOf("application/zip","application/octet-stream"))}) {
                                    Text(stringResource(R.string.storage_recovery_pick))
                                }
                                for (copy in copies) OutlinedButton(enabled=!running,onClick={
                                    runOperation { preparePreview { recovery.localPreview(copy.name) } }
                                },modifier=Modifier.fillMaxWidth()) {
                                    Text(stringResource(R.string.webdav_local_copy_fmt,
                                        java.text.DateFormat.getDateTimeInstance().format(java.util.Date(copy.modifiedAt)),
                                        if(copy.bytes>0L) maxOf(1L,copy.bytes/1024L) else 0L))
                                }
                                preview?.let { ready ->
                                    HorizontalDivider()
                                    Text(stringResource(R.string.storage_recovery_preview,ready.sessions,ready.messages))
                                    if (ready.warnings>0) Text(stringResource(R.string.storage_recovery_warnings,ready.warnings),color=MaterialTheme.colorScheme.error)
                                    Text(stringResource(R.string.recovery_companion_description))
                                    OutlinedButton(enabled=!running,onClick={pickConfiguration.launch(arrayOf("*/*"))}) {
                                        Text(stringResource(R.string.recovery_companion_pick))
                                    }
                                    configurationPreview?.let{settings->
                                        val review=settings.review
                                        Text(stringResource(R.string.configuration_review_counts,review.mcp,review.ssh))
                                        Text(stringResource(R.string.configuration_review_optional,
                                            review.credentials?.toString()?:stringResource(R.string.configuration_review_keep),
                                            review.skills?.toString()?:stringResource(R.string.configuration_review_keep)))
                                        Text(stringResource(R.string.configuration_review_language,review.language))
                                        Text(stringResource(R.string.recovery_companion_scope))
                                        OutlinedButton(enabled=!running,onClick={configurationPreview=null;settings.close()}) {
                                            Text(stringResource(R.string.recovery_companion_remove))
                                        }
                                    }
                                    Button(enabled=!running,onClick={restorePreview(ready)}) {
                                        Text(stringResource(R.string.storage_recovery_restore))
                                    }
                                }
                                attemptPreview?.let{ready->
                                    HorizontalDivider()
                                    Text(stringResource(R.string.recovery_attempt_preview,ready.database,ready.sessions,ready.messages))
                                    if(ready.warnings>0)Text(stringResource(R.string.storage_recovery_warnings,ready.warnings),color=MaterialTheme.colorScheme.error)
                                    Button(enabled=!running,onClick={runOperation{recovery.resumeAttempt(ready)}}) {
                                        Text(stringResource(R.string.recovery_attempt_continue))
                                    }
                                }
                                }
                            }
                            if(state.problem !in setOf(StorageProblem.CONFIGURATION,StorageProblem.PROTECTED_STORAGE,StorageProblem.HISTORY_SYNC)) {
                                OutlinedButton(enabled=!running,onClick={export.launch("forgemind-original-database.zip")}) {
                                    Text(stringResource(R.string.storage_recovery_export))
                                }
                                OutlinedButton(enabled=!running,onClick={artifactsOpen=true}) {Text(stringResource(R.string.recovery_artifacts_open))}
                            }
                            if(state.problem==StorageProblem.PROTECTED_STORAGE)com.forgemind.app.ui.screens.settings.ProtectedStoreRecoveryControls((application as ForgeMindApp).container.settingsRepo)
                            if(state.problem==StorageProblem.CONFIGURATION)com.forgemind.app.ui.screens.settings.ConfigurationRecoveryControls((application as ForgeMindApp).container.configurationRecovery)
                            if(state.problem==StorageProblem.HISTORY_SYNC)com.forgemind.app.ui.screens.settings.HistorySyncRecoveryControls((application as ForgeMindApp).container.historySync)
                            if(state.phase==StoragePhase.BLOCKED && state.problem !in setOf(StorageProblem.CONFIGURATION,StorageProblem.PROTECTED_STORAGE,StorageProblem.HISTORY_SYNC))com.forgemind.app.ui.screens.settings.SecretRecoveryControls((application as ForgeMindApp).container.settingsRepo,running=running)
                            com.forgemind.app.ui.screens.settings.ConfigurationSnapshotControls((application as ForgeMindApp).container.configurationRecovery,running=running)
                            OutlinedButton(enabled=!running,onClick={ownerSnapshotsOpen=true}){Text(stringResource(R.string.history_owner_open))}
                            OutlinedButton(enabled=!running,onClick={ownerIntentsOpen=true}){Text(stringResource(R.string.history_intent_open))}
                            if (running) LinearProgressIndicator(Modifier.fillMaxWidth())
                            if (error.isNotEmpty()) Text(error,color=MaterialTheme.colorScheme.error)
                        }
                    }
                    configurationUri?.let{uri->
                        AlertDialog(onDismissRequest={configurationUri=null;configurationPassword=""},
                            title={Text(stringResource(R.string.recovery_companion_pick))},
                            text={Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
                                Text(stringResource(R.string.recovery_companion_scope))
                                OutlinedTextField(value=configurationPassword,onValueChange={configurationPassword=it},
                                    label={Text(stringResource(R.string.settings_transfer_password))},singleLine=true,
                                    visualTransformation=PasswordVisualTransformation(),
                                    keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Password))
                            }},
                            confirmButton={TextButton(enabled=!running && configurationPassword.length>=12,onClick={
                                val password=configurationPassword.toCharArray();configurationPassword="";configurationUri=null
                                runOperation {
                                    var loaded:ConfigurationPreview?=null
                                    try {
                                        loaded=configuration.previewForDatabaseRecovery(uri,password)
                                        configurationPreview?.close();configurationPreview=loaded;loaded=null
                                    }finally{loaded?.close();password.fill('\u0000')}
                                }
                            }){Text(stringResource(R.string.configuration_review_title))}},
                            dismissButton={TextButton(onClick={configurationUri=null;configurationPassword=""}) {
                                Text(stringResource(R.string.action_cancel))
                            }})
                    }
                    if(artifactsOpen)RecoveryArtifactsDialog(recovery,onDismiss={artifactsOpen=false},
                        onRestore=if(state.phase==StoragePhase.BLOCKED && state.problem !in setOf(StorageProblem.CONFIGURATION,StorageProblem.PROTECTED_STORAGE,StorageProblem.HISTORY_SYNC)) { {token->
                            artifactsOpen=false;runOperation {preparePreview {recovery.artifactPreview(token)}}
                        } } else null,
                        onResume=if(state.phase==StoragePhase.BLOCKED && state.problem !in setOf(StorageProblem.CONFIGURATION,StorageProblem.PROTECTED_STORAGE,StorageProblem.HISTORY_SYNC)) { {token->
                            artifactsOpen=false;runOperation {preview?.file?.delete();preview=null;attemptPreview=null
                                attemptPreview=recovery.previewAttempt(token)}
                        } } else null)
                    if(ownerIntentsOpen)com.forgemind.app.ui.screens.settings.HistorySyncIntentDialog(
                        (application as ForgeMindApp).container.historyIntentOwner){ownerIntentsOpen=false}
                    if(ownerSnapshotsOpen)com.forgemind.app.ui.screens.settings.HistorySyncOwnerSnapshotsDialog(
                        (application as ForgeMindApp).container.historyOwner,onDismiss={ownerSnapshotsOpen=false},onRecovery={ready->
                            lifecycleScope.launch(Dispatchers.Main) {
                                ownerSnapshotsOpen=false
                                preparePreview{ready}
                            }
                        })
                }
            }
        }
    }
    private suspend fun preparePreview(load:suspend ()->RecoveryPreview) {
        attemptPreview=null
        preview?.file?.delete();preview=null
        preview=load()
    }
    private fun restorePreview(ready:RecoveryPreview) {
        if(busy || recovery.restoreState.value.running)return
        // Transfer ownership to application-owned DatabaseRecoveryManager so rotation never aborts an active restore.
        preview=null
        val settings=configurationPreview;configurationPreview=null
        error=""
        if(!recovery.startRestore(ready,settings)) {
            settings?.close()
            ready.file.delete()
        }
    }
    override fun onDestroy() {
        val owned=preview?.file;preview=null
        configurationPreview?.close();configurationPreview=null;configurationPassword="";configurationUri=null
        super.onDestroy();owned?.delete()
    }
    private fun runOperation(action:suspend ()->Unit) {
        if (busy || recovery.restoreState.value.running) return
        busy=true;error=""
        lifecycleScope.launch(start=CoroutineStart.UNDISPATCHED) {
            try { action() }
            catch(cancelled:CancellationException){throw cancelled}
            catch(failure:Exception){error=getString(when(failure) {
                is javax.crypto.AEADBadTagException -> R.string.settings_transfer_bad_password
                is IllegalArgumentException -> R.string.settings_transfer_bad_file
                else -> R.string.storage_recovery_failure
            })}
            finally{busy=false}
        }
    }
    private fun forward() {
        val requested = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(StorageEntryGate.RETURN_INTENT, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(StorageEntryGate.RETURN_INTENT)
        }
        val allowed = setOf(MainActivity::class.java.name, EdgeWorkspaceActivity::class.java.name)
        val next = if (requested?.component?.packageName == packageName && requested.component!!.className in allowed) requested
            else Intent(this, MainActivity::class.java)
        startActivity(next.addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION))
        finish()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
        } else {
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
    }
}

/** A short-lived own process restarts ForgeMind only after the user's explicit recovery button. */
class StorageRestartActivity : Activity() {
    override fun onCreate(savedInstanceState:Bundle?) {
        super.onCreate(savedInstanceState)
        val old=intent.getIntExtra("previous_pid",-1)
        val manager=getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val own=manager.runningAppProcesses.orEmpty().any { it.pid==old && it.uid==android.os.Process.myUid() && it.processName==packageName }
        if(own && old!=android.os.Process.myPid())android.os.Process.killProcess(old)
        startActivity(Intent(this,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        finish();android.os.Process.killProcess(android.os.Process.myPid())
    }
    companion object {
        fun begin(activity:Activity) {
            activity.startActivity(Intent(activity,StorageRestartActivity::class.java)
                .putExtra("previous_pid",android.os.Process.myPid())
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION))
        }
    }
}
