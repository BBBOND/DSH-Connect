package com.bbbond.dshapp.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.Density
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.runtime.CompositionLocalProvider
import com.bbbond.dshapp.model.ConnectionProfile

/**
 * 设计预览：不依赖仓库、DataStore 或设备，只渲染连接卡片的真实排版。
 * 用于 `android preview render` 做无设备视觉校验。
 */
private fun sampleProfile(name: String, url: String, favorite: Boolean = false) = ConnectionProfile(
    id = name.lowercase(),
    name = name,
    baseUrl = url,
    favorite = favorite,
    createdAt = "2026-12-01T00:00:00Z",
    updatedAt = "2026-12-01T00:00:00Z",
)

@Composable
private fun CardsPreview() {
    val profiles = listOf(
        sampleProfile("NAS", "https://dsh.example.com:8443/"),
        sampleProfile("Office", "https://office.example.com/ui/", favorite = true),
        sampleProfile("Lab", "https://lab.example.com/ui/"),
    )
    DSHAppTheme(UiSettings()) {
        Surface(Modifier.fillMaxSize()) {
            Column(
                Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                profiles.forEachIndexed { index, profile ->
                    ConnectionRow(
                        profile = profile,
                        isDefault = index == 0,
                        isFirst = index == 0,
                        isLast = index == profiles.lastIndex,
                        onOpen = {},
                        onEdit = {},
                        onCopyAddress = {},
                        onToggleFavorite = {},
                        onSetDefault = {},
                        onClearSession = {},
                        onDelete = {},
                    )
                }
            }
        }
    }
}

@Preview(name = "Phone card", widthDp = 392, heightDp = 760, showBackground = true)
@Composable
private fun PhoneCardsPreview() = CardsPreview()

@Preview(name = "Large font", widthDp = 392, heightDp = 760, showBackground = true, fontScale = 1.3f)
@Composable
private fun LargeFontCardsPreview() {
    val density = LocalDensity.current
    CompositionLocalProvider(LocalDensity provides Density(density.density, 1.3f)) {
        CardsPreview()
    }
}
