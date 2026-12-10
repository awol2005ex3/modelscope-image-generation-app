package com.modelscope.imagegen.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.CheckBox
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.modelscope.imagegen.data.AppServices
import com.modelscope.imagegen.data.GalleryDownloader
import com.modelscope.imagegen.data.GalleryItem
import com.modelscope.imagegen.vm.GenerateViewModel
import java.io.File

/**
 * 图库：点图片加载历史参数，右侧按钮删除（走服务端批量删除接口）；
 * 顶部可进入多选模式，勾选后把原图打包成 zip 存入「下载」目录。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GalleryScreen(
    onBack: () -> Unit,
    onParamsLoaded: () -> Unit,
    vm: GenerateViewModel
) {
    val state by vm.state.collectAsState()
    val context = LocalContext.current
    // 待确认删除的记录：点删除按钮不立即生效，先弹确认框，避免误触
    var pendingDelete by remember { mutableStateOf<GalleryItem?>(null) }
    // 多选打包下载：勾选状态用行的稳定 key 保存，翻页/刷新后不串位
    var multiSelect by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<Set<String>>(emptySet()) }
    // 大图预览：记下标号以便在已加载列表内翻页；加载参数仍由文字区触发
    var previewIndex by remember { mutableStateOf<Int?>(null) }

    LaunchedEffect(Unit) { vm.loadGallery(reset = true) }

    fun keyOf(index: Int, item: GalleryItem): String =
        item.id.ifBlank { item.url }.ifBlank { "row-$index" }

    fun toggle(index: Int, item: GalleryItem) {
        val k = keyOf(index, item)
        selected = if (k in selected) selected - k else selected + k
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        if (multiSelect) "图库 · 已选 ${selected.size} 张"
                        else "图库 · 点图片加载参数 / 右侧删除",
                        fontSize = 17.sp
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    IconButton(onClick = {
                        multiSelect = !multiSelect
                        if (!multiSelect) selected = emptySet()
                    }) {
                        Icon(
                            if (multiSelect) Icons.Default.Close else Icons.Default.CheckBox,
                            contentDescription = if (multiSelect) "退出多选" else "进入多选"
                        )
                    }
                }
            )
        }
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize().padding(horizontal = 12.dp)) {
            state.lastError?.let { err ->
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
                    Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(err, color = MaterialTheme.colorScheme.onErrorContainer, modifier = Modifier.weight(1f))
                        IconButton(onClick = { vm.clearError() }) {
                            Icon(Icons.Default.Close, contentDescription = "关闭")
                        }
                    }
                }
            }
            state.info?.let { info ->
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
                    Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(info, modifier = Modifier.weight(1f))
                        IconButton(onClick = { vm.clearError() }) {
                            Icon(Icons.Default.Close, contentDescription = "关闭")
                        }
                    }
                }
            }
            if (state.galleryDownloading) {
                Row(
                    Modifier.fillMaxWidth().padding(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                    Text("打包下载中 ${state.galleryDownloadProgress}", style = MaterialTheme.typography.bodySmall)
                }
            }

            when {
                state.galleryLoading && state.gallery.isEmpty() -> Box(
                    Modifier.fillMaxSize(), contentAlignment = Alignment.Center
                ) { CircularProgressIndicator() }

                state.gallery.isEmpty() -> Box(
                    Modifier.fillMaxSize(), contentAlignment = Alignment.Center
                ) { Text("图库为空") }

                else -> LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    item {
                        // 多选操作条：全选 + 打包下载，主按钮高度 52dp 防误触
                        if (multiSelect) {
                            Row(
                                Modifier.fillMaxWidth().padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                TextButton(
                                    onClick = {
                                        selected = if (selected.size == state.gallery.size) emptySet()
                                        else state.gallery.indices.map { keyOf(it, state.gallery[it]) }.toSet()
                                    }
                                ) {
                                    Text(if (selected.size == state.gallery.size) "取消全选" else "全选")
                                }
                                Button(
                                    onClick = {
                                        val chosen = state.gallery.indices
                                            .filter { keyOf(it, state.gallery[it]) in selected }
                                            .map { state.gallery[it] }
                                        vm.downloadGalleryImages(chosen)
                                    },
                                    enabled = selected.isNotEmpty() && !state.galleryDownloading,
                                    modifier = Modifier.height(52.dp).weight(1f)
                                ) { Text("打包下载 (${selected.size})") }
                            }
                        }
                        // 打包完成后若没能直接落盘到下载目录，或想再存一份，走系统分享
                        if (state.lastZipPath.isNotBlank()) {
                            val zipExists = File(state.lastZipPath).exists()
                            TextButton(
                                onClick = {
                                    val zip = File(state.lastZipPath)
                                    if (zip.exists()) GalleryDownloader.shareZip(context, zip)
                                    else vm.notifyZipExpired()
                                },
                                enabled = zipExists,
                                modifier = Modifier.fillMaxWidth().height(52.dp)
                            ) {
                                Text(if (zipExists) "分享上次压缩包" else "压缩包已过期，请重新打包")
                            }
                        }
                        if (state.galleryHasMore) {
                            Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.Center) {
                                Button(onClick = { vm.loadGallery(reset = false) }) { Text("加载更多") }
                            }
                        }
                        if (state.gallery.isNotEmpty()) {
                            TextButton(
                                onClick = { vm.loadGallery(reset = true) },
                                modifier = Modifier.fillMaxWidth().padding(8.dp)
                            ) { Text("刷新") }
                        }
                    }
                    itemsIndexed(
                        state.gallery,
                        // 部分历史记录 id/url 均为空，必须用 index 兜底，否则空 key 撞车闪退
                        key = { index, item -> keyOf(index, item) }
                    ) { index, item ->
                        val checked = keyOf(index, item) in selected
                        Card(modifier = Modifier.fillMaxWidth()) {
                            Column {
                                if (item.url.isNotBlank()) {
                                    AsyncImage(
                                        model = AppServices.imageRequest(item.url),
                                        contentDescription = "历史图片",
                                        imageLoader = AppServices.imageLoader,
                                        contentScale = ContentScale.FillWidth,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(220.dp)
                                            .clip(RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp))
                                            .background(MaterialTheme.colorScheme.surfaceVariant)
                                            // 多选时点图勾选，普通模式点图看大图；加载参数只走文字区
                                            .clickable {
                                                if (multiSelect) toggle(index, item) else previewIndex = index
                                            }
                                    )
                                }
                                Row(
                                    Modifier.fillMaxWidth().padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    if (multiSelect) {
                                        Checkbox(
                                            checked = checked,
                                            onCheckedChange = { toggle(index, item) },
                                            modifier = Modifier.size(48.dp)
                                        )
                                    }
                                    // 只让文字区可点加载参数，删除按钮独立响应，避免误触加载
                                    Column(
                                        Modifier.weight(1f).clickable {
                                            if (multiSelect) toggle(index, item)
                                            else {
                                                vm.loadParamsFromHistory(item)
                                                onParamsLoaded()
                                            }
                                        }
                                    ) {
                                        Text(
                                            item.createTime.ifBlank { "历史图片 #${index + 1}" },
                                            maxLines = 1, overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            if (multiSelect) "${item.width}×${item.height} · 点此勾选"
                                            else "${item.width}×${item.height} · 点图看大图 / 点此加载参数",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.outline
                                        )
                                    }
                                    if (!multiSelect) {
                                        IconButton(
                                            onClick = { pendingDelete = item },
                                            enabled = !state.galleryDeleting,
                                            modifier = Modifier.size(52.dp)
                                        ) {
                                            Icon(
                                                Icons.Default.Delete,
                                                contentDescription = "删除这张历史图片",
                                                tint = MaterialTheme.colorScheme.error
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            previewIndex?.let { idx ->
                val url = state.gallery.getOrNull(idx)?.url
                if (!url.isNullOrBlank()) Dialog(
                    onDismissRequest = { previewIndex = null },
                    properties = DialogProperties(usePlatformDefaultWidth = false)
                ) {
                    Box(
                        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)
                            .clickable { previewIndex = null },
                        contentAlignment = Alignment.Center
                    ) {
                        AsyncImage(
                            model = AppServices.imageRequest(url),
                            contentDescription = "历史图片大图",
                            imageLoader = AppServices.imageLoader,
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize().padding(16.dp)
                        )
                        IconButton(
                            onClick = { previewIndex = null },
                            modifier = Modifier.align(Alignment.TopEnd).size(52.dp)
                        ) {
                            Icon(Icons.Default.Close, contentDescription = "关闭预览")
                        }
                        // 翻页只在已加载的图库范围内，到了边界按钮置灰
                        Row(
                            Modifier.align(Alignment.BottomCenter).padding(bottom = 24.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(16.dp)
                        ) {
                            IconButton(
                                onClick = { previewIndex = idx - 1 },
                                enabled = idx > 0,
                                modifier = Modifier.size(52.dp)
                            ) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = "上一张") }
                            Text("${idx + 1}/${state.gallery.size}", color = MaterialTheme.colorScheme.onBackground)
                            IconButton(
                                onClick = { previewIndex = idx + 1 },
                                enabled = idx < state.gallery.size - 1,
                                modifier = Modifier.size(52.dp)
                            ) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = "下一张") }
                        }
                    }
                }
            }

            pendingDelete?.let { target ->
                AlertDialog(
                    onDismissRequest = { pendingDelete = null },
                    title = { Text("删除历史图片") },
                    text = { Text("删除后不可恢复，确定删除这张图片吗？") },
                    confirmButton = {
                        TextButton(
                            onClick = {
                                vm.deleteGalleryImage(target)
                                pendingDelete = null
                            },
                            modifier = Modifier.height(52.dp)
                        ) { Text("删除") }
                    },
                    dismissButton = {
                        TextButton(onClick = { pendingDelete = null }) { Text("取消") }
                    }
                )
            }
        }
    }
}
