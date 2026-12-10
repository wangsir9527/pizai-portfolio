package com.jev.probe.settings

import com.jev.probe.jev.ApiException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal enum class SettingsTestRoute(val label: String) {
    JUDGE("判断接口"),
    REPLY("回复接口")
}

internal object SettingsConnectionFeedback {
    fun failure(route: SettingsTestRoute, error: Throwable): String =
        failureStatus(route, (error as? ApiException)?.status)

    fun failureStatus(route: SettingsTestRoute, status: Int?): String {
        val statusText = status?.let { "HTTP $it" } ?: "状态不可用"
        val reason = when (status) {
            401, 403 -> "鉴权未通过"
            408 -> "请求超时"
            429 -> "请求过于频繁"
            in 400..499 -> "请求配置不兼容"
            in 500..599 -> "上游服务暂时不可用"
            null -> "网络或连接异常"
            else -> "接口返回异常"
        }
        return "${route.label}失败 · $statusText · $reason"
    }

    fun success(route: SettingsTestRoute, elapsedMs: Long): String =
        "${route.label}连通成功 · ${elapsedMs}ms"
}

internal suspend fun <T> runSettingsTask(
    task: suspend () -> T,
    onComplete: (Result<T>) -> Unit
) {
    val result = try {
        Result.success(task())
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        Result.failure(error)
    }
    currentCoroutineContext().ensureActive()
    onComplete(result)
}
