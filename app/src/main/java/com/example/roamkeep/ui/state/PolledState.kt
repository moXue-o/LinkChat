package com.example.roamkeep.ui.state

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext

/**
 * 轻量状态适配层。
 *
 * 现有 Chat / Rendezvous / Core 都是「单例可变字段」轮询式状态，没有 Flow。
 * 这里按固定间隔把它们的值映射成不可变 data class，值没变就不 setState，避免整页重组。
 * dispatcher 可指定采集线程：诊断页会枚举网卡地址，放到 Dispatchers.IO 避免卡主线程。
 */
@Composable
fun <T : Any> rememberPolledState(
    key: Any? = Unit,
    intervalMs: Long = 600L,
    dispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
    produce: () -> T
): T {
    val onMain = dispatcher === Dispatchers.Main.immediate
    var value by remember(key) {
        mutableStateOf(
            if (onMain) produce() else runBlocking(dispatcher) { produce() }
        )
    }
    LaunchedEffect(key, intervalMs, dispatcher) {
        value = if (onMain) produce() else withContext(dispatcher) { produce() }
        while (true) {
            delay(intervalMs)
            val next = if (onMain) produce() else withContext(dispatcher) { produce() }
            if (next != value) value = next
        }
    }
    return value
}
