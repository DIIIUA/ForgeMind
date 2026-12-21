package com.forgemind.app.ui.screens.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.forgemind.app.R
import com.forgemind.app.bridge.TempStorageCategory
import com.forgemind.app.bridge.TempStorageManager
import com.forgemind.app.ui.MainViewModel
import com.forgemind.app.ui.components.ForgeBadge
import com.forgemind.app.ui.components.ForgeCard
import com.forgemind.app.ui.components.copyToClipboard
import com.forgemind.app.ui.theme.FmIcons
import com.forgemind.app.ui.theme.ForgeColors
import com.forgemind.app.ui.theme.ForgeSpace
import com.forgemind.app.ui.theme.ForgeType
import com.forgemind.app.ui.theme.MonoFont

@Composable
internal fun TempStorageSettingsPane(vm: MainViewModel) {
    val context = LocalContext.current
    val report by vm.tempStorageReport.collectAsState()
    val busy by vm.tempStorageBusy.collectAsState()
    var confirmClearAll by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        vm.refreshTempStorageReport()
    }

    if (confirmClearAll) {
        AlertDialog(
            onDismissRequest = { confirmClearAll = false },
            containerColor = ForgeColors.SurfaceCard,
            titleContentColor = ForgeColors.TextPrimary,
            textContentColor = ForgeColors.TextPrimary,
            title = { Text(stringResource(R.string.storage_clear_all_confirm_title), fontWeight = FontWeight.SemiBold) },
            text = { Text(stringResource(R.string.storage_clear_all_confirm_body), fontSize = ForgeType.Body) },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(containerColor = ForgeColors.DangerRed),
                    onClick = {
                        confirmClearAll = false
                        vm.clearAllTempStorage()
                    }
                ) { Text(stringResource(R.string.storage_clear_all_btn)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmClearAll = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }

    com.forgemind.app.ui.components.SettingsDisclosureCard(title = stringResource(R.string.storage_folder_card_title)) {
        Text(
            stringResource(R.string.storage_folder_desc),
            fontSize = ForgeType.Meta,
            color = ForgeColors.TextSecondary
        )
        val absPath = report?.tempRootAbsolutePath.orEmpty()
        if (absPath.isNotBlank()) {
            Text(
                text = absPath,
                fontFamily = MonoFont,
                fontSize = ForgeType.Caption,
                color = ForgeColors.TextPrimary
            )
            OutlinedButton(
                onClick = {
                    copyToClipboard(context, "ForgeMind Temp Path", absPath)
                    vm.showToast(context.getString(R.string.copied_to_clipboard))
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(FmIcons.Copy, null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.storage_copy_path_btn))
            }
        }
        Text(
            stringResource(R.string.storage_files_tab_hint),
            fontSize = ForgeType.Caption,
            color = ForgeColors.TextTertiary
        )
    }

    com.forgemind.app.ui.components.SettingsDisclosureCard(title = stringResource(R.string.storage_categories_title)) {
        val current = report
        if (current == null) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = ForgeSpace.M),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically
            ) {
                CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
            }
        } else {
            if (busy) {
                androidx.compose.material3.LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            current.categories.forEachIndexed { idx, item ->
                if (idx > 0) HorizontalDivider(color = ForgeColors.Divider)
                val titleRes = when (item.category) {
                    TempStorageCategory.BROWSER -> R.string.storage_cat_browser
                    TempStorageCategory.SCRAPED -> R.string.storage_cat_scraped
                    TempStorageCategory.IMAGES -> R.string.storage_cat_images
                    TempStorageCategory.DOWNLOADS_EXPORTS -> R.string.storage_cat_downloads
                    TempStorageCategory.APP_CACHE -> R.string.storage_cat_app_cache
                    TempStorageCategory.ORPHAN_CHAT_FILES -> R.string.storage_cat_orphan_chat
                }
                val subRes = when (item.category) {
                    TempStorageCategory.BROWSER -> R.string.storage_cat_browser_sub
                    TempStorageCategory.SCRAPED -> R.string.storage_cat_scraped_sub
                    TempStorageCategory.IMAGES -> R.string.storage_cat_images_sub
                    TempStorageCategory.DOWNLOADS_EXPORTS -> R.string.storage_cat_downloads_sub
                    TempStorageCategory.APP_CACHE -> R.string.storage_cat_app_cache_sub
                    TempStorageCategory.ORPHAN_CHAT_FILES -> R.string.storage_cat_orphan_chat_sub
                }
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            stringResource(titleRes),
                            fontSize = ForgeType.Body,
                            fontWeight = FontWeight.Medium,
                            color = ForgeColors.TextPrimary
                        )
                        Text(
                            stringResource(subRes),
                            fontSize = ForgeType.Caption,
                            color = ForgeColors.TextSecondary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            "${item.pathDisplay} • ${stringResource(R.string.storage_stats_fmt, item.fileCount, TempStorageManager.formatBytes(item.sizeBytes))}",
                            fontFamily = MonoFont,
                            fontSize = ForgeType.Caption,
                            color = ForgeColors.TextTertiary
                        )
                    }
                    OutlinedButton(
                        enabled = !busy && (item.fileCount > 0 || item.category == TempStorageCategory.BROWSER),
                        onClick = { vm.clearTempStorageCategory(item.category) }
                    ) {
                        Text(stringResource(R.string.storage_clear_one_btn))
                    }
                }
            }
        }
    }

    ForgeCard {
        val current = report
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                stringResource(R.string.storage_total_label),
                fontSize = ForgeType.Body,
                fontWeight = FontWeight.SemiBold,
                color = ForgeColors.TextPrimary
            )
            ForgeBadge(
                text = if (current != null) {
                    stringResource(R.string.storage_stats_fmt, current.totalFiles, TempStorageManager.formatBytes(current.totalBytes))
                } else "…",
                color = if ((current?.totalBytes ?: 0L) > 50L * 1024L * 1024L) ForgeColors.AccentAmber else ForgeColors.AccentEmerald
            )
        }
        Text(
            stringResource(R.string.storage_safe_note),
            fontSize = ForgeType.Caption,
            color = ForgeColors.TextSecondary
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedButton(
                enabled = !busy,
                onClick = { vm.refreshTempStorageReport() },
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                modifier = Modifier.weight(1f)
            ) {
                Icon(FmIcons.Refresh, null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(5.dp))
                Text(
                    stringResource(R.string.storage_refresh_btn),
                    maxLines = 1,
                    softWrap = false,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                )
            }
            Button(
                enabled = !busy && ((current?.totalFiles ?: 0) > 0 || (current?.totalBytes ?: 0L) > 0L),
                colors = ButtonDefaults.buttonColors(containerColor = ForgeColors.DangerRed),
                onClick = { confirmClearAll = true },
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                modifier = Modifier.weight(1.25f)
            ) {
                Icon(FmIcons.Delete, null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(5.dp))
                Text(
                    stringResource(R.string.storage_clear_all_btn),
                    maxLines = 1,
                    softWrap = false,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                )
            }
        }
    }
}
