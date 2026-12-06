package com.purequark.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.purequark.app.ui.settings.ModuleSettingsDialog
import com.purequark.app.ui.theme.PureQuarkTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            PureQuarkTheme {
                Scaffold { insets ->
                    Column(
                        modifier = Modifier.fillMaxSize().padding(insets).padding(24.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        Text("PureQuark")
                        Text("在支持 API 102 的 LSPosed 中启用模块，并勾选夸克作用域后，强行停止再打开夸克。")
                        Text("功能设置请从夸克个人页的模块入口打开。这里仅提供只读预览，不保存设置，也不表示模块已经启用。")
                        Button(onClick = { ModuleSettingsDialog.show(this@MainActivity, preview = true) }) {
                            Text("预览模块弹窗")
                        }
                    }
                }
            }
        }
    }

    override fun onDestroy() {
        ModuleSettingsDialog.dismiss()
        super.onDestroy()
    }
}
