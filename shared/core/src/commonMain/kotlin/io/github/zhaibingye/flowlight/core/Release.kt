package io.github.zhaibingye.flowlight.core

enum class ReleaseStatus { AVAILABLE, CURRENT, NONE, OFFLINE, LIMITED, INVALID, UNAVAILABLE }

data class ReleaseResult(val status: ReleaseStatus, val version: String? = null) {
    val message get() = when (status) {
        ReleaseStatus.AVAILABLE -> "发现新版本 $version"
        ReleaseStatus.CURRENT -> "没有更新的正式版，最新正式版为 $version"
        ReleaseStatus.NONE -> "暂未发布正式版"
        ReleaseStatus.OFFLINE -> "连接 GitHub 失败，请检查网络后重试"
        ReleaseStatus.LIMITED -> "GitHub 暂时限制了访问，请稍后重试"
        ReleaseStatus.INVALID -> "无法识别版本信息，请查看发布页"
        ReleaseStatus.UNAVAILABLE -> "暂时无法查询发布信息，请稍后重试"
    }
}

const val RELEASES_URL = "https://github.com/zhaibingye/FlowLight/releases"
