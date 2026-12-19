package com.tessera.mobile

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.automirrored.filled.ShowChart
import androidx.compose.material.icons.automirrored.filled.StickyNote2
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.EditNote
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.tessera.mobile.ui.screens.AnalyticsScreen
import com.tessera.mobile.ui.screens.CalendarScreen
import com.tessera.mobile.ui.screens.NotesScreen
import com.tessera.mobile.ui.screens.SettingsScreen
import com.tessera.mobile.ui.screens.TimelineScreen
import com.tessera.mobile.ui.screens.TodayScreen
import com.tessera.mobile.ui.theme.TesseraTheme
import com.tessera.mobile.viewmodel.TesseraViewModel

private enum class BottomTab(val label: String, val icon: ImageVector) {
    TODAY("记录", Icons.Default.EditNote),
    NOTES("便签", Icons.AutoMirrored.Filled.StickyNote2),
    TIMELINE("时间线", Icons.AutoMirrored.Filled.List),
    CALENDAR("日历", Icons.Default.CalendarMonth),
    ANALYTICS("统计", Icons.AutoMirrored.Filled.ShowChart)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TesseraApp(viewModel: TesseraViewModel) {
    val state by viewModel.uiState.collectAsState()
    val snackbarHostState = remember { SnackbarHostState() }
    var activeTabName by rememberSaveable { mutableStateOf(BottomTab.TODAY.name) }
    var settingsOpen by rememberSaveable { mutableStateOf(false) }

    BackHandler(enabled = settingsOpen) {
        settingsOpen = false
    }

    val activeTab = remember(activeTabName) {
        BottomTab.entries.firstOrNull { it.name == activeTabName } ?: BottomTab.TODAY
    }

    LaunchedEffect(Unit) {
        viewModel.messages.collect { message ->
            snackbarHostState.showSnackbar(message)
        }
    }

    TesseraTheme(themeMode = state.themeMode) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = {
                        Text(
                            text = if (settingsOpen) "设置与同步" else "Tessera · ${activeTab.label}",
                            fontWeight = FontWeight.SemiBold
                        )
                    },
                    navigationIcon = {
                        if (settingsOpen) {
                            IconButton(onClick = { settingsOpen = false }) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                            }
                        }
                    },
                    actions = {
                        if (!settingsOpen) {
                            if (state.account.isSignedIn) {
                                IconButton(
                                    onClick = { viewModel.syncNow(silentIfUpToDate = false) },
                                    enabled = !state.syncing
                                ) {
                                    if (state.syncing) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(18.dp),
                                            strokeWidth = 2.dp
                                        )
                                    } else {
                                        Icon(
                                            Icons.Default.Sync,
                                            contentDescription = "立即同步",
                                            tint = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                }
                            }
                            IconButton(onClick = { settingsOpen = true }) {
                                Icon(Icons.Default.Settings, contentDescription = "设置与同步")
                            }
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.surface
                    )
                )
            },
            bottomBar = {
                if (!settingsOpen) {
                    NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
                        for (tab in BottomTab.entries) {
                            NavigationBarItem(
                                selected = activeTab == tab,
                                onClick = { activeTabName = tab.name },
                                icon = { Icon(tab.icon, contentDescription = tab.label) },
                                label = { Text(tab.label) }
                            )
                        }
                    }
                }
            },
            snackbarHost = { SnackbarHost(snackbarHostState) },
            containerColor = MaterialTheme.colorScheme.background
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (settingsOpen) {
                    SettingsScreen(
                        state = state,
                        onTestConnection = viewModel::testConnection,
                        onLogin = viewModel::login,
                        onRegister = viewModel::register,
                        onLogout = viewModel::logout,
                        onSyncNow = { viewModel.syncNow(silentIfUpToDate = false) },
                        onToggleAutoSync = viewModel::setAutoSync,
                        onSelectTheme = viewModel::setThemeMode
                    )
                } else {
                    when (activeTab) {
                        BottomTab.TODAY -> TodayScreen(
                            state = state,
                            onStepDate = viewModel::stepDate,
                            onJumpToday = viewModel::jumpToToday,
                            onActivateSection = viewModel::activateOptionalSection,
                            onCloseEmptySection = viewModel::closeEmptyOptionalSection,
                            onSavePlainText = viewModel::savePlainTextEntry,
                            onAppendText = viewModel::appendToTextEntry,
                            onSaveNumber = viewModel::saveNumberEntry,
                            onToggleFavorite = viewModel::toggleFavorite
                        )
                        BottomTab.NOTES -> NotesScreen(
                            state = state,
                            onCreateNote = { title, body -> viewModel.createPlainNote(title, body) },
                            onUpdatePlainNote = viewModel::updatePlainNote,
                            onAppendToNote = viewModel::appendToNote,
                            onTogglePin = viewModel::toggleNotePinned,
                            onToggleArchive = viewModel::toggleNoteArchived,
                            onDeleteNote = viewModel::deleteNote
                        )
                        BottomTab.TIMELINE -> TimelineScreen(
                            state = state,
                            onOpenDate = { date ->
                                viewModel.selectDate(date)
                                activeTabName = BottomTab.TODAY.name
                            }
                        )
                        BottomTab.CALENDAR -> CalendarScreen(
                            state = state,
                            onOpenDate = { date ->
                                viewModel.selectDate(date)
                                activeTabName = BottomTab.TODAY.name
                            }
                        )
                        BottomTab.ANALYTICS -> AnalyticsScreen(state = state)
                    }
                }
            }
        }
    }
}
