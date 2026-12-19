package com.tessera.mobile.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.tessera.mobile.viewmodel.TesseraUiState
import java.time.LocalDate

private data class NumericPoint(val date: String, val value: Double)

private fun formatNum(value: Double): String {
    return if (value % 1.0 == 0.0) value.toLong().toString()
    else String.format(java.util.Locale.US, "%.2f", value).trimEnd('0').trimEnd('.')
}

@Composable
fun AnalyticsScreen(state: TesseraUiState) {
    val numberSections = remember(state.sections) {
        state.sections.filter { it.type == "number" }
    }
    var selectedSectionId by remember {
        mutableStateOf<String?>(null)
    }
    var rangeDays by remember { mutableIntStateOf(30) }

    val activeSection = numberSections.firstOrNull { it.id == selectedSectionId } ?: numberSections.firstOrNull()

    val points = remember(state.allDayEntries, activeSection?.id, rangeDays) {
        if (activeSection == null) return@remember emptyList()
        val cutoff = LocalDate.now().minusDays(rangeDays.toLong()).toString()
        state.allDayEntries
            .filter { it.sectionId == activeSection.id && it.date >= cutoff }
            .mapNotNull { entry ->
                val v = entry.value.trim().toDoubleOrNull() ?: return@mapNotNull null
                NumericPoint(entry.date, v)
            }
            .sortedBy { it.date }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Overview summary card (works even with only text sections)
        item(key = "overview") {
            Card(
                shape = RoundedCornerShape(14.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    horizontalArrangement = Arrangement.SpaceAround
                ) {
                    StatColumn("累计记录天数", state.datesWithData.size.toString())
                    StatColumn("便签总数", state.notes.count { !it.archived }.toString())
                    StatColumn("收藏条数", state.metadata.favorites.size.toString())
                }
            }
        }

        if (numberSections.isEmpty()) {
            item(key = "no-num-sections") {
                Card(
                    shape = RoundedCornerShape(14.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "暂无数字版块。可在 Windows 端「设置 → 数据版块」添加数字版块并同步后在此查看趋势。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(16.dp)
                    )
                }
            }
        } else {
            item(key = "controls") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        for (sec in numberSections) {
                            FilterChip(
                                selected = sec.id == activeSection?.id,
                                onClick = { selectedSectionId = sec.id },
                                label = { Text(sec.name) }
                            )
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (days in listOf(30, 90, 365)) {
                            FilterChip(
                                selected = rangeDays == days,
                                onClick = { rangeDays = days },
                                label = { Text("近 $days 天") }
                            )
                        }
                    }
                }
            }

            item(key = "chart-card") {
                val unit = activeSection?.unit?.takeIf { it.isNotBlank() }?.let { " $it" }.orEmpty()
                val lineColor = parseHexColor(activeSection?.color, MaterialTheme.colorScheme.primary)
                Card(
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Text(
                            text = "${activeSection?.name ?: ""} · 近 $rangeDays 天趋势",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )

                        if (points.isEmpty()) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(140.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "该时间范围内暂无记录",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        } else {
                            val latest = points.last().value
                            val avg = points.map { it.value }.average()
                            val min = points.minOf { it.value }
                            val max = points.maxOf { it.value }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                StatColumn("最新", "${formatNum(latest)}$unit")
                                StatColumn("均值", "${formatNum(avg)}$unit")
                                StatColumn("最低", "${formatNum(min)}$unit")
                                StatColumn("最高", "${formatNum(max)}$unit")
                            }

                            SimpleLineChart(
                                points = points,
                                lineColor = lineColor,
                                gridColor = MaterialTheme.colorScheme.outlineVariant,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(180.dp)
                            )

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = points.first().date,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    text = "共 ${points.size} 条记录",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    text = points.last().date,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StatColumn(label: String, value: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = value,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun SimpleLineChart(
    points: List<NumericPoint>,
    lineColor: Color,
    gridColor: Color,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier.padding(vertical = 8.dp, horizontal = 4.dp)) {
        val w = size.width
        val h = size.height
        if (w <= 0f || h <= 0f || points.isEmpty()) return@Canvas

        // Draw 3 subtle horizontal reference lines.
        for (i in 0..2) {
            val y = h * (i / 2f)
            drawLine(color = gridColor, start = Offset(0f, y), end = Offset(w, y), strokeWidth = 1.dp.toPx())
        }

        val minVal = points.minOf { it.value }
        val maxVal = points.maxOf { it.value }
        val span = (maxVal - minVal).takeIf { it > 0.0 } ?: 1.0

        val coords = points.mapIndexed { idx, p ->
            val x = if (points.size == 1) w / 2f else (idx.toFloat() / (points.size - 1).toFloat()) * w
            val norm = if (maxVal == minVal) 0.5 else (p.value - minVal) / span
            val y = (h - norm * h).toFloat().coerceIn(4f, h - 4f)
            Offset(x, y)
        }

        if (coords.size >= 2) {
            val path = Path().apply {
                moveTo(coords.first().x, coords.first().y)
                for (i in 1 until coords.size) {
                    lineTo(coords[i].x, coords[i].y)
                }
            }
            drawPath(
                path = path,
                color = lineColor,
                style = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
            )
        }

        val dotRadius = if (coords.size <= 35) 3.5.dp.toPx() else 2.dp.toPx()
        for (pt in coords) {
            drawCircle(color = lineColor, radius = dotRadius, center = pt)
        }
    }
}
