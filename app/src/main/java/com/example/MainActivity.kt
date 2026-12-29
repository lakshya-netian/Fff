package com.example

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Forum
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.TouchApp
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Forum
import androidx.compose.material.icons.rounded.Psychology
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.credentials.CredentialManager
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.example.automation.FloatingControllerService
import com.example.automation.TapFlowAccessibilityBridge
import com.example.core.TapFlowPrefs
import com.example.core.configureAppCheck
import com.example.core.signOut
import com.example.data.ChatMessage
import com.example.data.DataUiState
import com.example.data.MemoryItem
import com.example.data.MistakeLesson
import com.example.data.TapFlowRepository
import com.example.ui.TapFlowViewModel
import com.example.ui.components.ActiveContextSheet
import com.example.ui.components.AddEditLessonSheet
import com.example.ui.components.AddEditMemorySheet
import com.example.ui.components.SettingsSheet
import com.example.ui.components.WakeWordTestDialog
import com.example.ui.screens.AgentScreen
import com.example.ui.screens.AuthScreen
import com.example.ui.screens.BrainScreen
import com.example.ui.screens.BrainSubTab
import com.example.ui.screens.ChatScreen
import com.example.ui.theme.MyApplicationTheme
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth

enum class TapFlowTab(
    val labelRes: Int,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val testTag: String,
) {
    AGENT(R.string.nav_agent, Icons.Rounded.TouchApp, Icons.Outlined.TouchApp, "nav_tab_agent"),
    CHAT(R.string.nav_chat, Icons.Rounded.Forum, Icons.Outlined.Forum, "nav_tab_chat"),
    BRAIN(R.string.nav_brain, Icons.Rounded.Psychology, Icons.Outlined.Psychology, "nav_tab_brain"),
}

class MainActivity : ComponentActivity() {
    private var voiceTriggerNonce by mutableStateOf(0)
    private var pendingWakeCommand by mutableStateOf<Pair<Int, String>?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Configure Firebase App Check with launch intent BEFORE UI, ViewModels, or Firebase calls
        configureAppCheck(this, intent)

        handleOverlayIntent(intent)

