package com.tessera.mobile.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.tessera.mobile.data.DayEntryRecord
import com.tessera.mobile.data.TiptapDocument
import com.tessera.mobile.viewmodel.TesseraUiState
import java.time.LocalDate

private data class TimelineDayGroup(
    val date: String,
    val entries: List<DayEntryRecord>
)

@Composable
fun TimelineScreen(
    state: TesseraUiState,
    onOpenDate: (LocalDate) -> Unit
) {
    var query by remember { mutableStateOf("") }
    var selectedSectionId by remember { mutableStateOf<String?>(null) }
    var favoritesOnly by remember { mutableStateOf(false) }

    val sectionMap = remember(state.sections) { state.sections.associateBy { it.id } }
    val favoriteKeys = remember(state.metadata.favorites) {
        state.metadata.favorites.map { it.key }.toSet()
    }

    val groups = remember(state.allDayEntries, query, selectedSectionId, favoritesOnly, favoriteKeys, sectionMap) {
        val needle = query.trim().lowercase()
        val filtered = state.allDayEntries.filter { entry ->
            if (selectedSectionId != null && entry.sectionId != selectedSectionId) return@filter false
            if (favoritesOnly && !favoriteKeys.contains("${entry.date}::${entry.sectionId}")) return@filter false
            if (needle.isEmpty()) return@filter true
            val secName = sectionMap[entry.sectionId]?.name ?: entry.sectionId
            val plain = if (sectionMap[entry.sectionId]?.type == "number") entry.value
            else TiptapDocument.extractPlainTextFromValue(entry.value)
            "${entry.date} $secName $plain".lowercase().contains(needle)
        }
        filtered
            .groupBy { it.date }
            .entries
            .sortedByDescending { it.key }
            .map { (date, list) ->
                TimelineDayGroup(
                    date = date,
                    entries = list.sortedBy { sectionMap[it.sectionId]?.order ?: Int.MAX_VALUE }
                )
            }
    }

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
                placeholder = { Text("全文搜索历史记录...") },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilterChip(
                    selected = selectedSectionId == null && !favoritesOnly,
                    onClick = {
                        selectedSectionId = null
                        favoritesOnly = false
                    },
                    label = { Text("全部") }
                )
                FilterChip(
                    selected = favoritesOnly,
                    onClick = { favoritesOnly = !favoritesOnly },
                    label = { Text("仅收藏") }
                )
                for (section in state.sections) {
                    FilterChip(
                        selected = selectedSectionId == section.id,
                        onClick = {
                            selectedSectionId = if (selectedSectionId == section.id) null else section.id
                        },
                        label = { Text(section.name) }
                    )
                }
            }
        }

        if (groups.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(32.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = if (query.isNotBlank() || favoritesOnly || selectedSectionId != null) "没有找到符合条件的记录" else "还没有任何历史记录",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(groups, key = { it.date }) { group ->
                    val parsedDate = remember(group.date) { runCatching { LocalDate.parse(group.date) }.getOrNull() }
                    Card(
                        shape = RoundedCornerShape(14.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = parsedDate != null) {
                                parsedDate?.let(onOpenDate)
                            }
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = group.date,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary
                            )

                            for (entry in group.entries) {
                                val sec = sectionMap[entry.sectionId]
                                val dotColor = parseHexColor(sec?.color, MaterialTheme.colorScheme.primary)
                                val isFav = favoriteKeys.contains("${entry.date}::${entry.sectionId}")
                                val preview = remember(entry.value, sec?.type) {
                                    if (sec?.type == "number") {
                                        val unit = sec.unit.takeIf { it.isNotBlank() }?.let { " $it" }.orEmpty()
                                        "${entry.value}$unit"
                                    } else {
                                        TiptapDocument.extractPlainTextFromValue(entry.value)
                                    }
                                }
                                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Box(
                                            modifier = Modifier
                                                .size(7.dp)
                                                .clip(CircleShape)
                                                .background(dotColor)
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(
                                            text = sec?.name ?: entry.sectionId,
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.Medium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        if (isFav) {
                                            Spacer(modifier = Modifier.width(4.dp))
                                            Icon(
                                                Icons.Filled.Star,
                                                contentDescription = "已收藏",
                                                tint = MaterialTheme.colorScheme.tertiary,
                                                modifier = Modifier.size(13.dp)
                                            )
                                        }
                                        if (sec?.type == "number") {
                                            Spacer(modifier = Modifier.width(8.dp))
                                            Surface(
                                                color = MaterialTheme.colorScheme.primaryContainer,
                                                shape = RoundedCornerShape(6.dp)
                                            ) {
                                                Text(
                                                    text = preview,
                                                    style = MaterialTheme.typography.labelMedium,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp)
                                                )
                                            }
                                        }
                                    }
                                    if (sec?.type != "number" && preview.isNotBlank()) {
                                        Text(
                                            text = preview,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurface,
                                            maxLines = 3,
                                            overflow = TextOverflow.Ellipsis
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
