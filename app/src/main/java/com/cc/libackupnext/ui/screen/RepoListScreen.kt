package com.cc.libackupnext.ui.screen

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp
import com.cc.libackupnext.data.FolderPickerLauncher
import com.cc.libackupnext.data.BackupAccountSummary
import com.cc.libackupnext.data.SavedRepo
import com.cc.libackupnext.ui.AppTopBar
import com.cc.libackupnext.ui.component.AppDialog
import com.cc.libackupnext.ui.component.AppItemCard
import com.cc.libackupnext.ui.component.AppListContainer
import com.cc.libackupnext.ui.component.LoadingRow
import com.cc.libackupnext.ui.di.LocalRepoAdmin
import com.cc.libackupnext.ui.di.LocalRepoDisplay
import com.cc.libackupnext.ui.dialog.RepoSetupDialog
import kotlinx.coroutines.launch

private data class RepoDialogTarget(val editing: SavedRepo?)
private enum class AccountAction { CREATE, RENAME }

/** 已添加仓库的列表页；账号仅展示摘要，不读取或显示任何凭据。 */
@Composable
fun RepoListScreen(
    repos: List<SavedRepo>,
    currentLocation: String,
    onBack: () -> Unit,
    onOpenFolderPicker: (FolderPickerLauncher) -> Unit,
    onRepoChanged: () -> Unit,
    modifier: Modifier = Modifier
) {
    val scope = rememberCoroutineScope()
    val admin = LocalRepoAdmin.current
    val display = LocalRepoDisplay.current
    val pageBackground = MaterialTheme.colorScheme.surfaceContainer
    val searchBarBackground = MaterialTheme.colorScheme.surfaceContainerHighest
    var dialogTarget by remember { mutableStateOf<RepoDialogTarget?>(null) }
    var switching by remember { mutableStateOf(false) }
    var switchError by remember { mutableStateOf<String?>(null) }
    var accountAction by remember { mutableStateOf<AccountAction?>(null) }
    var accountName by remember { mutableStateOf("") }
    var accountError by remember { mutableStateOf<String?>(null) }
    var accountBusy by remember { mutableStateOf(false) }
    var deleteAccountId by remember { mutableStateOf<String?>(null) }
    var accountOperationError by remember { mutableStateOf<String?>(null) }

    // Read account summaries directly during composition so each state change or screen
    // recomposition uses the freshest RepoDisplay snapshot, not a remembered copy.
    val accounts = display.accountSummaries
    val activeAccountId = display.activeAccountId
    val activeAccountName = display.activeAccountName

    fun switchTo(record: SavedRepo) {
        if (switching || record.location == currentLocation) return
        scope.launch {
            switching = true
            switchError = null
            try {
                val result = admin.selectDestination(activeAccountId, record.location)
                result.onSuccess {
                    onRepoChanged()
                }.onFailure {
                    switchError = it.message ?: "切换目标失败"
                }
            } catch (e: Exception) {
                switchError = e.message ?: "切换目标失败"
            } finally {
                switching = false
            }
        }
    }

    fun saveAccount() {
        val name = accountName.trim()
        if (name.isEmpty() || accountBusy) return
        scope.launch {
            accountBusy = true
            accountError = null
            try {
                val result = when (accountAction) {
                    AccountAction.CREATE -> admin.createAccount(name)
                    AccountAction.RENAME -> admin.renameAccount(activeAccountId, name)
                    null -> return@launch
                }
                result.onSuccess {
                    accountAction = null
                    accountName = ""
                    onRepoChanged()
                }.onFailure { accountError = it.message ?: "账户操作失败" }
            } catch (e: Exception) {
                accountError = e.message ?: "账户操作失败"
            } finally {
                accountBusy = false
            }
        }
    }

    Scaffold(
        modifier = modifier,
        containerColor = pageBackground,
        topBar = {
            AppTopBar(
                viewModel = null,
                title = "仓库",
                pageBackground = pageBackground,
                searchBarBackground = searchBarBackground,
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                showSearch = false,
                showSortMenu = false,
                showMiddleButton = false,
                showUserButton = false,
                customActions = {
                    IconButton(onClick = { dialogTarget = RepoDialogTarget(null) }) {
                        Icon(Icons.Filled.Add, contentDescription = "新建仓库")
                    }
                }
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(
                start = 12.dp, end = 12.dp, top = 8.dp, bottom = 24.dp
            ),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            item(key = "accounts") {
                AccountManagementCard(
                    accounts = accounts,
                    activeName = activeAccountName,
                    activeId = activeAccountId,
                    busy = accountBusy,
                    onCreate = {
                        accountName = ""
                        accountError = null
                        accountAction = AccountAction.CREATE
                    },
                    onRename = {
                        accountName = activeAccountName
                        accountError = null
                        accountAction = AccountAction.RENAME
                    },
                    onDelete = { deleteAccountId = activeAccountId },
                    onSelectAccount = { id ->
                        if (!accountBusy) {
                            accountBusy = true
                            try {
                                if (admin.selectAccount(id)) onRepoChanged()
                                else accountOperationError = "无法切换账户"
                            } catch (e: Exception) {
                                accountOperationError = e.message ?: "无法切换账户"
                            } finally { accountBusy = false }
                        }
                    }
                )
            }
            items(repos, key = { it.location }) { record ->
                RepoCard(
                    record = record,
                    isCurrent = record.location == currentLocation,
                    switching = switching,
                    shape = MaterialTheme.shapes.medium,
                    onSwitch = { switchTo(record) },
                    onEdit = { dialogTarget = RepoDialogTarget(record) }
                )
            }
        }
    }

    dialogTarget?.let { target ->
        RepoSetupDialog(
            editing = target.editing,
            onDismiss = { dialogTarget = null },
            onOpenFolderPicker = onOpenFolderPicker,
            onFinished = {
                dialogTarget = null
                onRepoChanged()
            }
        )
    }
    if (switching) {
        AppDialog(title = "切换仓库", onDismiss = {}, dismissText = null) {
            LoadingRow { Text("正在校验仓库…") }
        }
    }
    switchError?.let { message ->
        AppDialog(
            title = "切换失败",
            onDismiss = { switchError = null },
            confirmText = "确定",
            onConfirm = { switchError = null },
            dismissText = null
        ) { Text(message) }
    }
    accountAction?.let { action ->
        AlertDialog(
            onDismissRequest = { if (!accountBusy) accountAction = null },
            title = { Text(if (action == AccountAction.CREATE) "新建备份账户" else "重命名账户") },
            text = {
                Column {
                    OutlinedTextField(
                        value = accountName,
                        onValueChange = { accountName = it; accountError = null },
                        label = { Text("账户名称") },
                        singleLine = true,
                        enabled = !accountBusy
                    )
                    accountError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = {
                TextButton(onClick = { saveAccount() }, enabled = !accountBusy && accountName.isNotBlank()) {
                    Text(if (accountBusy) "处理中…" else "保存")
                }
            },
            dismissButton = {
                TextButton(onClick = { accountAction = null }, enabled = !accountBusy) { Text("取消") }
            }
        )
    }
    deleteAccountId?.let { id ->
        AlertDialog(
            onDismissRequest = { deleteAccountId = null },
            title = { Text("删除账户？") },
            text = { Text("将删除“$activeAccountName”账户配置。此操作不可撤销。") },
            confirmButton = {
                TextButton(onClick = {
                    if (accountBusy) return@TextButton
                    scope.launch {
                        accountBusy = true
                        accountOperationError = null
                        try {
                            val result = admin.deleteAccount(id)
                            result.onSuccess {
                                deleteAccountId = null
                                onRepoChanged()
                            }.onFailure { accountOperationError = it.message ?: "删除账户失败" }
                        } catch (e: Exception) {
                            accountOperationError = e.message ?: "删除账户失败"
                        } finally { accountBusy = false }
                    }
                }, enabled = !accountBusy) { Text("删除") }
            },
            dismissButton = { TextButton(onClick = { deleteAccountId = null }) { Text("取消") } }
        )
    }
    accountOperationError?.let { message ->
        AlertDialog(
            onDismissRequest = { accountOperationError = null },
            title = { Text("账户操作失败") },
            text = { Text(message) },
            confirmButton = { TextButton(onClick = { accountOperationError = null }) { Text("确定") } }
        )
    }
}

@Composable
private fun AccountManagementCard(
    accounts: List<BackupAccountSummary>,
    activeName: String,
    activeId: String,
    busy: Boolean,
    onCreate: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
    onSelectAccount: (String) -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)
    ) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("备份账户", style = MaterialTheme.typography.titleMedium)
            Text(activeName.ifBlank { "未命名账户" }, style = MaterialTheme.typography.bodyLarge)
            val summary = accounts.firstOrNull { it.id == activeId }
            if (summary != null) {
                Text("本地目标 ${summary.localCount} · 云端目标 ${summary.cloudCount}", style = MaterialTheme.typography.bodySmall)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onCreate, enabled = !busy) { Text("新建") }
                TextButton(onClick = onRename, enabled = !busy) { Text("重命名") }
                TextButton(onClick = onDelete, enabled = !busy && accounts.size > 1) { Text("删除") }
            }
            if (accounts.size > 1) {
                Text("切换账户", style = MaterialTheme.typography.labelLarge)
                accounts.forEach { account ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("${account.name}  ·  本地 ${account.localCount} / 云端 ${account.cloudCount}", modifier = Modifier.weight(1f))
                        if (account.id == activeId) {
                            Text("当前", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelMedium)
                        } else {
                            TextButton(onClick = { onSelectAccount(account.id) }, enabled = !busy) { Text("切换") }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RepoCard(
    record: SavedRepo,
    isCurrent: Boolean,
    switching: Boolean,
    shape: Shape,
    onSwitch: () -> Unit,
    onEdit: () -> Unit
) {
    AppItemCard(
        title = record.name.ifBlank { record.address },
        subtitle = record.address,
        bottomText = record.remote?.protocol?.label?.let { "远程 · $it" } ?: "本地仓库",
        shape = shape,
        onClick = if (!isCurrent && !switching) onSwitch else null,
        endPadding = 8.dp,
        titleTrailing = {
            if (isCurrent) {
                Spacer(modifier = Modifier.width(8.dp))
                Surface(shape = MaterialTheme.shapes.small, color = MaterialTheme.colorScheme.secondaryContainer) {
                    Text("当前使用中", style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp))
                }
            }
        },
        trailingContent = {
            IconButton(onClick = onEdit) { Icon(Icons.Filled.Edit, contentDescription = "编辑仓库") }
        }
    )
}