        enableEdgeToEdge()
        setContent {
            MyApplicationTheme {
                AppContent(
                    voiceTriggerNonce = voiceTriggerNonce,
                    pendingWakeCommand = pendingWakeCommand,
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleOverlayIntent(intent)
    }

    private fun handleOverlayIntent(intent: Intent?) {
        if (intent == null) return
        val cmd = intent.getStringExtra(FloatingControllerService.EXTRA_PENDING_COMMAND)?.trim()
        if (!cmd.isNullOrEmpty()) {
            val nextId = (pendingWakeCommand?.first ?: 0) + 1
            pendingWakeCommand = nextId to cmd
            intent.removeExtra(FloatingControllerService.EXTRA_PENDING_COMMAND)
        } else if (intent.getBooleanExtra(FloatingControllerService.EXTRA_TRIGGER_VOICE, false)) {
            voiceTriggerNonce++
            intent.removeExtra(FloatingControllerService.EXTRA_TRIGGER_VOICE)
        }
    }
}

@Composable
private fun AppContent(
    voiceTriggerNonce: Int,
    pendingWakeCommand: Pair<Int, String>?,
) {
    var currentUser by remember { mutableStateOf(Firebase.auth.currentUser) }

    DisposableEffect(Unit) {
        val listener = FirebaseAuth.AuthStateListener { auth ->
            currentUser = auth.currentUser
        }
        Firebase.auth.addAuthStateListener(listener)
        onDispose { Firebase.auth.removeAuthStateListener(listener) }
    }

    val user = currentUser
    if (user == null) {
        AuthScreen(onAuthSuccess = { currentUser = Firebase.auth.currentUser })
    } else {
        key(user.uid) {
            TapFlowAuthenticatedShell(
                userId = user.uid,
                displayName = user.displayName.orEmpty(),
                email = user.email,
                voiceTriggerNonce = voiceTriggerNonce,
                pendingWakeCommand = pendingWakeCommand,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TapFlowAuthenticatedShell(
    userId: String,
    displayName: String,
    email: String?,
    voiceTriggerNonce: Int,
    pendingWakeCommand: Pair<Int, String>?,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val credentialManager = remember(context) { CredentialManager.create(context) }

    val viewModel: TapFlowViewModel = viewModel(
        key = userId,
        factory = viewModelFactory {
            initializer {
                TapFlowViewModel(
                    userId = userId,
                    appContext = context.applicationContext,
                    repository = TapFlowRepository(context),
                )
            }
        },
    )

    val profileState by viewModel.profileState.collectAsStateWithLifecycle()
    val memoriesState by viewModel.memoriesState.collectAsStateWithLifecycle()
    val lessonsState by viewModel.lessonsState.collectAsStateWithLifecycle()
    val messagesState by viewModel.messagesState.collectAsStateWithLifecycle()
    val streamState by viewModel.streamState.collectAsStateWithLifecycle()
    val agentState by viewModel.agentState.collectAsStateWithLifecycle()
    val autoSpeak by viewModel.autoSpeak.collectAsStateWithLifecycle()
    val liveVisionEnabled by viewModel.liveVisionEnabled.collectAsStateWithLifecycle()
    val wakeWordEnabled by viewModel.wakeWordEnabled.collectAsStateWithLifecycle()
    val wakeWordTested by viewModel.wakeWordTested.collectAsStateWithLifecycle()
    val accessibilityConnected by TapFlowAccessibilityBridge.isConnected.collectAsStateWithLifecycle()
    val feedbackBanner by viewModel.feedbackBanner.collectAsStateWithLifecycle()
    val isLearning by viewModel.isLearning.collectAsStateWithLifecycle()

    val snackbarHostState = remember { SnackbarHostState() }
    LaunchedEffect(feedbackBanner) {
        val message = feedbackBanner
        if (!message.isNullOrBlank()) {
            snackbarHostState.showSnackbar(message)
            viewModel.clearFeedbackBanner()
        }
    }

    var currentTab by remember {
        mutableStateOf(
            runCatching { TapFlowTab.valueOf(TapFlowPrefs.getActiveTab(context)) }
                .getOrDefault(TapFlowTab.AGENT)
        )
    }
    LaunchedEffect(currentTab) {
        TapFlowPrefs.setActiveTab(context, currentTab.name)
    }
    LaunchedEffect(voiceTriggerNonce) {
        if (voiceTriggerNonce > 0) {
            currentTab = TapFlowTab.AGENT
            viewModel.toggleVoiceCommand()
        }
    }
    LaunchedEffect(pendingWakeCommand) {
        val cmd = pendingWakeCommand?.second
        if (!cmd.isNullOrBlank()) {
            currentTab = TapFlowTab.AGENT
            viewModel.runScreenCommand(cmd)
        }
    }
    var brainSubTab by remember { mutableStateOf(BrainSubTab.MEMORIES) }
    var showSettingsSheet by remember { mutableStateOf(false) }
    var showWakeTestDialog by remember { mutableStateOf(false) }
    var showContextSheet by remember { mutableStateOf(false) }
    var showMemorySheet by remember { mutableStateOf(false) }
    var editingMemory by remember { mutableStateOf<MemoryItem?>(null) }
    var showLessonSheet by remember { mutableStateOf(false) }
    var editingLesson by remember { mutableStateOf<MistakeLesson?>(null) }
    var flaggingMessage by remember { mutableStateOf<ChatMessage?>(null) }
    var flaggedStepMistakeText by remember { mutableStateOf<String?>(null) }

    // Return to primary Control tab on back press from secondary tabs
    BackHandler(enabled = currentTab != TapFlowTab.AGENT) {
        currentTab = TapFlowTab.AGENT
    }

    val memories = (memoriesState as? DataUiState.Success)?.data.orEmpty()
    val lessons = (lessonsState as? DataUiState.Success)?.data.orEmpty()
    val profile = (profileState as? DataUiState.Success)?.data
    val activeMemoriesCount = memories.count { it.active }
    val activeLessonsCount = lessons.count { it.active }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useNavRail = maxWidth >= 600.dp

        Row(modifier = Modifier.fillMaxSize()) {
            if (useNavRail) {
                NavigationRail(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier.fillMaxHeight(),
                ) {
                    Spacer(modifier = Modifier.size(16.dp))
                    TapFlowTab.entries.forEach { tab ->
                        val selected = currentTab == tab
                        NavigationRailItem(
                            selected = selected,
                            onClick = { currentTab = tab },
                            icon = {
                                Icon(
                                    imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                    contentDescription = stringResource(tab.labelRes),
                                )
                            },
                            label = { Text(stringResource(tab.labelRes)) },
                            modifier = Modifier.testTag(tab.testTag),
                        )
                    }
                }
            }

            Scaffold(
                modifier = Modifier.weight(1f),
                containerColor = MaterialTheme.colorScheme.background,
                snackbarHost = { SnackbarHost(snackbarHostState) },
                topBar = {
                    TopAppBar(
                        colors = TopAppBarDefaults.topAppBarColors(
                            containerColor = MaterialTheme.colorScheme.background,
                        ),
                        title = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Surface(
                                    color = MaterialTheme.colorScheme.primaryContainer,
                                    shape = CircleShape,
                                    modifier = Modifier.size(30.dp),
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(
                                            imageVector = when (currentTab) {
                                                TapFlowTab.AGENT -> Icons.Rounded.TouchApp
                                                TapFlowTab.CHAT -> Icons.Rounded.Forum
                                                TapFlowTab.BRAIN -> Icons.Rounded.Psychology
                                            },
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(17.dp),
                                        )
                                    }
                                }
                                Spacer(modifier = Modifier.size(10.dp))
                                Text(
                                    text = when (currentTab) {
                                        TapFlowTab.AGENT -> stringResource(R.string.app_name)
                                        TapFlowTab.CHAT -> stringResource(R.string.nav_chat)
                                        TapFlowTab.BRAIN -> if (brainSubTab == BrainSubTab.MEMORIES) {
                                            stringResource(R.string.memories_title)
                                        } else {
                                            stringResource(R.string.lessons_title)
                                        }
                                    },
                                    style = MaterialTheme.typography.titleLarge,
                                )
                            }
                        },
                        actions = {
                            IconButton(
                                onClick = { showSettingsSheet = true },
                                modifier = Modifier.testTag("open_settings_button"),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Tune,
                                    contentDescription = stringResource(R.string.settings_title),
                                )
                            }
                        },
                    )
                },
                floatingActionButton = {
                    if (currentTab == TapFlowTab.BRAIN) {
                        if (brainSubTab == BrainSubTab.MEMORIES) {
                            FloatingActionButton(
                                onClick = {
                                    editingMemory = null
                                    showMemorySheet = true
                                },
                                containerColor = MaterialTheme.colorScheme.primary,
                                contentColor = MaterialTheme.colorScheme.onPrimary,
                                modifier = Modifier.testTag("add_memory_fab"),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Add,
                                    contentDescription = stringResource(R.string.action_add_memory),
                                )
                            }
                        } else {
                            FloatingActionButton(
                                onClick = {
                                    editingLesson = null
                                    flaggingMessage = null
                                    flaggedStepMistakeText = null
                                    showLessonSheet = true
                                },
                                containerColor = MaterialTheme.colorScheme.tertiary,
                                contentColor = MaterialTheme.colorScheme.onTertiary,
                                modifier = Modifier.testTag("add_lesson_fab"),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Add,
                                    contentDescription = stringResource(R.string.action_log_mistake),
                                )
                            }
                        }
                    }
                },
                bottomBar = {
                    if (!useNavRail) {
                        NavigationBar(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                            modifier = Modifier.windowInsetsPadding(WindowInsets.navigationBars),
                        ) {
                            TapFlowTab.entries.forEach { tab ->
                                val selected = currentTab == tab
                                NavigationBarItem(
                                    selected = selected,
                                    onClick = { currentTab = tab },
                                    icon = {
                                        Icon(
                                            imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                            contentDescription = stringResource(tab.labelRes),
                                        )
                                    },
                                    label = { Text(stringResource(tab.labelRes)) },
                                    modifier = Modifier.testTag(tab.testTag),
                                )
                            }
                        }
                    }
                },
            ) { innerPadding ->
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                        .consumeWindowInsets(innerPadding),
                    contentAlignment = Alignment.TopCenter,
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .widthIn(max = 720.dp),
                    ) {
                        when (currentTab) {
                            TapFlowTab.AGENT -> {
                                AgentScreen(
                                    agentState = agentState,
                                    autoSpeak = autoSpeak,
                                    liveVisionEnabled = liveVisionEnabled,
                                    wakeWordEnabled = wakeWordEnabled,
                                    wakeWordTested = wakeWordTested,
                                    accessibilityConnected = accessibilityConnected,
                                    activeMemoriesCount = activeMemoriesCount,
                                    activeLessonsCount = activeLessonsCount,
                                    onRunCommand = viewModel::runScreenCommand,
                                    onToggleVoice = viewModel::toggleVoiceCommand,
                                    onStopAgent = viewModel::stopActiveAgent,
                                    onToggleAutoSpeak = viewModel::setAutoSpeak,
                                    onToggleLiveVision = viewModel::setLiveVisionEnabled,
                                    onToggleWakeWord = viewModel::setWakeWordEnabled,
                                    onOpenWakeWordTest = { showWakeTestDialog = true },
                                    onOpenContextSheet = { showContextSheet = true },
                                    onFlagStepMistake = { step ->
                                        editingLesson = null
                                        flaggingMessage = null
                                        flaggedStepMistakeText =
                                            "Screen step ${step.stepNumber} (${step.actionType.label}): ${step.targetSummary} — Result: ${step.detail}"
                                        showLessonSheet = true
                                    },
                                )
                            }

                            TapFlowTab.CHAT -> {
                                ChatScreen(
                                    messagesState = messagesState,
                                    streamState = streamState,
                                    activeMemoriesCount = activeMemoriesCount,
                                    activeLessonsCount = activeLessonsCount,
                                    isLearning = isLearning,
                                    onSendMessage = viewModel::sendMessage,
                                    onRetryLast = viewModel::retryLastMessage,
                                    onDismissError = viewModel::dismissStreamError,
                                    onOpenContextSheet = { showContextSheet = true },
                                    onPinMessage = { msg -> viewModel.pinUserMessageAsMemory(msg) },
                                    onFlagMistake = { msg ->
                                        editingLesson = null
                                        flaggedStepMistakeText = null
                                        flaggingMessage = msg
                                        showLessonSheet = true
                                    },
                                    onSpeakReply = viewModel::speakText,
                                )
                            }

                            TapFlowTab.BRAIN -> {
                                BrainScreen(
                                    selectedSubTab = brainSubTab,
                                    onSelectSubTab = { brainSubTab = it },
                                    memoriesState = memoriesState,
                                    lessonsState = lessonsState,
                                    onAddMemory = {
                                        editingMemory = null
                                        showMemorySheet = true
                                    },
                                    onEditMemory = { item ->
                                        editingMemory = item
                                        showMemorySheet = true
                                    },
                                    onToggleMemory = viewModel::toggleMemoryActive,
                                    onDeleteMemory = viewModel::deleteMemory,
                                    onAddLesson = {
                                        editingLesson = null
                                        flaggingMessage = null
                                        flaggedStepMistakeText = null
                                        showLessonSheet = true
                                    },
                                    onEditLesson = { lesson ->
                                        editingLesson = lesson
                                        flaggingMessage = null
                                        flaggedStepMistakeText = null
                                        showLessonSheet = true
                                    },
                                    onToggleLesson = viewModel::toggleLessonActive,
                                    onDeleteLesson = viewModel::deleteLesson,
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showMemorySheet) {
        AddEditMemorySheet(
            existing = editingMemory,
            onDismiss = {
                showMemorySheet = false
                editingMemory = null
            },
            onSave = { content, category, active ->
                viewModel.saveMemory(
                    existingId = editingMemory?.id,
                    content = content,
                    category = category,
                    active = active,
                )
                showMemorySheet = false
                editingMemory = null
            },
        )
    }

    if (showLessonSheet) {
        AddEditLessonSheet(
            existing = editingLesson,
            flaggedReplyPreview = flaggingMessage?.content,
            initialMistakeText = flaggedStepMistakeText,
            onDismiss = {
                showLessonSheet = false
                editingLesson = null
                flaggingMessage = null
                flaggedStepMistakeText = null
            },
            onSave = { mistake, correction, category, severity, active, regenerate ->
                viewModel.saveLesson(
                    existingId = editingLesson?.id,
                    mistake = mistake,
                    correction = correction,
                    category = category,
                    severity = severity,
                    active = active,
                    flaggedMessageId = flaggingMessage?.id,
                    regenerateReply = regenerate,
                )
                showLessonSheet = false
                editingLesson = null
                flaggingMessage = null
                flaggedStepMistakeText = null
            },
        )
    }

    if (showContextSheet) {
        ActiveContextSheet(
            memories = memories,
            lessons = lessons,
            systemPromptPreview = viewModel.previewSystemPrompt(),
            onDismiss = { showContextSheet = false },
        )
    }

    if (showWakeTestDialog) {
        WakeWordTestDialog(
            onStartTest = viewModel::startWakeWordTest,
            onStopTest = viewModel::stopWakeWordTest,
            onConfirmedEnable = viewModel::completeWakeWordTest,
            onDismiss = {
                viewModel.stopWakeWordTest()
                showWakeTestDialog = false
            },
        )
    }

    if (showSettingsSheet) {
        SettingsSheet(
            displayName = displayName,
            email = email,
            profile = profile,
            memoriesCount = memories.size,
            lessonsCount = lessons.size,
            autoSpeak = autoSpeak,
            systemPromptPreview = viewModel.previewSystemPrompt(),
            onToggleAutoSpeak = viewModel::setAutoSpeak,
            onToggleAutoMemories = { enabled ->
                viewModel.updateLearningPreferences(
                    autoCaptureMemories = enabled,
                    autoLearnMistakes = profile?.autoLearnMistakes ?: TapFlowPrefs.isAutoLearnMistakes(context),
                )
            },
            onToggleAutoMistakes = { enabled ->
                viewModel.updateLearningPreferences(
                    autoCaptureMemories = profile?.autoCaptureMemories ?: TapFlowPrefs.isAutoCaptureMemories(context),
                    autoLearnMistakes = enabled,
                )
            },
            onSilenceConfirmChanged = viewModel::setSilenceConfirmMs,
            onSpeechRateChanged = viewModel::setSpeechRate,
            onWakeBeepChanged = viewModel::setWakeBeepEnabled,
            onHapticsChanged = viewModel::setHapticsEnabled,
            onOrbEdgeSnapChanged = viewModel::setOrbEdgeSnapEnabled,
            onOrbSizeChanged = viewModel::setOrbSizeDp,
            onAutoRecoverChanged = viewModel::setAutoRecoverEnabled,
            onShowTapIndicatorChanged = viewModel::setShowTapIndicator,
            onResetOrbPosition = viewModel::resetOrbPosition,
            onClearChat = viewModel::clearChatHistory,
            onSignOut = {
                showSettingsSheet = false
                signOut(credentialManager = credentialManager, scope = scope)
            },
            onDismiss = { showSettingsSheet = false },
        )
    }
}
