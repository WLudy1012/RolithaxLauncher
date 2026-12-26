package com.wludy.rolithax.launcher.data.localengine

internal object LocalInstanceAccess {
    private val gate = Any()
    private val busy = mutableSetOf<String>()
    private var archiving = false

    inline fun <T> write(name: String, block: () -> T): T {
        synchronized(gate) {
            check(!archiving) { "正在备份或恢复，请稍后重试" }
            check(busy.add(name)) { "实例正在处理其他操作，请稍后重试" }
        }
        return try {
            block()
        } finally {
            synchronized(gate) { busy.remove(name) }
        }
    }

    inline fun <T> create(allocate: () -> LocalInstancePlacement, block: (LocalInstancePlacement) -> T): T {
        val placement = synchronized(gate) {
            check(!archiving) { "正在备份或恢复，请稍后重试" }
            allocate().also { check(busy.add(it.dirName)) { "实例目录正在使用" } }
        }
        return try {
            block(placement)
        } finally {
            synchronized(gate) { busy.remove(placement.dirName) }
        }
    }

    inline fun <T> archive(block: () -> T): T {
        synchronized(gate) {
            check(!archiving && busy.isEmpty()) { "本机实例正在处理其他操作，请稍后重试" }
            archiving = true
        }
        return try {
            check(!LocalServerRuntime.isStarting() && !LocalServerRuntime.running.value) { "请先停止本机服务端" }
            block()
        } finally {
            synchronized(gate) { archiving = false }
        }
    }
}
