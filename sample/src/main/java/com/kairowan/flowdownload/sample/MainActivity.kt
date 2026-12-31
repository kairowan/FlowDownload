package com.kairowan.flowdownload.sample

import android.Manifest
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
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
import com.kairowan.flowdownload.FlowDownloadActions
import com.kairowan.flowdownload.sample.ui.FlowDownloadTheme
import com.kairowan.flowdownload.sample.ui.LabScreen
import com.kairowan.flowdownload.sample.ui.QueueScreen
import com.kairowan.flowdownload.sample.ui.ScenariosScreen

private enum class SampleTab(val title: String) {
    QUEUE("队列"),
    SCENARIOS("场景"),
    LAB("引擎与日志"),
}

class MainActivity : ComponentActivity() {
    private lateinit var controller: SampleController

    private val safCreateLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain"),
    ) { uri ->
        if (uri != null) {
            controller.startSafContentUriDownload(uri)
        }
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        SampleDiagnostics.record(
            source = "PERM",
            message = if (granted) "POST_NOTIFICATIONS granted" else "POST_NOTIFICATIONS denied",
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val app = application as SampleApp
        controller = SampleController(applicationContext, app.demoServer)

        setContent {
            FlowDownloadTheme {
                SampleRootScreen(
                    controller = controller,
                    onPickSafDocument = { safCreateLauncher.launch("flowdownload-saf-demo.txt") },
                    onRequestNotificationPermission = {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        }
                    },
                    onOpenUnknownSourcesSettings = {
                        runCatching {
                            startActivity(FlowDownloadActions.createManageUnknownSourcesIntent(this))
                        }
                    },
                )
            }
        }
    }

    override fun onDestroy() {
        if (::controller.isInitialized) {
            controller.close()
        }
        super.onDestroy()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SampleRootScreen(
    controller: SampleController,
    onPickSafDocument: () -> Unit,
    onRequestNotificationPermission: () -> Unit,
    onOpenUnknownSourcesSettings: () -> Unit,
) {
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    val summary by controller.summary.collectAsState()
    val config by controller.config.collectAsState()
    val bannerMessage by controller.bannerMessage.collectAsState()
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(bannerMessage) {
        val message = bannerMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(message)
        controller.dismissBanner()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = "FlowDownload",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Surface(
                                color = MaterialTheme.colorScheme.primaryContainer,
                                shape = RoundedCornerShape(6.dp),
                            ) {
                                Text(
                                    text = "${config.runtimeMode.name} · ${config.httpStack.name}",
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                            Text(
                                text = "并发 ${config.maxConcurrentDownloads}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        bottomBar = {
            NavigationBar {
                SampleTab.entries.forEachIndexed { index, tab ->
                    val selected = selectedTab == index
                    NavigationBarItem(
                        selected = selected,
                        onClick = { selectedTab = index },
                        icon = {
                            if (tab == SampleTab.QUEUE && summary.activeCount > 0) {
                                BadgedBox(badge = { Badge { Text("${summary.activeCount}") } }) {
                                    TabIcon(tab = tab, tint = iconColor(selected))
                                }
                            } else {
                                TabIcon(tab = tab, tint = iconColor(selected))
                            }
                        },
                        label = { Text(tab.title) },
                    )
                }
            }
        },
    ) { insets ->
        AnimatedContent(
            targetState = selectedTab,
            transitionSpec = {
                val direction = if (targetState > initialState) 1 else -1
                (slideInHorizontally { it / 6 * direction } + fadeIn()) togetherWith
                    (slideOutHorizontally { -it / 6 * direction } + fadeOut())
            },
            label = "tabTransition",
            modifier = Modifier
                .fillMaxSize()
                .padding(insets),
        ) { tabIndex ->
            when (SampleTab.entries[tabIndex]) {
                SampleTab.QUEUE -> QueueScreen(
                    controller = controller,
                    onJumpToScenarios = { selectedTab = SampleTab.SCENARIOS.ordinal },
                )
                SampleTab.SCENARIOS -> ScenariosScreen(
                    controller = controller,
                    onPickSafDocument = onPickSafDocument,
                    onJumpToQueue = { selectedTab = SampleTab.QUEUE.ordinal },
                )
                SampleTab.LAB -> LabScreen(
                    controller = controller,
                    onRequestNotificationPermission = onRequestNotificationPermission,
                    onOpenUnknownSourcesSettings = onOpenUnknownSourcesSettings,
                )
            }
        }
    }
}

@Composable
private fun iconColor(selected: Boolean): Color =
    if (selected) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant

@Composable
private fun TabIcon(tab: SampleTab, tint: Color) {
    Canvas(modifier = Modifier.size(22.dp)) {
        val stroke = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        val w = size.width
        val h = size.height
        when (tab) {
            SampleTab.QUEUE -> {
                val arrow = Path().apply {
                    moveTo(w * 0.5f, h * 0.14f)
                    lineTo(w * 0.5f, h * 0.68f)
                    moveTo(w * 0.28f, h * 0.48f)
                    lineTo(w * 0.5f, h * 0.70f)
                    lineTo(w * 0.72f, h * 0.48f)
                }
                drawPath(arrow, color = tint, style = stroke)
                drawLine(tint, Offset(w * 0.18f, h * 0.86f), Offset(w * 0.82f, h * 0.86f), strokeWidth = stroke.width, cap = StrokeCap.Round)
            }
            SampleTab.SCENARIOS -> {
                val grid = listOf(
                    Offset(w * 0.16f, h * 0.16f) to Offset(w * 0.44f, h * 0.44f),
                    Offset(w * 0.56f, h * 0.16f) to Offset(w * 0.84f, h * 0.44f),
                    Offset(w * 0.16f, h * 0.56f) to Offset(w * 0.44f, h * 0.84f),
                    Offset(w * 0.56f, h * 0.56f) to Offset(w * 0.84f, h * 0.84f),
                )
                grid.forEach { (tl, br) ->
                    drawRoundRect(
                        color = tint,
                        topLeft = tl,
                        size = androidx.compose.ui.geometry.Size(br.x - tl.x, br.y - tl.y),
                        cornerRadius = androidx.compose.ui.geometry.CornerRadius(3.dp.toPx()),
                        style = stroke,
                    )
                }
            }
            SampleTab.LAB -> {
                val wave = Path().apply {
                    moveTo(w * 0.12f, h * 0.56f)
                    lineTo(w * 0.30f, h * 0.56f)
                    lineTo(w * 0.42f, h * 0.24f)
                    lineTo(w * 0.58f, h * 0.78f)
                    lineTo(w * 0.72f, h * 0.46f)
                    lineTo(w * 0.88f, h * 0.46f)
                }
                drawPath(wave, color = tint, style = stroke)
            }
        }
    }
}
