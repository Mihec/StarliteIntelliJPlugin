package com.outfit7.starliteplugin

import java.awt.Color

object StarliteColorUtil {
    fun normalizeHexColor(value: String?): String? {
        val hex = value?.trim()?.removePrefix("#") ?: return null
        if (!HEX_COLOR_PATTERN.matches(hex)) {
            return null
        }
        return "#" + hex.uppercase()
    }

    fun parseHexColor(value: String?): Color? {
        val normalized = normalizeHexColor(value) ?: return null
        return Color(normalized.substring(1).toInt(16))
    }

    fun toHexColor(color: Color): String {
        return "#%02X%02X%02X".format(color.red, color.green, color.blue)
    }

    private val HEX_COLOR_PATTERN = Regex("^[0-9A-Fa-f]{6}$")
}
