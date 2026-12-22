package io.github.zhaibingye.flowlight.core

enum class Quality(val label: String, val shortEdge: Int?) {
    AUTO("自动", null), P480("480p", 480), P720("720p", 720),
    P1080("1080p", 1080), SOURCE("原画", null)
}

data class Size(val width: Int, val height: Int) {
    init { require(width > 0 && height > 0) }

    fun fitInside(box: Size): Size {
        val scale = minOf(box.width.toDouble() / width, box.height.toDouble() / height)
        return Size((width * scale).toInt().coerceIn(1, box.width),
            (height * scale).toInt().coerceIn(1, box.height))
    }
}

fun validDeviceName(name: String): Boolean =
    name.isNotBlank() && name == name.trim() && name.length <= 96 &&
        name.none { it.isISOControl() || it.category == CharCategory.FORMAT } &&
        name.encodeToByteArray().size <= 96
