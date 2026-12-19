package com.tessera.mobile.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.tessera.mobile.data.DayEntryRecord
import com.tessera.mobile.data.SectionItem
import com.tessera.mobile.data.TiptapDocument
import com.tessera.mobile.ui.components.TiptapViewer
import com.tessera.mobile.viewmodel.TesseraUiState
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.DateTimeFormatter

private val DATE_HEADER_FORMATTER = DateTimeFormatter.ofPattern("yyyy年M月d日")

private fun weekdayLabel(date: LocalDate): String = when (date.dayOfWeek) {
    DayOfWeek.MONDAY -> "周一"
    DayOfWeek.TUESDAY -> "周二"
    DayOfWeek.WEDNESDAY -> "周三"
    DayOfWeek.THURSDAY -> "周四"
    DayOfWeek.FRIDAY -> "周五"
    DayOfWeek.SATURDAY -> "周六"
    DayOfWeek.SUNDAY -> "周日"
}

internal fun parseHexColor(hex: String?, fallback: Color): Color {
    if (hex.isNullOrBlank()) return fallback
    return runCatching {
        val cleaned = hex.trim().removePrefix("#")
        when (cleaned.length) {
            3 -> {
                val r = cleaned[0].toString().repeat(2)
                val g = cleaned[1].toString().repeat(2)
                val b = cleaned[2].toString().repeat(2)
                Color(android.graphics.Color.parseColor("#$r$g$b"))
            }
            6 -> Color(android.graphics.Color.parseColor("#$cleaned"))
            // CSS uses #RRGGBBAA whereas Android parseColor expects #AARRGGBB.
            8 -> Color(android.graphics.Color.parseColor("#${cleaned.substring(6, 8)}${cleaned.substring(0, 6)}"))
            else -> fallback
        }
    }.getOrDefault(fallback)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TodayScreen(
    state: TesseraUiState,
    onStepDate: (Long) -> Unit,
    onJumpToday: () -> Unit,
    onActivateSection: (String) -> Unit,
    onCloseEmptySection: (String) -> Unit,
    onSavePlainText: (String, String, String) -> Unit,
    onAppendText: (String, String, String) -> Unit,
    onSaveNumber: (String, String, String) -> Unit,
    onToggleFavorite: (String, String) -> Unit
) {
    val dateStr = state.selectedDate.toString()
    val isToday = state.selectedDate == LocalDate.now()
    val favoriteKeys = remember(state.metadata.favorites) {
        state.metadata.favorites.map { it.key }.toSet()
    }

    val visibleSections = remember(state.sections, state.dayEntries, state.addedOptionalSections) {
        state.sections.filter { section ->
            section.resident ||
                state.dayEntries.containsKey(section.id) ||
                state.addedOptionalSections.contains(section.id)
        }
    }
    val addableSections = remember(state.sections, state.dayEntries, state.addedOptionalSections) {
        state.sections.filter { section ->
            !section.resident &&
                !state.dayEntries.containsKey(section.id) &&
                !state.addedOptionalSections.contains(section.id)
        }
    }

    // Active dialog states for editing/appending text or numbers
    var editTextDialog by remember { mutableStateOf<Pair<SectionItem, String>?>(null) }
    var appendTextDialog by remember { mutableStateOf<SectionItem?>(null) }
    var editNumberDialog by remember { mutableStateOf<Pair<SectionItem, String>?>(null) }

    Column(modifier = Modifier.fillMaxSize()) {
        // Date Navigation Bar
        Surface(
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 1.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                IconButton(onClick = { onStepDate(-1) }) {
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = "前一天")
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "${state.selectedDate.format(DATE_HEADER_FORMATTER)} ${weekdayLabel(state.selectedDate)}",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    if (!isToday) {
                        AssistChip(
                            onClick = onJumpToday,
                            label = { Text("今日") }
                        )
                    }
                }

                IconButton(onClick = { onStepDate(1) }) {
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = "后一天")
                }
            }
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            items(visibleSections, key = { it.id }) { section ->
                val entry = state.dayEntries[section.id]
                val isFav = favoriteKeys.contains("$dateStr::${section.id}")
                if (section.type == "number") {
                    NumberSectionCard(
                        section = section,
                        entry = entry,
                        isFavorite = isFav,
                        canClose = !section.resident && entry == null,
                        onClose = { onCloseEmptySection(section.id) },
                        onToggleFavorite = { onToggleFavorite(dateStr, section.id) },
                        onStep = { delta ->
                            val current = entry?.value?.toDoubleOrNull() ?: 0.0
                            val next = current + delta
                            val formatted = if (next % 1.0 == 0.0) {
                                next.toLong().toString()
                            } else {
                                String.format(java.util.Locale.US, "%.2f", next).trimEnd('0').trimEnd('.')
                            }
                            onSaveNumber(dateStr, section.id, formatted)
                        },
                        onEdit = { editNumberDialog = section to (entry?.value ?: "") }
                    )
                } else {
                    TextSectionCard(
                        section = section,
                        entry = entry,
                        isFavorite = isFav,
                        canClose = !section.resident && entry == null,
                        onClose = { onCloseEmptySection(section.id) },
                        onToggleFavorite = { onToggleFavorite(dateStr, section.id) },
                        onEditPlain = { initial -> editTextDialog = section to initial },
                        onAppend = { appendTextDialog = section }
                    )
                }
            }

            if (addableSections.isNotEmpty()) {
                item(key = "add-sections") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "添加更多版块",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            for (section in addableSections) {
                                AssistChip(
                                    onClick = { onActivateSection(section.id) },
                                    leadingIcon = {
                                        Icon(
                                            Icons.Default.Add,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    },
                                    label = { Text(section.name) }
                                )
                            }
                        }
                    }
                }
            }

            item { Spacer(modifier = Modifier.height(24.dp)) }
        }
    }

    // Plain-text editor dialog (only used for empty or pure plain-paragraph entries)
    editTextDialog?.let { (section, initialText) ->
        var draft by remember(section.id, initialText) { mutableStateOf(initialText) }
        AlertDialog(
            onDismissRequest = { editTextDialog = null },
            title = { Text("编辑 · ${section.name}") },
            text = {
                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(220.dp),
                    placeholder = { Text("输入纯文本内容（换行会自动分成段落）...") }
                )
            },
            confirmButton = {
                FilledTonalButton(onClick = {
                    onSavePlainText(dateStr, section.id, draft)
                    editTextDialog = null
                }) {
                    Text("保存")
                }
            },
            dismissButton = {
                TextButton(onClick = { editTextDialog = null }) {
                    Text("取消")
                }
            }
        )
    }

    // Lossless append dialog (preserves all desktop rich-text formatting/tables/links untouched)
    appendTextDialog?.let { section ->
        var draft by remember(section.id) { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { appendTextDialog = null },
            title = { Text("追加段落 · ${section.name}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "新内容将直接追加到原记录末尾，完整保留桌面端已有排版、列表与表格。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = draft,
                        onValueChange = { draft = it },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(180.dp),
                        placeholder = { Text("输入要追加的内容...") }
                    )
                }
            },
            confirmButton = {
                FilledTonalButton(
                    enabled = draft.isNotBlank(),
                    onClick = {
                        onAppendText(dateStr, section.id, draft)
                        appendTextDialog = null
                    }
                ) {
                    Text("追加")
                }
            },
            dismissButton = {
                TextButton(onClick = { appendTextDialog = null }) {
                    Text("取消")
                }
            }
        )
    }

    // Number input dialog
    editNumberDialog?.let { (section, initialVal) ->
        var draft by remember(section.id, initialVal) { mutableStateOf(initialVal) }
        val isValidNumber = draft.isBlank() || draft.trim().toDoubleOrNull() != null
        AlertDialog(
            onDismissRequest = { editNumberDialog = null },
            title = { Text(section.name) },
            text = {
                OutlinedTextField(
                    value = draft,
                    onValueChange = { input ->
                        if (input.isEmpty() || input.matches(Regex("^-?\\d*\\.?\\d*$"))) {
                            draft = input
                        }
                    },
                    singleLine = true,
                    isError = !isValidNumber,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    suffix = if (section.unit.isNotBlank()) ({ Text(section.unit) }) else null,
                    placeholder = { Text("留空则清除今日数值") },
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                FilledTonalButton(
                    enabled = isValidNumber,
                    onClick = {
                        onSaveNumber(dateStr, section.id, draft)
                        editNumberDialog = null
                    }
                ) {
                    Text("保存")
                }
            },
            dismissButton = {
                TextButton(onClick = { editNumberDialog = null }) {
                    Text("取消")
                }
            }
        )
    }
}

