package com.modelscope.imagegen.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Card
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.modelscope.imagegen.data.AppServices
import com.modelscope.imagegen.vm.GenerateViewModel

/** 图库：点历史图片可把该图完整参数（含 6 个 LoRA 权重）带回表单 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GalleryScreen(
    onBack: () -> Unit,
    onParamsLoaded: () -> Unit,
    vm: GenerateViewModel
) {
    val state by vm.state.collectAsState()

    LaunchedEffect(Unit) { vm.loadGallery(reset = true) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("图库 · 点图片加载历史参数", fontSize = 17.sp) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                }
            )
        }
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize().padding(horizontal = 12.dp)) {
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
                        key = { index, item -> item.id.ifBlank { item.url }.ifBlank { "row-$index" } }
                    ) { index, item ->
                        Card(
                            onClick = {
                                vm.loadParamsFromHistory(item)
                                onParamsLoaded()
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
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
                                )
                            }
                            Row(
                                Modifier.fillMaxWidth().padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        item.createTime.ifBlank { "历史图片 #${index + 1}" },
                                        maxLines = 1, overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        "${item.width}×${item.height} · 点此加载参数",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.outline
                                    )
                                }
                            }
                        }
                    }
                }

                }
            }
        }
    }
}
