package com.cc.libackupnext.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cc.libackupnext.data.FolderPickerLauncher
import com.cc.libackupnext.data.FolderPickerMode
import com.cc.libackupnext.data.RemoteRepo
import com.cc.libackupnext.ui.component.AppDialog
import com.cc.libackupnext.ui.di.LocalRepoAdmin
import com.cc.libackupnext.ui.dialog.ProfileMode
import com.cc.libackupnext.ui.dialog.ProfileTransferDialog
import com.cc.libackupnext.ui.form.RepoSetupForm
import com.cc.libackupnext.ui.form.RepoPasswordInput
import com.cc.libackupnext.ui.form.RepoPasswordMode
import com.cc.libackupnext.ui.theme.WelcomeSectionEnter
import com.cc.libackupnext.ui.theme.WelcomeSectionExit
import com.cc.libackupnext.ui.theme.rootCardGrantedBackground
import com.cc.libackupnext.ui.theme.rootCardGrantedTextColor
import com.cc.libackupnext.ui.theme.rootCardGrantedTextVariant
import com.cc.libackupnext.ui.theme.rootGrantedButtonBackground
import com.cc.libackupnext.ui.theme.rootGrantedButtonContent
import com.cc.libackupnext.util.AppLog
import kotlinx.coroutines.launch
import kotlin.math.abs

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun WelcomeScreen(
    hasRoot: Boolean,
    isRequesting: Boolean,
    isInitializing: Boolean,
    isRepoReady: Boolean,
    rusticPath: String,
    onRusticPathChange: (String) -> Unit,
    rusticPassword: String,
    onRusticPasswordChange: (String) -> Unit,
    onRequestRoot: () -> Unit,
    /** 位置 / 仓库密码 / 远程配置（本地页传 null）；后端选项由业务层派生。 */
    onInitRusticRepo: (String, String, RemoteRepo?, Boolean, Boolean) -> Unit,
    /** 打开通用全屏文件夹选择弹窗；选中的路径回填到当前表单。 */
    onOpenFolderPicker: (FolderPickerLauncher) -> Unit,
    onEnterApp: () -> Unit,
    initError: String?,
    onDismissError: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    val screenHeight = with(LocalDensity.current) {
        LocalWindowInfo.current.containerSize.height.toDp()
    }

    // 本地 / 远程共用一份配置，协议在服务协议下拉里切换，不再左右滑动分页
    var repo by remember {
        mutableStateOf(RemoteRepo(path = rusticPath))
    }
    var testing by remember { mutableStateOf(false) }
    // 测试连接失败的原因：内联显示在表单下方，不再用 Toast
    var testError by remember { mutableStateOf<String?>(null) }
    var confirmPassword by remember { mutableStateOf("") }
    var passwordMode by remember { mutableStateOf(RepoPasswordMode.PUBLIC_DEFAULT) }
    val passwordInput = RepoPasswordInput(rusticPassword, confirmPassword, passwordMode)
    val isLocal = repo.protocol.isLocal

    // 窗口内的两页：0 = 配置仓库，1 = 导入配置。跟手滑动，和底栏页签同一套 Pager
    val cardPager = rememberPagerState(initialPage = 0) { 2 }

    /** 连续页位置（拖动 / 惯性 / 程序化滚动都跟手）。不用 currentPage：它要停稳才更新。 */
    val cardPosition by remember(cardPager) {
        derivedStateOf {
            val info = cardPager.layoutInfo
            val first = info.visiblePagesInfo.minByOrNull { it.index }
                ?: return@derivedStateOf 0f
            val pageSize = (info.viewportEndOffset - info.viewportStartOffset).toFloat()
            if (pageSize <= 0f) {
                first.index.toFloat()
            } else {
                first.index + (-first.offset.toFloat() / pageSize).coerceIn(0f, 1f)
            }
        }
    }

    // 两页自然高度（px），用来按拖动进度插值卡片高度
    var formHeightPx by remember { mutableStateOf(0) }
    var importHeightPx by remember { mutableStateOf(0) }

    // 卡片槽位高度（px），只增不减
    var cardSlotHeight by remember { mutableStateOf(0) }

    // 导入配置选好的文件：非 null 就弹导入弹窗
    var importUri by remember { mutableStateOf<Uri?>(null) }

    // MainActivity 仍持有本地目录状态，两边保持同步
    LaunchedEffect(rusticPath) {
        if (repo.protocol.isLocal && repo.path != rusticPath) {
            repo = repo.copy(path = rusticPath)
        }
    }

    val pageBackground = colors.surfaceContainer
    // 初始化仓库卡片保持亮一档的 surface（#F8F9FF），与页面底 #EAEEF7 分层。
    val cardBackground = colors.surface
    val rootCardBackground =
        if (hasRoot) colors.rootCardGrantedBackground else cardBackground
    val onRootCardColor =
        if (hasRoot) colors.rootCardGrantedTextColor else colors.onSurface
    val onRootCardVariant =
        if (hasRoot) colors.rootCardGrantedTextVariant else colors.onSurfaceVariant
    val accentColor = colors.primary
    val onAccentColor = colors.onPrimary

    // 远程同样跑在 :root 进程里，Root 仍是硬前提
    val rusticEnabled = hasRoot

    // 测连走接口：引导页不直接摸 rclone 通道
    val admin = LocalRepoAdmin.current

    // 换机时先导入配置，再把仓库回填到表单
    val pickProfile = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        importUri = uri
    }

    /** 远程路径浏览的前置门禁 / 手动测试连接：成功 Toast、失败原因内联显示。 */
    fun runWhenConnected(action: () -> Unit = {}) {
        if (testing || !repo.isComplete()) return
        scope.launch {
            testing = true
            testError = null
            val result = admin.testConnection(repo)
            result
                .onSuccess { AppLog.toastOnMain("连接成功") }
                .onFailure { testError = it.message ?: "未知错误" }
            testing = false
            if (result.isSuccess) action()
        }
    }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = pageBackground
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .imePadding()
                .verticalScroll(rememberScrollState())
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = screenHeight)
                    .padding(horizontal = 24.dp, vertical = 32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.SpaceEvenly
            ) {
                Text(
                    text = "引导",
                    fontSize = 36.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )

                // 只有本地协议显示 Root 卡片
                AnimatedVisibility(
                    visible = isLocal,
                    enter = WelcomeSectionEnter,
                    exit = WelcomeSectionExit
                ) {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 12.dp),
                        shape = MaterialTheme.shapes.large,
                        color = rootCardBackground
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(20.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Root 权限",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = onRootCardColor
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = when {
                                        hasRoot -> "已获取 Root 权限"
                                        isRequesting -> "正在请求 Root 权限..."
                                        else -> "获取 Root 权限"
                                    },
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = onRootCardVariant
                                )
                            }
                            Spacer(modifier = Modifier.width(12.dp))
                            Button(
                                onClick = onRequestRoot,
                                enabled = !hasRoot && !isRequesting,
                                shape = MaterialTheme.shapes.extraLarge,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = accentColor,
                                    contentColor = onAccentColor,
                                    disabledContainerColor = colors.rootGrantedButtonBackground,
                                    disabledContentColor = colors.rootGrantedButtonContent
                                ),
                                contentPadding = PaddingValues(
                                    horizontal = 20.dp,
                                    vertical = 12.dp
                                )
                            ) {
                                if (isRequesting) {
                                    LoadingIndicator(
                                        modifier = Modifier
                                            .width(18.dp)
                                            .height(18.dp),
                                        color = onAccentColor
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                }
                                Text(
                                    text = when {
                                        hasRoot -> "已授权"
                                        isRequesting -> "请求中"
                                        else -> "获取权限"
                                    },
                                    fontWeight = FontWeight.Medium
                                )
                            }
                        }
                    }
                }
                // 槽位只增不减：卡片缩小时外层 SpaceEvenly 不会重排，顶部保持不动
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = with(LocalDensity.current) { cardSlotHeight.toDp() })
                ) {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .align(Alignment.TopCenter)
                            // 拖动 pager 时槽位只增不减，卡片收缩不会让 SpaceEvenly 重排；
                            // 停稳时跟随表单实际高度，否则从远程切回本地会留下空白槽位
                            .onSizeChanged {
                                cardSlotHeight = if (cardPager.isScrollInProgress) {
                                    maxOf(cardSlotHeight, it.height)
                                } else {
                                    it.height
                                }
                            }
                            .padding(vertical = 12.dp),
                        shape = MaterialTheme.shapes.large,
                        color = cardBackground
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(20.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = if (cardPosition < 0.5f) "Rustic 仓库" else "导入配置",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Spacer(modifier = Modifier.weight(1f))
                                PageDots(
                                    count = 2,
                                    position = cardPosition,
                                    onSelect = { index ->
                                        scope.launch { cardPager.animateScrollToPage(index) }
                                    }
                                )
                            }
                            Spacer(modifier = Modifier.height(10.dp))

                            HorizontalPager(
                                state = cardPager,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    // 高度按拖动进度插值；停稳在仓库页时不施加约束，否则量不到自然高度
                                    .then(
                                        if (cardPosition > 0.001f &&
                                            formHeightPx > 0 && importHeightPx > 0
                                        ) {
                                            val px = formHeightPx +
                                                    ((importHeightPx - formHeightPx) * cardPosition).toInt()
                                            Modifier.height(with(LocalDensity.current) { px.toDp() })
                                        } else {
                                            Modifier
                                        }
                                    ),
                                // 预组合两页，否则在仓库页测不到导入页高度
                                beyondViewportPageCount = 1,
                                // 两页之间留 24dp：跟手拖动时两页内容不会贴着挤在一起
                                pageSpacing = 24.dp
                            ) { current ->
                                if (current == 0) {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            // 只在停稳时记录，拖动中的值是被压矮的
                                            .onSizeChanged {
                                                if (cardPosition < 0.001f) formHeightPx = it.height
                                            }
                                    ) {
                                        RepoSetupForm(
                                            repo = repo,
                                            onRepoChange = { next ->
                                                // 切回本地时把已选目录带回来，不让用户重选一次
                                                repo =
                                                    if (next.protocol.isLocal && next.path.isBlank()) {
                                                        next.copy(path = rusticPath)
                                                    } else next
                                                testError = null
                                            },
                                            password = rusticPassword,
                                            onPasswordChange = {
                                                onRusticPasswordChange(it)
                                                testError = null
                                            },
                                            confirmPassword = confirmPassword,
                                            onConfirmPasswordChange = {
                                                confirmPassword = it
                                                testError = null
                                            },
                                            passwordMode = passwordMode,
                                            onPasswordModeChange = {
                                                passwordMode = it
                                                testError = null
                                            },
                                            enabled = rusticEnabled && !isInitializing,
                                            onPickFolder = {
                                                onOpenFolderPicker(
                                                    FolderPickerLauncher(
                                                        mode = FolderPickerMode.LOCAL,
                                                        initialPath = repo.path,
                                                        onPick = { picked ->
                                                            repo = repo.copy(path = picked)
                                                            onRusticPathChange(picked)
                                                        }
                                                    )
                                                )
                                            },
                                            onBrowseRemotePath = {
                                                onOpenFolderPicker(
                                                    FolderPickerLauncher(
                                                        mode = FolderPickerMode.REMOTE,
                                                        repo = repo,
                                                        initialPath = repo.path,
                                                        onPick = { picked ->
                                                            repo = repo.copy(path = picked)
                                                        }
                                                    )
                                                )
                                            },
                                            onConnectedAction = { action -> runWhenConnected(action) },
                                            isTesting = testing,
                                            onInit = {
                                                if (!passwordInput.canSubmit(
                                                        repo, rusticEnabled, isInitializing || testing
                                                    )) return@RepoSetupForm
                                                testError = null
                                                if (isLocal) {
                                                    onInitRusticRepo(
                                                        repo.path,
                                                        passwordInput.effectivePassword,
                                                        null,
                                                        false,
                                                        passwordInput.allowCreate
                                                    )
                                                } else {
                                                    onInitRusticRepo(
                                                        repo.location,
                                                        passwordInput.effectivePassword,
                                                        repo,
                                                        false,
                                                        passwordInput.allowCreate
                                                    )
                                                }
                                            }
                                        )

                                        if (!hasRoot) {
                                            Text("请先获取 Root 权限（本地和远程仓库均需要）",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = colors.error)
                                        }

                                        // 测试连接失败：和初始化失败一样留在表单里，错误原文已由 service 层精简
                                        testError?.let { message ->
                                            Spacer(modifier = Modifier.height(8.dp))
                                            Text(
                                                text = message,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = colors.error
                                            )
                                        }

                                        if (isInitializing) {
                                            Spacer(modifier = Modifier.height(10.dp))
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                LoadingIndicator(
                                                    modifier = Modifier
                                                        .width(18.dp)
                                                        .height(18.dp),
                                                    color = accentColor
                                                )
                                                Spacer(modifier = Modifier.width(8.dp))
                                                Text(
                                                    "初始化中…",
                                                    style = MaterialTheme.typography.bodyMedium
                                                )
                                            }
                                        } else if (isRepoReady) {
                                            Spacer(modifier = Modifier.height(10.dp))
                                            Text(
                                                "已初始化",
                                                style = MaterialTheme.typography.bodyMedium
                                            )
                                        }
                                    }
                                } else {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .onSizeChanged { importHeightPx = it.height }
                                    ) {
                                        Text(
                                            text = "选择之前导出的配置文件，仓库、标签、黑名单和设置会一起恢复。",
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )

                                        Spacer(modifier = Modifier.height(16.dp))

                                        Button(
                                            onClick = {
                                                pickProfile.launch(
                                                    arrayOf(
                                                        "application/json",
                                                        "text/plain",
                                                        "application/octet-stream"
                                                    )
                                                )
                                            },
                                            enabled = !isInitializing,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(52.dp),
                                            shape = MaterialTheme.shapes.large,
                                            colors = ButtonDefaults.buttonColors(
                                                containerColor = accentColor,
                                                contentColor = onAccentColor
                                            )
                                        ) {
                                            Text("选择配置文件", fontWeight = FontWeight.Medium)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // 和 Root 卡片同一套：滑到导入页时整块收起让位
                AnimatedVisibility(
                    visible = cardPosition < 0.5f,
                    enter = WelcomeSectionEnter,
                    exit = WelcomeSectionExit
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        // 非本地时底部也不出现「请先获取 Root 权限」这类字样
                        if (!hasRoot || !isRepoReady) {
                            Text(
                                text = when {
                                    // 远程仓库同样需要 root（跑在 :root 进程里），
                                    // 所以只有「本地 + 没 root」才提示权限，其余都提示建库
                                    !hasRoot && isLocal -> "请先获取 Root 权限"
                                    else -> "请先初始化仓库"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(bottom = 4.dp)
                            )
                        }

                        Button(
                            onClick = onEnterApp,
                            enabled = hasRoot && isRepoReady,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 12.dp)
                                .height(56.dp),
                            shape = MaterialTheme.shapes.large,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = accentColor,
                                contentColor = onAccentColor
                            )
                        ) {
                            Text(
                                text = "完成引导",
                                fontSize = 18.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                }
            }
        }
    }

    // 导入配置：成功后回填仓库并直接初始化进主页
    importUri?.let { uri ->
        ProfileTransferDialog(
            mode = ProfileMode.IMPORT,
            fileUri = uri,
            onImported = { profile ->
                // 配置文件一定带仓库：回填后直接接着初始化进主页
                val dto = profile.repos.first()
                val restored = RemoteRepo(
                    id = dto.id,
                    name = dto.name,
                    protocolKey = dto.protocol,
                    path = dto.path,
                    values = dto.values
                )
                repo = restored
                onRusticPasswordChange(dto.password)
                confirmPassword = dto.password
                passwordMode = RepoPasswordInput.modeForSavedPassword(dto.password)
                if (restored.protocol.isLocal) onRusticPathChange(restored.path)
                testError = null

                onInitRusticRepo(
                    if (restored.protocol.isLocal) restored.path else restored.location,
                    dto.password,
                    if (restored.protocol.isLocal) null else restored,
                    true,
                    false
                )
            },
            onDismiss = { importUri = null },
            onFinished = {
                importUri = null
                // 初始化失败时留在仓库页，表单和错误都在眼前
                scope.launch { cardPager.animateScrollToPage(0) }
            }
        )
    }

    // 初始化失败：把 rustic 的原始错误完整展示出来
    initError?.let { message ->
        AppDialog(
            title = "初始化失败",
            onDismiss = onDismissError,
            confirmText = "知道了",
            onConfirm = onDismissError,
            dismissText = null
        ) {
            Column(
                modifier = Modifier
                    .heightIn(max = 360.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

/** 两页指示点：当前页是胶囊，另一页是圆点。点一下也能翻页。 */
@Composable
private fun PageDots(
    count: Int,
    /** 连续页位置（0f..count-1f）：指示点跟着手指连续变形，不是翻完页才跳 */
    position: Float,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val activeColor = MaterialTheme.colorScheme.primary
    val idleColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.3f)
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        repeat(count) { index ->
            val weight = (1f - abs(position - index)).coerceIn(0f, 1f)
            val width = 6.dp + 10.dp * weight
            val color = lerp(idleColor, activeColor, weight)
            Box(
                modifier = Modifier
                    .clickable { onSelect(index) }
                    .padding(horizontal = 3.dp, vertical = 8.dp)
            ) {
                Box(
                    modifier = Modifier
                        .width(width)
                        .height(6.dp)
                        .background(color, CircleShape)
                )
            }
        }
    }
}
