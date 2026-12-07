package com.modelscope.imagegen

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewmodel.compose.viewModel
import com.modelscope.imagegen.data.AppServices
import com.modelscope.imagegen.log.LogStore
import com.modelscope.imagegen.ui.GalleryScreen
import com.modelscope.imagegen.ui.GenerateScreen
import com.modelscope.imagegen.ui.LoginScreen
import com.modelscope.imagegen.ui.LogScreen
import com.modelscope.imagegen.vm.GenerateViewModel

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppServices.init(applicationContext)
        LogStore.i("MainActivity", "启动")
        setContent {
            MaterialTheme {
                Surface { AppRoot() }
            }
        }
    }
}

private enum class Screen { Main, Login, Logs, Gallery }

@Composable
private fun AppRoot() {
    var screen by remember { mutableStateOf(Screen.Main) }
    val vm: GenerateViewModel = viewModel()

    when (screen) {
        Screen.Main -> GenerateScreen(
            onOpenLogin = { screen = Screen.Login },
            onOpenLogs = { screen = Screen.Logs },
            onOpenGallery = { screen = Screen.Gallery },
            vm = vm
        )
        Screen.Login -> {
            BackHandler { screen = Screen.Main }
            LoginScreen(
                onLoggedIn = {
                    vm.onLoginResult()
                    screen = Screen.Main
                },
                onBack = { screen = Screen.Main }
            )
        }
        Screen.Logs -> {
            BackHandler { screen = Screen.Main }
            LogScreen(onBack = { screen = Screen.Main })
        }
        Screen.Gallery -> {
            BackHandler { screen = Screen.Main }
            GalleryScreen(
                onBack = { screen = Screen.Main },
                onParamsLoaded = { screen = Screen.Main },
                vm = vm
            )
        }
    }
}