@Composable
private fun TextSectionCard(
    section: SectionItem,
    entry: DayEntryRecord?,
    isFavorite: Boolean,
    canClose: Boolean,
    onClose: () -> Unit,
    onToggleFavorite: () -> Unit,
    onEditPlain: (String) -> Unit,
    onAppend: () -> Unit
) {
    val dotColor = parseHexColor(section.color, MaterialTheme.colorScheme.primary)
    val doc = remember(entry?.value) { TiptapDocument.parseToDoc(entry?.value) }
    val isEmpty = remember(entry?.value) { TiptapDocument.isEntryValueEmpty(entry?.value) }
    val isPlain = remember(doc) { TiptapDocument.isPlainParagraphDoc(doc) }

    Card(
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(9.dp)
                        .clip(CircleShape)
                        .background(dotColor)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = section.name,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f)
                )
                if (!isEmpty && !isPlain) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = RoundedCornerShape(6.dp)
                    ) {
                        Text(
                            text = "富文本保护",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }
                if (!isEmpty) {
                    IconButton(onClick = onToggleFavorite, modifier = Modifier.size(34.dp)) {
                        Icon(
                            imageVector = if (isFavorite) Icons.Filled.Star else Icons.Outlined.StarBorder,
                            contentDescription = "收藏",
                            tint = if (isFavorite) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
                if (canClose) {
                    IconButton(onClick = onClose, modifier = Modifier.size(34.dp)) {
                        Icon(Icons.Default.Close, contentDescription = "关闭", modifier = Modifier.size(18.dp))
                    }
                }
            }

            if (isEmpty) {
                Text(
                    text = "今天还没有记录，点击下方按钮开始写点什么。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                TiptapViewer(doc = doc)
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (isEmpty) {
                    FilledTonalButton(onClick = { onEditPlain("") }) {
                        Icon(Icons.Default.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("写一条记录")
                    }
                } else if (isPlain) {
                    OutlinedButton(onClick = { onEditPlain(TiptapDocument.plainParagraphDocToText(doc)) }) {
                        Icon(Icons.Default.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("编辑")
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    FilledTonalButton(onClick = onAppend) {
                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("追加")
                    }
                } else {
                    FilledTonalButton(onClick = onAppend) {
                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("无损追加段落")
                    }
                }
            }
        }
    }
}

@Composable
private fun NumberSectionCard(
    section: SectionItem,
    entry: DayEntryRecord?,
    isFavorite: Boolean,
    canClose: Boolean,
    onClose: () -> Unit,
    onToggleFavorite: () -> Unit,
    onStep: (Double) -> Unit,
    onEdit: () -> Unit
) {
    val dotColor = parseHexColor(section.color, MaterialTheme.colorScheme.primary)
    val valueText = entry?.value?.takeIf { it.isNotBlank() }

    Card(
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(9.dp)
                            .clip(CircleShape)
                            .background(dotColor)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = section.name,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                Text(
                    text = if (valueText != null) {
                        if (section.unit.isNotBlank()) "$valueText ${section.unit}" else valueText
                    } else "未记录",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    color = if (valueText != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                FilledTonalIconButton(onClick = { onStep(-1.0) }, modifier = Modifier.size(36.dp)) {
                    Icon(Icons.Default.Remove, contentDescription = "减 1", modifier = Modifier.size(18.dp))
                }
                FilledTonalIconButton(onClick = { onStep(1.0) }, modifier = Modifier.size(36.dp)) {
                    Icon(Icons.Default.Add, contentDescription = "加 1", modifier = Modifier.size(18.dp))
                }
                OutlinedButton(onClick = onEdit, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)) {
                    Text("输入")
                }
                if (valueText != null) {
                    IconButton(onClick = onToggleFavorite, modifier = Modifier.size(34.dp)) {
                        Icon(
                            imageVector = if (isFavorite) Icons.Filled.Star else Icons.Outlined.StarBorder,
                            contentDescription = "收藏",
                            tint = if (isFavorite) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(19.dp)
                        )
                    }
                }
                if (canClose) {
                    IconButton(onClick = onClose, modifier = Modifier.size(34.dp)) {
                        Icon(Icons.Default.Close, contentDescription = "关闭", modifier = Modifier.size(18.dp))
                    }
                }
            }
        }
    }
}
