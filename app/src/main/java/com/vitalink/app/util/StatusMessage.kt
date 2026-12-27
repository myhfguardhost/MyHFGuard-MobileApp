package com.vitalink.app.util

/** Tells a "saved" message from an error in all four languages, for its colour. */
object StatusMessage {
    private val success = listOf(
        "saved", "updated", "success", "loaded", "collected", "claimed",
        "disimpan", "dikemas kini", "berjaya", "dikutip",
        "已保存", "已更新", "成功",
        "சேமிக்கப்பட்ட", "புதுப்பிக்கப்பட்ட", "வெற்றிகரமாக"
    )

    // Checked first: "could not be confirmed as saved" also contains "saved".
    private val problem = listOf(
        "not ", "unable", "cannot", "cancelled", "failed",
        "tidak", "gagal", "dibatalkan",
        "无法", "未", "取消", "失败",
        "வில்லை", "முடியாது", "ரத்து"
    )

    fun isSuccess(text: String): Boolean =
        problem.none { text.contains(it, ignoreCase = true) } && success.any { text.contains(it, ignoreCase = true) }
}
