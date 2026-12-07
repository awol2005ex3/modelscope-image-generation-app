package com.modelscope.imagegen.ui

import android.annotation.SuppressLint
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.modelscope.imagegen.data.AppServices
import com.modelscope.imagegen.data.SessionStore
import com.modelscope.imagegen.log.LogStore
import kotlinx.coroutines.delay

private const val LOGIN_URL = "https://www.modelscope.cn/aigc/image-generation?tab=advanced"

/**
 * 弹出式 WebView 登录页：打开魔搭页面，用户完成短信登录后自动捕获
 * m_session_id / csrf_token 等 Cookie 返回给调用方。
 */
@OptIn(ExperimentalMaterial3Api::class)
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun LoginScreen(
    onLoggedIn: () -> Unit,
    onBack: () -> Unit
) {
    var loading by remember { mutableStateOf(true) }
    var checking by remember { mutableStateOf(false) }
    val cookieManager = remember { CookieManager.getInstance() }

    LaunchedEffect(Unit) {
        cookieManager.setAcceptCookie(true)
        LogStore.i("Login", "打开登录页 $LOGIN_URL")
        while (true) {
            delay(1200)
            try {
                val merged = SessionStore.mergeCookies(
                    cookieManager.getCookie("https://www.modelscope.cn"),
                    cookieManager.getCookie("https://modelscope.cn"),
                    cookieManager.getCookie("https://api-inference.modelscope.cn")
                )
                if (merged.containsKey("m_session_id") && !checking) {
                    checking = true
                    LogStore.i("Login", "检测到登录 Cookie: [${merged.keys.joinToString(",")}]")
                    AppServices.session.save(merged)
                    LogStore.i("Login", "登录成功，会话已保存")
                    onLoggedIn()
                    break
                }
            } catch (t: Exception) {
                LogStore.e("Login", "Cookie 检测异常", t)
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("登录魔搭 ModelScope") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                }
            )
        }
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize()) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    WebView(ctx).apply {
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        settings.databaseEnabled = true
                        settings.mediaPlaybackRequiresUserGesture = false
                        settings.userAgentString =
                            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                                "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
                        cookieManager.setAcceptCookie(true)
                        cookieManager.setAcceptThirdPartyCookies(this, true)
                        webViewClient = object : WebViewClient() {
                            override fun onPageFinished(view: WebView?, url: String?) {
                                loading = false
                                LogStore.d("Login", "页面加载完成: $url")
                            }

                            override fun shouldOverrideUrlLoading(
                                view: WebView?,
                                request: WebResourceRequest?
                            ): Boolean = false
                        }
                        loadUrl(LOGIN_URL)
                    }
                }
            )
            if (loading) {
                LinearProgressIndicator(
                    modifier = Modifier.align(Alignment.TopCenter).padding(top = 8.dp)
                )
            }
        }
    }
}
