package com.tessera.mobile.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Unarchive
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.tessera.mobile.data.NoteItem
import com.tessera.mobile.data.TiptapDocument
import com.tessera.mobile.ui.components.TiptapViewer
import com.tessera.mobile.viewmodel.TesseraUiState

@Composable
fun NotesScreen(
    state: TesseraUiState,
    onCreateNote: (title: String, body: String) -> Unit,
    onUpdatePlainNote: (id: String, title: String, body: String) -> Unit,
    onAppendToNote: (id: String, title: String?, appendText: String) -> Unit,
    onTogglePin: (String) -> Unit,
    onToggleArchive: (String) -> Unit,
    onDeleteNote: (String) -> Unit
) {
    var query by remember { mutableStateOf("") }
    var showArchived by remember { mutableStateOf(false) }
    var createOpen by remember { mutableStateOf(false) }
    var selectedNoteId by remember { mutableStateOf<String?>(null) }

    val selectedNote = remember(state.notes, selectedNoteId) {
        state.notes.firstOrNull { it.id == selectedNoteId }
    }

    val filteredNotes = remember(state.notes, query, showArchived) {
        val needle = query.trim().lowercase()
        state.notes
            .filter { it.archived == showArchived }
            .filter { note ->
                if (needle.isEmpty()) true
                else {
                    val plain = TiptapDocument.extractPlainText(note.content)
                    "${note.displayTitle} $plain".lowercase().contains(needle)
                }
            }
            .sortedWith(compareByDescending<NoteItem> { it.pinned }.thenByDescending { it.updatedAt })
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text("搜索便签标题或正文...") },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                )

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = !showArchived,
                        onClick = { showArchived = false },
                        label = { Text("使用中 (${state.notes.count { !it.archived }})") }
                    )
                    FilterChip(
                        selected = showArchived,
                        onClick = { showArchived = true },
                        label = { Text("已归档 (${state.notes.count { it.archived }})") }
                    )
                }
            }

            if (filteredNotes.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(32.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (query.isNotBlank()) "没有匹配的便签" else if (showArchived) "暂无归档便签" else "暂无便签，点右下角 + 新建一条",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 88.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(filteredNotes, key = { it.id }) { note ->
                        val snippet = remember(note.content) { TiptapDocument.extractPlainText(note.content) }
                        Card(
                            shape = RoundedCornerShape(14.dp),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                            elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { selectedNoteId = note.id }
                        ) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    if (note.pinned) {
                                        Icon(
                                            Icons.Filled.PushPin,
                                            contentDescription = "已置顶",
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                    Text(
                                        text = note.displayTitle,
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    note.dateLink?.let { link ->
                                        Surface(
                                            color = MaterialTheme.colorScheme.primaryContainer,
                                            shape = RoundedCornerShape(6.dp)
                                        ) {
                                            val label = if (link.type == "range" && link.start != link.end) {
                                                "${link.start.drop(5)} ~ ${link.end.drop(5)}"
                                            } else link.start.drop(5)
                                            Text(
                                                text = label,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                            )
                                        }
                                    }
                                }

                                if (snippet.isNotBlank()) {
                                    Text(
                                        text = snippet,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 3,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }

                                Text(
                                    text = "更新于 ${formatIsoLocalTime(note.updatedAt)}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
        }

        FloatingActionButton(
            onClick = { createOpen = true },
            containerColor = MaterialTheme.colorScheme.primary,
            contentColor = MaterialTheme.colorScheme.onPrimary,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(18.dp)
        ) {
            Icon(Icons.Default.Add, contentDescription = "新建便签")
        }
    }

    if (createOpen) {
        var title by remember { mutableStateOf("") }
        var body by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { createOpen = false },
            title = { Text("新建便签") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = title,
                        onValueChange = { title = it },
                        singleLine = true,
                        label = { Text("标题") },
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = body,
                        onValueChange = { body = it },
                        label = { Text("正文（纯文本）") },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(180.dp)
                    )
                }
            },
            confirmButton = {
                FilledTonalButton(
                    enabled = title.isNotBlank() || body.isNotBlank(),
                    onClick = {
                        onCreateNote(title, body)
                        createOpen = false
                    }
                ) {
                    Text("保存")
                }
            },
            dismissButton = {
                TextButton(onClick = { createOpen = false }) { Text("取消") }
            }
        )
    }

    selectedNote?.let { note ->
        NoteDetailDialog(
            note = note,
            onDismiss = { selectedNoteId = null },
            onUpdatePlain = { title, body ->
                onUpdatePlainNote(note.id, title, body)
            },
            onAppend = { title, appendText ->
                onAppendToNote(note.id, title, appendText)
            },
            onTogglePin = { onTogglePin(note.id) },
            onToggleArchive = {
                onToggleArchive(note.id)
                selectedNoteId = null
            },
            onDelete = {
                onDeleteNote(note.id)
                selectedNoteId = null
            }
        )
    }
}

@Composable
private fun NoteDetailDialog(
    note: NoteItem,
    onDismiss: () -> Unit,
    onUpdatePlain: (String, String) -> Unit,
    onAppend: (String?, String) -> Unit,
    onTogglePin: () -> Unit,
    onToggleArchive: () -> Unit,
    onDelete: () -> Unit
) {
    val isPlain = remember(note.content) { TiptapDocument.isPlainParagraphDoc(note.content) }
    var editingPlain by remember(note.id) { mutableStateOf(false) }
    var appending by remember(note.id) { mutableStateOf(false) }
    var confirmDelete by remember(note.id) { mutableStateOf(false) }

    var draftTitle by remember(note.id) { mutableStateOf(note.title) }
    var draftPlain by remember(note.id) { mutableStateOf("") }
    var draftAppend by remember(note.id) { mutableStateOf("") }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("删除便签") },
            text = { Text("确定要删除便签「${note.displayTitle}」吗？同步后也会从其他设备移除。") },
            confirmButton = {
                FilledTonalButton(onClick = {
                    confirmDelete = false
                    onDelete()
                }) { Text("确认删除") }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) { Text("取消") }
            }
        )
        return
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = note.displayTitle,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                IconButton(onClick = onTogglePin, modifier = Modifier.size(36.dp)) {
                    Icon(
                        imageVector = if (note.pinned) Icons.Filled.PushPin else Icons.Outlined.PushPin,
                        contentDescription = "置顶",
                        tint = if (note.pinned) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp)
                    )
                }
                IconButton(onClick = onToggleArchive, modifier = Modifier.size(36.dp)) {
                    Icon(
                        imageVector = if (note.archived) Icons.Filled.Unarchive else Icons.Filled.Archive,
                        contentDescription = "归档",
                        modifier = Modifier.size(20.dp)
                    )
                }
                IconButton(onClick = { confirmDelete = true }, modifier = Modifier.size(36.dp)) {
                    Icon(
                        imageVector = Icons.Filled.Delete,
                        contentDescription = "删除",
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                when {
                    editingPlain -> {
                        OutlinedTextField(
                            value = draftTitle,
                            onValueChange = { draftTitle = it },
                            label = { Text("标题") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = draftPlain,
                            onValueChange = { draftPlain = it },
                            label = { Text("正文") },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(200.dp)
                        )
                    }
                    appending -> {
                        Text(
                            text = "原内容保持不变，下方文字将作为新段落追加到便签末尾：",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        OutlinedTextField(
                            value = draftAppend,
                            onValueChange = { draftAppend = it },
                            placeholder = { Text("输入要追加的内容...") },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(160.dp)
                        )
                    }
                    else -> {
                        if (!isPlain) {
                            Text(
                                text = "含桌面端富文本排版（只读预览，可通过「追加」无损补充内容）",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        TiptapViewer(doc = note.content)
                    }
                }
            }
        },
        confirmButton = {
            when {
                editingPlain -> {
                    FilledTonalButton(onClick = {
                        onUpdatePlain(draftTitle, draftPlain)
                        editingPlain = false
                    }) { Text("保存") }
                }
                appending -> {
                    FilledTonalButton(
                        enabled = draftAppend.isNotBlank(),
                        onClick = {
                            onAppend(null, draftAppend)
                            draftAppend = ""
                            appending = false
                        }
                    ) { Text("确认追加") }
                }
                else -> {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (isPlain) {
                            OutlinedButton(onClick = {
                                draftTitle = note.title
                                draftPlain = TiptapDocument.plainParagraphDocToText(note.content)
                                editingPlain = true
                            }) {
                                Icon(Icons.Default.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("编辑")
                            }
                        }
                        FilledTonalButton(onClick = {
                            draftAppend = ""
                            appending = true
                        }) {
                            Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("追加")
                        }
                    }
                }
            }
        },
        dismissButton = {
            TextButton(onClick = {
                if (editingPlain || appending) {
                    editingPlain = false
                    appending = false
                    draftAppend = ""
                } else {
                    onDismiss()
                }
            }) {
                Text(if (editingPlain || appending) "返回" else "关闭")
            }
        }
    )
}

internal fun formatIsoLocalTime(iso: String?): String {
    if (iso.isNullOrBlank()) return "尚未同步"
    return runCatching {
        val zdt = java.time.Instant.parse(iso).atZone(java.time.ZoneId.systemDefault())
        java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").format(zdt)
    }.getOrElse { iso.take(16).replace('T', ' ') }
}
