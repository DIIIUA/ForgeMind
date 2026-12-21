package com.forgemind.app.ui.screens.settings

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.forgemind.app.R
import com.forgemind.app.data.model.ModelInfo
import com.forgemind.app.data.model.ProviderType
import com.forgemind.app.data.prefs.SettingsRepository
import com.forgemind.app.ui.MainViewModel
import com.forgemind.app.ui.components.*
import com.forgemind.app.ui.theme.*

@Composable
internal fun NewChatDefaultsCard(vm: MainViewModel) {
    val saved by vm.agentSettings.collectAsState()
    val configs by vm.providerConfigs.collectAsState()
    val hidden by vm.hiddenBuiltInProviders.collectAsState()
    val active by vm.activeProviderId.collectAsState()
    val scanned by vm.scannedModels.collectAsState()
    val favorites by vm.favoriteModels.collectAsState()
    val providers=remember(configs,hidden) {SettingsRepository.orderedProviderConfigs(configs,hidden)}
    var menu by remember {mutableStateOf(false)}
    var scanning by remember(saved.newChatProviderId) {mutableStateOf(false)}
    val selected=configs[saved.newChatProviderId]
    SettingsDisclosureCard(title=stringResource(R.string.new_chat_defaults_title)) {
        ForgeSwitchRow(stringResource(R.string.new_chat_defaults_enabled),saved.newChatProviderId.isNotBlank()) {enabled ->
            val cfg=providers.firstOrNull {it.providerId==active} ?: providers.firstOrNull()
            if(!enabled) vm.saveAgentSettings(saved.copy(newChatProviderId="",newChatModelId=""))
            else if(cfg!=null) vm.saveAgentSettings(saved.copy(newChatProviderId=cfg.providerId,newChatModelId=cfg.modelId))
        }
        if(saved.newChatProviderId.isNotBlank()) {
            Box {
                OutlinedButton(onClick={menu=!menu}) {
                    Text(selected?.customDisplayName?.takeIf {it.isNotBlank()}
                        ?: selected?.let {ProviderType.findById(it.providerId)?.displayName ?: it.providerId} ?: saved.newChatProviderId)
                }
                DropdownMenu(expanded=menu,onDismissRequest={menu=false},modifier=Modifier.heightIn(max=300.dp)) {
                    providers.forEach {cfg -> DropdownMenuItem(
                        text={Text(cfg.customDisplayName.ifBlank {ProviderType.findById(cfg.providerId)?.displayName ?: cfg.providerId})},
                        onClick={menu=false;vm.saveAgentSettings(saved.copy(newChatProviderId=cfg.providerId,newChatModelId=cfg.modelId))})}
                }
            }
            if(selected!=null) {
                val known=(scanned[selected.providerId].orEmpty()+
                    (listOf(selected.modelId)+selected.savedModels+favorites.filter {it.startsWith(selected.providerId+"::")}.map {it.substringAfter("::")})
                        .filter {it.isNotBlank()}.map {ModelInfo(it)}).distinctBy {it.id}
                ModelSelectorButton(currentModelId=saved.newChatModelId.ifBlank {selected.modelId},models=known,isScanning=scanning,
                    onScanIfNeeded={scanning=true;vm.scanModelsForProvider(selected,persistContextUpdate=false,onDone={scanning=false})},
                    onSelectModel={id -> if(vm.agentSettings.value.newChatProviderId==selected.providerId)
                        vm.saveAgentSettings(vm.agentSettings.value.copy(newChatModelId=id))})
                ForgeTextSetting(stringResource(R.string.new_chat_model_id),saved.newChatModelId,
                    {id -> if(vm.agentSettings.value.newChatProviderId==selected.providerId)
                        vm.saveAgentSettings(vm.agentSettings.value.copy(newChatModelId=id.trim()))},stringResource(R.string.action_save),
                    quickControlId="setting:agent:newChatModelId")
            } else Text(stringResource(R.string.new_chat_provider_missing),color=ForgeColors.DangerRed,fontSize=ForgeType.Meta)
        }
        Text(stringResource(R.string.new_chat_defaults_hint),color=ForgeColors.TextSecondary,fontSize=ForgeType.Meta)
    }
}
