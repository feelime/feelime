package com.feelime.ime

/**
 * 渲染进程重建限流：窗口期内超过上限就不再重建，交回系统默认处理
 * （结束应用进程），避免「一加载就崩」的页面无限重建。
 * 纯 Kotlin，时间由调用方传入（单调时钟），JVM 单测直接覆盖。
 */
internal class RendererRecoveryPolicy(
    private val maxRecoveries: Int = 3,
    private val windowMs: Long = 60_000L,
) {
    private val recoveries = ArrayDeque<Long>()

    fun tryAcquire(nowMs: Long): Boolean {
        while (recoveries.isNotEmpty() && nowMs - recoveries.first() >= windowMs) recoveries.removeFirst()
        if (recoveries.size >= maxRecoveries) return false
        recoveries.addLast(nowMs)
        return true
    }
}
