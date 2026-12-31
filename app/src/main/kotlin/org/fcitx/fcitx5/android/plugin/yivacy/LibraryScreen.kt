package org.fcitx.fcitx5.android.plugin.yivacy

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ShortNavigationBar
import androidx.compose.material3.ShortNavigationBarItem
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun LibraryScreen(
    model: LibraryViewModel,
    host: HostActions,
    snackbarHostState: SnackbarHostState,
) {
    val tabs = listOf("词库管理", "用户词典", "更多")
    val pagerState = rememberPagerState(pageCount = { tabs.size })
    val scope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current
    val onRefresh = { model.refresh(showToastOnDone = true) }

    LaunchedEffect(pagerState.settledPage) {
        if (pagerState.settledPage != 1) focusManager.clearFocus()
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        snackbarHost = { SnackbarHost(snackbarHostState, Modifier.imePadding()) },
        topBar = {
            TopAppBar(
                title = {
                    Text("字在输入法", style = MaterialTheme.typography.titleLargeEmphasized)
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainer,
                ),
                actions = {
                    FilledTonalIconButton(
                        onClick = onRefresh,
                        modifier = Modifier.padding(end = 8.dp),
                        shapes = IconButtonDefaults.shapes(),
                    ) {
                        Icon(Icons.Default.Refresh, contentDescription = "刷新状态")
                    }
                },
            )
        },
        bottomBar = {
            ShortNavigationBar {
                tabs.forEachIndexed { index, label ->
                    val selected = pagerState.currentPage == index
                    ShortNavigationBarItem(
                        selected = selected,
                        onClick = { scope.launch { pagerState.animateScrollToPage(index) } },
                        icon = {
                            when (index) {
                                0 -> Icon(
                                    painter = painterResource(
                                        if (selected) R.drawable.ic_library_filled
                                        else R.drawable.ic_library_outlined,
                                    ),
                                    contentDescription = label,
                                )
                                1 -> Icon(
                                    painter = painterResource(
                                        if (selected) R.drawable.ic_user_dict_filled
                                        else R.drawable.ic_user_dict_outlined,
                                    ),
                                    contentDescription = label,
                                )
                                else -> Icon(
                                    imageVector = if (selected) Icons.Filled.Settings else Icons.Outlined.Settings,
                                    contentDescription = label,
                                )
                            }
                        },
                        label = { Text(label) },
                    )
                }
            }
        },
    ) { insets ->
        if (model.loadFailed) {
            Box(Modifier.fillMaxSize().padding(insets), contentAlignment = Alignment.Center) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(80.dp)
                            .clip(MaterialShapes.SoftBurst.toShape())
                            .background(MaterialTheme.colorScheme.errorContainer),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            Icons.Default.Warning,
                            contentDescription = null,
                            modifier = Modifier.size(36.dp),
                            tint = MaterialTheme.colorScheme.onErrorContainer,
                        )
                    }
                    Text("未能读取词库与模型状态", style = MaterialTheme.typography.titleMediumEmphasized)
                    Button(onClick = onRefresh, shapes = ButtonDefaults.shapes()) {
                        Text("重新加载")
                    }
                }
            }
            return@Scaffold
        }
        HorizontalPager(
            state = pagerState,
            modifier = Modifier
                .fillMaxSize()
                .padding(insets)
                .consumeWindowInsets(insets)
                .imePadding(),
        ) { page ->
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                Box(Modifier.widthIn(max = 640.dp).fillMaxSize()) {
                    when (page) {
                        0 -> DictionaryManagementScreen(model, host, active = pagerState.settledPage == 0)
                        1 -> UserDictionaryScreen(model, host)
                        else -> MoreScreen(model, host) {
                            scope.launch { pagerState.animateScrollToPage(1) }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun ScrollableList(
    state: LazyListState,
    modifier: Modifier,
    contentPadding: PaddingValues,
    fabBottomPadding: Dp = 8.dp,
    content: LazyListScope.() -> Unit,
) {
    val scope = rememberCoroutineScope()
    val showTop by remember(state) { derivedStateOf { state.firstVisibleItemIndex >= 5 } }
    Box(modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), state = state, contentPadding = contentPadding, content = content)
        AnimatedVisibility(
            visible = showTop,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(end = 16.dp, bottom = fabBottomPadding),
            enter = scaleIn(MaterialTheme.motionScheme.fastSpatialSpec()) +
                fadeIn(MaterialTheme.motionScheme.fastEffectsSpec()),
            exit = scaleOut(MaterialTheme.motionScheme.fastSpatialSpec()) +
                fadeOut(MaterialTheme.motionScheme.fastEffectsSpec()),
        ) {
            SmallFloatingActionButton(
                onClick = { scope.launch { state.animateScrollToItem(0) } },
                containerColor = MaterialTheme.colorScheme.secondaryContainer,
                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
            ) {
                Icon(Icons.Default.KeyboardArrowUp, "返回顶部")
            }
        }
    }
}
