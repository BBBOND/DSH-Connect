package com.bbbond.dshapp.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp

/** 校验下载结果提示：底部 Material Snackbar 不遮挡状态栏，也不采用旧的顶部大卡片。 */
@Preview(name = "Download notice", widthDp = 392, heightDp = 700, showBackground = true)
@Composable
private fun DownloadNoticePreview() {
    DSHAppTheme(UiSettings(glassEnabled = true)) {
        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
            Snackbar(
                modifier = Modifier.align(Alignment.BottomCenter)
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
                    .padding(horizontal = 16.dp, vertical = 12.dp)
                    .widthIn(max = 560.dp)
                    .fillMaxWidth(),
                shape = MaterialTheme.shapes.medium,
                action = { TextButton(onClick = {}) { Text("关闭") } },
                dismissAction = {},
            ) { Text("已取消下载") }
        }
    }
}
