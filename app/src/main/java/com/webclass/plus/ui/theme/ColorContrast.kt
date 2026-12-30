package com.webclass.plus.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance

internal fun readableInk(preferred: Color, background: Color): Color {
    val backgroundLuminance = background.luminance()
    fun contrast(ink: Color): Float {
        val light = ink.compositeOver(background).luminance()
        return (maxOf(light, backgroundLuminance) + 0.05f) /
            (minOf(light, backgroundLuminance) + 0.05f)
    }
    if (contrast(preferred) >= 4.5f) return preferred
    return if (contrast(Color.Black) > contrast(Color.White)) Color.Black else Color.White
}
