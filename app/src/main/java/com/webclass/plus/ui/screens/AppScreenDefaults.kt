package com.webclass.plus.ui.screens

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.TopAppBarColors
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import com.webclass.plus.ui.theme.LocalNewUiEnabled

/** Keeps content visually open, adding separation only after the page scrolls. */
@Composable
@OptIn(ExperimentalMaterial3Api::class)
internal fun appTopBarColors(): TopAppBarColors {
    val newUiEnabled = LocalNewUiEnabled.current
    return TopAppBarDefaults.topAppBarColors(
    containerColor = if (newUiEnabled) MaterialTheme.colorScheme.surfaceContainerLowest.copy(alpha = 0.94f) else Color.Transparent,
    scrolledContainerColor = if (newUiEnabled) MaterialTheme.colorScheme.surfaceContainerHigh else MaterialTheme.colorScheme.surfaceContainer,
    navigationIconContentColor = MaterialTheme.colorScheme.onSurface,
    titleContentColor = MaterialTheme.colorScheme.onSurface,
    actionIconContentColor = MaterialTheme.colorScheme.onSurfaceVariant
    )
}
