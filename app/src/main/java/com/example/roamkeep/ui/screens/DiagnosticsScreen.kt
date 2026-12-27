package com.example.roamkeep.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.roamkeep.Core
import com.example.roamkeep.Rendezvous
import com.example.roamkeep.ui.components.InfoRow
import com.example.roamkeep.ui.components.SectionCard
import com.example.roamkeep.ui.components.SectionTitle
import com.example.roamkeep.ui.components.ThinDivider
import com.example.roamkeep.ui.components.toneColor
import com.example.roamkeep.ui.state.DiagnosticsUi
import com.example.roamkeep.ui.state.StatusTone
import com.example.roamkeep.ui.state.buildDiagnosticsUi
import com.example.roamkeep.ui.state.rememberPolledState
import com.example.roamkeep.ui.theme.JetchatDimens
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * 网络诊断：只展示底层真实状态，未知值写「暂无数据」，不填 0、不伪造成功。
 * 采集（含网卡地址枚举）放到 IO 线程、2 秒一次，避免卡主线程。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DiagnosticsScreen(onBack: () -> Unit) {
    val ui: DiagnosticsUi = rememberPolledState(
        key = "diagnostics",
        intervalMs = 2000L,
        dispatcher = Dispatchers.IO
    ) {
        buildDiagnosticsUi()
    }
    val clipboard = LocalClipboardManager.current
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    Scaffold(
        // 无底栏页面：底部自行避让系统导航栏
        modifier = Modifier.navigationBarsPadding(),
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = "网络诊断",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "返回",
                            tint = MaterialTheme.colorScheme.onSurface
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainer,
                    scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer
                )
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            ui.groups.forEach { group ->
                item(key = "g-${group.title}", contentType = "group") {
                    Spacer(Modifier.height(12.dp))
                    SectionTitle(text = group.title, modifier = Modifier.padding(vertical = 6.dp))
                    SectionCard {
                        group.rows.forEachIndexed { index, row ->
                            if (index > 0) ThinDivider(modifier = Modifier.padding(horizontal = 20.dp))
                            InfoRow(
                                label = row.label,
                                value = row.value,
                                valueColor = if (row.tone == StatusTone.IDLE) {
                                    MaterialTheme.colorScheme.onSurface
                                } else {
                                    toneColor(row.tone)
                                }
                            )
                        }
                    }
                }
            }

            item(key = "log-header", contentType = "log-header") {
                Spacer(Modifier.height(20.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    SectionTitle(text = "日志", modifier = Modifier.weight(1f).padding(horizontal = 8.dp))
                    TextButton(onClick = {
                        clipboard.setText(AnnotatedString(sanitizedLogs()))
                        scope.launch { snackbar.showSnackbar("日志已复制") }
                    }) { Text("复制") }
                    TextButton(onClick = { Core.clearLog() }) { Text("清空") }
                }
            }

            item(key = "log-body", contentType = "log-body") {
                SectionCard {
                    if (ui.logLines.isEmpty()) {
                        Text(
                            text = "暂无日志",
                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Normal),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp)
                        )
                    } else {
                        Text(
                            text = ui.logLines.joinToString("\n"),
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontWeight = FontWeight.Normal,
                                lineHeight = 18.sp
                            ),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)
                        )
                    }
                }
            }

            item(key = "footer", contentType = "footer") {
                Spacer(Modifier.height(JetchatDimens.spaceXl))
            }
        }
    }
}

/** 复制日志前脱敏：把访问令牌替换掉，避免泄露到剪贴板/聊天里。 */
private fun sanitizedLogs(): String {
    val text = Core.logSnapshot()
    val token = Rendezvous.token
    return if (token.isNotBlank()) text.replace(token, "***") else text
}
