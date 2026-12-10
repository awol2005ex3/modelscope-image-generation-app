package com.modelscope.imagegen.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import coil.compose.AsyncImage
import com.modelscope.imagegen.data.AppServices
import com.modelscope.imagegen.data.ModelItem
import com.modelscope.imagegen.log.LogStore
import com.modelscope.imagegen.vm.GenerateViewModel
import java.util.Locale
import kotlin.math.roundToInt

private val WIDTH_PRESETS = listOf(512, 640, 768, 832, 864, 1024, 1104, 1152, 1280, 1328, 1440, 1472, 1536, 1664, 2048)
private val SAMPLERS = listOf("Euler", "Euler Beta", "DPM++ 2M Karras", "DPM++ 2M", "LMS", "Heun", "UniPC")

/** 统一的版本展示：版本名 + SD 版本 + 版本 ID，字段缺失时兜底不出现空白行 */
private fun versionText(versionName: String, sdVersion: String, versionId: Long): String {
    val parts = listOfNotNull(
        versionName.takeIf { it.isNotBlank() },
        sdVersion.takeIf { it.isNotBlank() }
    )
    if (parts.isEmpty()) {
        return if (versionId > 0) "版本 #$versionId" else "版本未知"
    }
    return "版本：${parts.joinToString(" · ")} · id=$versionId"
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GenerateScreen(
    onOpenLogin: () -> Unit,
    onOpenLogs: () -> Unit,
    onOpenGallery: () -> Unit = {},
    vm: GenerateViewModel = viewModel()
) {
    val state by vm.state.collectAsState()
    var pickerType by remember { mutableStateOf("") } // "Checkpoint" / "LoRA" / ""

    LaunchedEffect(Unit) { vm.refreshLoginState() }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("魔搭文生图", fontSize = 18.sp) },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer
                ),
                actions = {
                    if (state.loggedIn) {
                        TextButton(onClick = { vm.onLogout() }) { Text("退出") }
                    } else {
                        TextButton(onClick = onOpenLogin) { Text("登录", fontWeight = FontWeight.Bold) }
                    }
                    IconButton(onClick = onOpenGallery) {
                        Icon(Icons.Default.PhotoLibrary, contentDescription = "图库")
                    }
                    IconButton(onClick = onOpenLogs) {
                        Icon(Icons.Default.List, contentDescription = "日志")
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            state.lastError?.let { err ->
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
                    Row(
                        Modifier.fillMaxWidth().padding(12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(err, color = MaterialTheme.colorScheme.onErrorContainer, modifier = Modifier.weight(1f))
                        IconButton(onClick = { vm.clearError() }) {
                            Icon(Icons.Default.Close, contentDescription = "关闭")
                        }
                    }
                }
            }
            state.info?.let { info ->
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
                    Row(
                        Modifier.fillMaxWidth().padding(12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(info, modifier = Modifier.weight(1f))
                        IconButton(onClick = { vm.clearError() }) {
                            Icon(Icons.Default.Close, contentDescription = "关闭")
                        }
                    }
                }
            }

            if (!state.loggedIn) {
                Card {
                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("未登录", style = MaterialTheme.typography.titleMedium)
                        Text("登录魔搭后才能提交生图任务（支持短信登录）")
                        Button(onClick = onOpenLogin, modifier = Modifier.fillMaxWidth().height(52.dp)) {
                            Text("打开登录页", fontSize = 16.sp)
                        }
                    }
                }
            }

            SectionTitle("提示词 (Prompt)")
            OutlinedTextField(
                value = state.params.prompt,
                onValueChange = { vm.updateParams { p -> p.copy(prompt = it) }; vm.persistParams() },
                modifier = Modifier.fillMaxWidth().heightIn(min = 120.dp),
                placeholder = { Text("描述你想要的画面…") },
                minLines = 4
            )

            SectionTitle("反向提示词 (Negative)")
            OutlinedTextField(
                value = state.params.negativePrompt,
                onValueChange = { vm.updateParams { p -> p.copy(negativePrompt = it) }; vm.persistParams() },
                modifier = Modifier.fillMaxWidth().heightIn(min = 72.dp),
                placeholder = { Text("不希望出现的内容…（可留空）") },
                minLines = 2
            )

            SectionTitle("底模 (Checkpoint)")
            OutlinedButton(
                onClick = { vm.clearError(); pickerType = "Checkpoint"; vm.loadModels("Checkpoint", "") },
                modifier = Modifier.fillMaxWidth().height(56.dp)
            ) {
                Text(
                    state.params.checkpointName.ifBlank { "点击选择底模" },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (state.loadingModels) {
                    Spacer(Modifier.width(8.dp))
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                }
            }

            SectionTitle("LoRA（已选 ${state.params.loras.size} 个，全部平铺展示）")
            Card {
                Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (state.params.loras.isEmpty()) {
                        Text("尚未添加 LoRA", color = MaterialTheme.colorScheme.outline)
                    }
                    state.params.loras.forEachIndexed { index, lora ->
                        LoraRow(
                            index = index,
                            name = lora.displayName,
                            version = versionText(lora.versionName, lora.sdVersion, lora.versionId),
                            cover = lora.cover,
                            weight = lora.weight,
                            onWeight = { vm.updateLoraWeight(index, it); vm.persistParams() },
                            onRemove = { vm.removeLora(index) }
                        )
                        if (index < state.params.loras.lastIndex) HorizontalDivider()
                    }
                    OutlinedButton(
                        // LoRA 数量大，改为「输入关键词 + 点搜索」后才拉列表
                        onClick = { vm.clearError(); vm.clearModelList("LoRA"); pickerType = "LoRA" },
                        modifier = Modifier.fillMaxWidth().height(52.dp)
                    ) {
                        Icon(Icons.Default.Add, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text("添加 LoRA")
                    }
                }
            }

            SectionTitle("生成参数")
            Card {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        IntDropdown(
                            label = "宽", value = state.params.width, options = WIDTH_PRESETS,
                            onSelect = { vm.updateParams { p -> p.copy(width = it) }; vm.persistParams() },
                            modifier = Modifier.weight(1f)
                        )
                        IntDropdown(
                            label = "高", value = state.params.height, options = WIDTH_PRESETS,
                            onSelect = { vm.updateParams { p -> p.copy(height = it) }; vm.persistParams() },
                            modifier = Modifier.weight(1f)
                        )
                    }
                    StepRow("步数 Steps", state.params.steps, 1..100) {
                        vm.updateParams { p -> p.copy(steps = it) }; vm.persistParams()
                    }
                    SliderRow(
                        label = "CFG Scale", value = state.params.cfgScale.toFloat(),
                        range = 1f..20f, steps = 37,
                        format = { String.format(Locale.US, "%.1f", it) },
                        onChange = {
                            vm.updateParams { p -> p.copy(cfgScale = ((it * 2).roundToInt() / 2.0)) }
                        },
                        onDone = { vm.persistParams() }
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        var seedText by remember(state.params.seed) { mutableStateOf(state.params.seed.toString()) }
                        OutlinedTextField(
                            value = seedText,
                            onValueChange = { s ->
                                seedText = s
                                s.toLongOrNull()?.let { v ->
                                    vm.updateParams { p -> p.copy(seed = v) }
                                    vm.persistParams()
                                }
                            },
                            label = { Text("种子 (-1 随机)") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        Button(
                            onClick = {
                                seedText = "-1"
                                vm.updateParams { p -> p.copy(seed = -1) }
                                vm.persistParams()
                            },
                            modifier = Modifier.height(56.dp)
                        ) {
                            Text("随机", fontSize = 14.sp)
                        }
                        IntDropdown(
                            label = "张数", value = state.params.imgCount, options = listOf(1, 2, 3, 4),
                            onSelect = { vm.updateParams { p -> p.copy(imgCount = it) }; vm.persistParams() },
                            modifier = Modifier.weight(1f)
                        )
                    }
                    TextDropdown(
                        label = "采样器 Sampler", value = state.params.sampler, options = SAMPLERS,
                        onSelect = { vm.updateParams { p -> p.copy(sampler = it) }; vm.persistParams() }
                    )
                }
            }

            if (state.loggedIn) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.secondaryContainer
                    ),
                    onClick = { vm.loadBalance() }
                ) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            val balance = state.balance
                            when {
                                balance != null -> {
                                    Text(
                                        "可用魔粒 ${balance.availableBalance}",
                                        fontSize = 16.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.onSecondaryContainer
                                    )
                                    Text(
                                        "总额 ${balance.totalBalance}" +
                                            if (balance.frozenAmount > 0) " · 冻结 ${balance.frozenAmount}" else "",
                                        fontSize = 12.sp,
                                        color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.75f)
                                    )
                                    if (balance.isDisabled) {
                                        Text(
                                            "账号当前因违规无法使用魔粒",
                                            fontSize = 12.sp,
                                            color = MaterialTheme.colorScheme.error
                                        )
                                    }
                                }
                                state.balanceLoading -> Text(
                                    "魔粒余额加载中…",
                                    fontSize = 14.sp,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer
                                )
                                else -> Text(
                                    "魔粒余额获取失败，点击重试",
                                    fontSize = 14.sp,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer
                                )
                            }
                        }
                        if (state.balanceLoading) {
                            CircularProgressIndicator(
                                Modifier.size(20.dp), strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onSecondaryContainer
                            )
                        } else {
                            Icon(
                                Icons.Default.Refresh,
                                contentDescription = "刷新魔粒余额",
                                tint = MaterialTheme.colorScheme.onSecondaryContainer
                            )
                        }
                    }
                }
            }

            Button(
                onClick = { vm.submit() },
                enabled = !state.submitting && state.loggedIn,
                modifier = Modifier.fillMaxWidth().height(56.dp),
                shape = RoundedCornerShape(12.dp)
            ) {
                if (state.submitting) {
                    CircularProgressIndicator(
                        Modifier.size(20.dp), strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary
                    )
                    Spacer(Modifier.width(10.dp))
                    Text("提交中…", fontSize = 16.sp)
                } else {
                    Icon(Icons.Default.PlayArrow, contentDescription = null)
                    Text("  生成图片", fontSize = 16.sp)
                }
            }

            state.task?.let { task ->
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("任务 ${task.taskId}", fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                            Text("${task.percent}%")
                        }
                        LinearProgressIndicator(
                            progress = { (task.percent / 100f).coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth().height(10.dp)
                        )
                        Text("状态: ${task.status}" + if (task.detail.isNotBlank()) "  ${task.detail}" else "")
                    }
                }
            }

            if (state.resultImages.isNotEmpty()) {
                SectionTitle("生成结果 (${state.resultImages.size} 张)")
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    state.resultImages.forEach { url ->
                        AsyncImage(
                            model = AppServices.imageRequest(url),
                            contentDescription = "生成结果",
                            imageLoader = AppServices.imageLoader,
                            contentScale = ContentScale.FillWidth,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant)
                        )
                    }
                }
            }

            Spacer(Modifier.height(24.dp))
        }
    }

    if (pickerType.isNotBlank()) {
        ModelPickerSheet(
            type = pickerType,
            items = if (pickerType == "Checkpoint") state.ckptList else state.loraList,
            loading = state.loadingModels,
            error = state.lastError,
            onSearch = { keyword -> vm.loadModels(pickerType, keyword) },
            onSelect = { item ->
                if (pickerType == "Checkpoint") vm.selectCheckpoint(item) else vm.addLora(item)
                pickerType = ""
            },
            onDismiss = { pickerType = "" }
        )
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(text, fontSize = 15.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
}

@Composable
private fun LoraRow(
    index: Int, name: String, version: String, cover: String, weight: Float,
    onWeight: (Float) -> Unit, onRemove: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (cover.isNotBlank()) {
                AsyncImage(
                    model = AppServices.imageRequest(cover),
                    contentDescription = name,
                    contentScale = ContentScale.Crop,
                    imageLoader = AppServices.imageLoader,
                    modifier = Modifier.size(48.dp).clip(RoundedCornerShape(6.dp))
                )
                Spacer(Modifier.width(8.dp))
            }
            Column(Modifier.weight(1f)) {
                Text("#${index + 1}  $name", fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(
                    version, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.outline,
                    maxLines = 2, overflow = TextOverflow.Ellipsis
                )
            }
            IconButton(onClick = onRemove, modifier = Modifier.size(52.dp)) {
                Icon(Icons.Default.Close, contentDescription = "移除", tint = MaterialTheme.colorScheme.error)
            }
        }
        var weightText by remember { mutableStateOf(String.format(Locale.US, "%.2f", weight)) }
        LaunchedEffect(weight) {
            if (weightText.toFloatOrNull() != weight) weightText = String.format(Locale.US, "%.2f", weight)
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("权重", style = MaterialTheme.typography.bodySmall, modifier = Modifier.width(40.dp))
            var sliderWeight by remember { mutableFloatStateOf(weight) }
            LaunchedEffect(weight) { sliderWeight = weight }
            Slider(
                value = sliderWeight,
                onValueChange = { sliderWeight = it; onWeight(it) },
                valueRange = 0f..1.5f,
                steps = 29,
                modifier = Modifier.weight(1f)
            )
            OutlinedTextField(
                value = weightText,
                onValueChange = { s ->
                    weightText = s
                    s.toFloatOrNull()?.let { v -> if (v in 0f..1.5f) onWeight(v) }
                },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                singleLine = true,
                textStyle = MaterialTheme.typography.bodySmall,
                modifier = Modifier.width(76.dp)
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun IntDropdown(
    label: String, value: Int, options: List<Int>, onSelect: (Int) -> Unit, modifier: Modifier = Modifier
) {
    var expanded by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = { expanded = it }, modifier = modifier) {
        OutlinedTextField(
            value = value.toString(), onValueChange = {}, readOnly = true,
            label = { Text(label) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
            modifier = Modifier.menuAnchor().fillMaxWidth()
        )
        ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            options.forEach { opt ->
                DropdownMenuItem(text = { Text("$opt") }, onClick = { onSelect(opt); expanded = false })
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TextDropdown(label: String, value: String, options: List<String>, onSelect: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = { expanded = it }, modifier = Modifier.fillMaxWidth()) {
        OutlinedTextField(
            value = value, onValueChange = {}, readOnly = true,
            label = { Text(label) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
            modifier = Modifier.menuAnchor().fillMaxWidth()
        )
        ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            options.forEach { opt ->
                DropdownMenuItem(text = { Text(opt) }, onClick = { onSelect(opt); expanded = false })
            }
        }
    }
}

@Composable
private fun StepRow(label: String, value: Int, range: IntRange, onChange: (Int) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, modifier = Modifier.weight(1f), fontSize = 14.sp)
            Text("$value", fontWeight = FontWeight.Bold, fontSize = 15.sp)
        }
        Slider(
            value = value.toFloat(), onValueChange = { onChange(it.roundToInt()) },
            valueRange = range.first.toFloat()..range.last.toFloat(),
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
private fun SliderRow(
    label: String, value: Float, range: ClosedFloatingPointRange<Float>, steps: Int,
    format: (Float) -> String, onChange: (Float) -> Unit, onDone: () -> Unit
) {
    var current by remember { mutableFloatStateOf(value) }
    LaunchedEffect(value) { current = value }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, modifier = Modifier.weight(1f), fontSize = 14.sp)
            Text(format(current), fontWeight = FontWeight.Bold, fontSize = 15.sp)
        }
        Slider(
            value = current,
            onValueChange = { current = it; onChange(it) },
            onValueChangeFinished = onDone,
            valueRange = range,
            steps = steps,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ModelPickerSheet(
    type: String, items: List<ModelItem>, loading: Boolean, error: String?,
    onSearch: (String) -> Unit, onSelect: (ModelItem) -> Unit, onDismiss: () -> Unit
) {
    var query by remember { mutableStateOf("") }
    // LoRA 必须带关键词搜索后才展示列表；底模保留「打开即列出」的行为
    val requireKeyword = type != "Checkpoint"
    var searched by remember { mutableStateOf(false) }
    val showList = !requireKeyword || searched
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier.fillMaxWidth().height(560.dp).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (type == "Checkpoint") "选择底模" else "添加 LoRA（可添加 6 个）",
                    fontSize = 17.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f)
                )
                IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, contentDescription = "关闭") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = query, onValueChange = { query = it },
                    placeholder = { Text("搜索 ${if (type == "Checkpoint") "底模" else "LoRA"} 名称") },
                    singleLine = true, modifier = Modifier.weight(1f).height(56.dp)
                )
                Button(
                    onClick = {
                        onSearch(query.trim())
                        searched = true
                    },
                    enabled = !requireKeyword || query.isNotBlank(),
                    modifier = Modifier.height(56.dp)
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text("搜索")
                }
            }
            if (requireKeyword && !searched) {
                Text(
                    "输入 LoRA 关键词后点「搜索」才会加载列表（如 anime、pixel、风格名）",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.outline,
                    modifier = Modifier.padding(top = 4.dp)
                )
            }
            if (loading) {
                Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.Center) {
                    CircularProgressIndicator()
                }
            }
            // 错误提示放在面板内，否则被弹窗挡住看不到
            error?.let { err ->
                Text(
                    err,
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(top = 4.dp)
                )
            }
            Column(
                Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                if (showList) {
                    if (!loading && items.isEmpty()) {
                        Text(
                            if (requireKeyword) "没有匹配的模型，换个关键词试试" else "列表为空，点「搜索」加载",
                            color = MaterialTheme.colorScheme.outline,
                            modifier = Modifier.padding(16.dp)
                        )
                    }
                }
                if (showList) items.forEach { item ->
                    androidx.compose.material3.Surface(
                        onClick = {
                            onSelect(item)
                            LogStore.d("UI", "选择 $type ${item.displayLabel} id=${item.versionId}")
                        },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            if (item.cover.isNotBlank()) {
                                AsyncImage(
                                    model = AppServices.imageRequest(item.cover),
                                    contentDescription = item.name,
                                    contentScale = ContentScale.Crop,
                                    imageLoader = AppServices.imageLoader,
                                    modifier = Modifier.size(48.dp).clip(RoundedCornerShape(6.dp))
                                )
                                Spacer(Modifier.width(8.dp))
                            }
                            Column(Modifier.weight(1f)) {
                                Text(item.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    versionText(
                                        item.versionName,
                                        item.sdSubVersion.ifBlank { item.sdVersion },
                                        item.versionId
                                    ),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.outline,
                                    maxLines = 2, overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}
