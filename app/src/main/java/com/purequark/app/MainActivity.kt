package com.purequark.app

import android.os.Bundle
import android.content.Intent
import android.widget.Toast
import com.purequark.app.hook.SettingsEntryHook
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
                        Text("设置仍保存在夸克内。下方入口不依赖 Flutter 补丁；需先启用模块并重启夸克。")
                        Button(onClick = {
                            val launch = packageManager.getLaunchIntentForPackage("com.quark.browser")
                            if (launch == null) Toast.makeText(this@MainActivity, "未找到夸克", Toast.LENGTH_SHORT).show()
                            else runCatching {
                                launch.putExtra(SettingsEntryHook.EXTRA_OPEN, true)
                                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                                startActivity(launch)
                            }.onFailure {
                                Toast.makeText(this@MainActivity, "无法启动夸克，请检查安装状态", Toast.LENGTH_SHORT).show()
                            }
                        }) { Text("打开夸克内模块设置") }
                        Text("夸克设置页顶部新增“PureQuark 模块设置”常驻入口。预览不保存设置，也不表示模块已启用。")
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
