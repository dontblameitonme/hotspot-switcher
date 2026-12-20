package com.local.hotspotswitcher

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.local.hotspotswitcher.hotspot.HotspotAction
import com.local.hotspotswitcher.hotspot.HotspotController
import com.local.hotspotswitcher.hotspot.HotspotSnapshot
import com.local.hotspotswitcher.hotspot.ShizukuStatus
import com.local.hotspotswitcher.shizuku.ShizukuHelper
import kotlinx.coroutines.launch
import rikka.shizuku.Shizuku

private val Md3DarkColors = darkColorScheme(
    primary = Color(0xFFA8C7FA),
    onPrimary = Color(0xFF062E6F),
    primaryContainer = Color(0xFF0842A0),
    onPrimaryContainer = Color(0xFFD3E3FD),
    secondary = Color(0xFF7FD9B8),
    onSecondary = Color(0xFF003828),
    secondaryContainer = Color(0xFF0F513B),
    onSecondaryContainer = Color(0xFFC4F5DF),
    tertiary = Color(0xFFC2C7CE),
    error = Color(0xFFF2B8B5),
    onError = Color(0xFF601410),
    errorContainer = Color(0xFF8C1D18),
    onErrorContainer = Color(0xFFF9DEDC),
    background = Color(0xFF111318),
    onBackground = Color(0xFFE2E2E9),
    surface = Color(0xFF111318),
    onSurface = Color(0xFFE2E2E9),
    surfaceVariant = Color(0xFF44474F),
    onSurfaceVariant = Color(0xFFC4C6D0),
    surfaceContainerLowest = Color(0xFF0C0E13),
    surfaceContainerLow = Color(0xFF191C20),
    surfaceContainer = Color(0xFF1D2024),
    surfaceContainerHigh = Color(0xFF282A2F),
    surfaceContainerHighest = Color(0xFF33353A),
    outline = Color(0xFF8E9099),
    outlineVariant = Color(0xFF44474F)
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        setContent {
            MaterialTheme(colorScheme = Md3DarkColors) {
                HotspotScreen()
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HotspotScreen() {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val controller = remember { HotspotController(context.applicationContext) }
    val snackbarHostState = remember { SnackbarHostState() }

    var shizukuStatus by remember { mutableStateOf(ShizukuHelper.getStatus(context)) }
    var snapshot by remember { mutableStateOf<HotspotSnapshot?>(null) }
    var busyAction by remember { mutableStateOf<HotspotAction?>(null) }
    var showDiagSheet by remember { mutableStateOf(false) }
    var isCollectingDiag by remember { mutableStateOf(false) }
    var diagText by remember { mutableStateOf("") }

    fun refreshState() {
        val status = ShizukuHelper.getStatus(context)
        shizukuStatus = status
        if (status == ShizukuStatus.READY) {
            scope.launch {
                runCatching { controller.refreshSnapshot() }
                    .onSuccess { snapshot = it }
            }
        }
    }

    // Auto-refresh whenever returning to the app
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                refreshState()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    DisposableEffect(Unit) {
        val permListener = Shizuku.OnRequestPermissionResultListener { reqCode, grantResult ->
            if (reqCode == ShizukuHelper.REQUEST_CODE_SHIZUKU) {
                if (grantResult == PackageManager.PERMISSION_GRANTED) {
                    refreshState()
                } else {
                    shizukuStatus = ShizukuStatus.NO_PERMISSION
                }
            }
        }
        val binderReceivedListener = Shizuku.OnBinderReceivedListener { refreshState() }
        val binderDeadListener = Shizuku.OnBinderDeadListener {
            shizukuStatus = ShizukuHelper.getStatus(context)
        }
        runCatching {
            Shizuku.addRequestPermissionResultListener(permListener)
            Shizuku.addBinderReceivedListener(binderReceivedListener)
            Shizuku.addBinderDeadListener(binderDeadListener)
        }
        onDispose {
            runCatching {
                Shizuku.removeRequestPermissionResultListener(permListener)
                Shizuku.removeBinderReceivedListener(binderReceivedListener)
                Shizuku.removeBinderDeadListener(binderDeadListener)
            }
        }
    }

    LaunchedEffect(Unit) {
        refreshState()
    }

    fun trigger(action: HotspotAction) {
        if (busyAction != null) return
        val status = ShizukuHelper.getStatus(context)
        shizukuStatus = status
        if (status == ShizukuStatus.NO_PERMISSION) {
            ShizukuHelper.requestPermission()
            return
        }
        if (status != ShizukuStatus.READY) {
            scope.launch { snackbarHostState.showSnackbar(status.label) }
            return
        }

        scope.launch {
            busyAction = action
            val res = controller.perform(action)
            if (res.snapshot != null) snapshot = res.snapshot
            if (!res.success) {
                snackbarHostState.showSnackbar(res.message)
            }
            busyAction = null
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = "热点切换",
                        fontWeight = FontWeight.Medium
                    )
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    titleContentColor = MaterialTheme.colorScheme.onBackground
                ),
                actions = {
                    if (shizukuStatus == ShizukuStatus.NO_PERMISSION) {
                        TextButton(onClick = { ShizukuHelper.requestPermission() }) {
                            Text("授权 Shizuku")
                        }
                    } else if (shizukuStatus != ShizukuStatus.READY) {
                        TextButton(onClick = { refreshState() }) {
                            Text(
                                text = shizukuStatus.label,
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Spacer(Modifier.height(4.dp))

            // Compact MD3 status strip
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 18.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = snapshot?.apStateLabel ?: "—",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        val meta = if (snapshot != null) {
                            "${snapshot!!.bandLabel} · ${snapshot!!.protocolLabel}"
                        } else {
                            shizukuStatus.label
                        }
                        Text(
                            text = meta,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (!snapshot?.ssid.isNullOrBlank()) {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerHigh
                        ) {
                            Text(
                                text = snapshot!!.ssid!!,
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(8.dp))

            HotspotMd3Button(
                label = "关闭热点",
                iconRes = R.drawable.ic_portable_wifi_off,
                active = snapshot?.matchesAction(HotspotAction.OFF) == true,
                busy = busyAction == HotspotAction.OFF,
                enabled = busyAction == null,
                activeContainer = MaterialTheme.colorScheme.errorContainer,
                activeContent = MaterialTheme.colorScheme.onErrorContainer,
                onClick = { trigger(HotspotAction.OFF) }
            )

            HotspotMd3Button(
                label = "2.4G 非 Wi-Fi 6",
                iconRes = R.drawable.ic_wifi_tethering,
                active = snapshot?.matchesAction(HotspotAction.BAND_2G_NO_WIFI6) == true,
                busy = busyAction == HotspotAction.BAND_2G_NO_WIFI6,
                enabled = busyAction == null,
                activeContainer = MaterialTheme.colorScheme.secondaryContainer,
                activeContent = MaterialTheme.colorScheme.onSecondaryContainer,
                onClick = { trigger(HotspotAction.BAND_2G_NO_WIFI6) }
            )

            HotspotMd3Button(
                label = "5G Wi-Fi 6",
                iconRes = R.drawable.ic_speed,
                active = snapshot?.matchesAction(HotspotAction.BAND_5G_WIFI6) == true,
                busy = busyAction == HotspotAction.BAND_5G_WIFI6,
                enabled = busyAction == null,
                activeContainer = MaterialTheme.colorScheme.primaryContainer,
                activeContent = MaterialTheme.colorScheme.onPrimaryContainer,
                onClick = { trigger(HotspotAction.BAND_5G_WIFI6) }
            )

            Spacer(Modifier.weight(1f))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 12.dp),
                horizontalArrangement = Arrangement.Center
            ) {
                TextButton(
                    onClick = {
                        diagText = controller.getLogs()
                        showDiagSheet = true
                    }
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_bug_report),
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "诊断",
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }

    if (showDiagSheet) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showDiagSheet = false },
            sheetState = sheetState,
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    FilledTonalButton(
                        onClick = {
                            if (shizukuStatus != ShizukuStatus.READY) {
                                Toast.makeText(context, shizukuStatus.label, Toast.LENGTH_SHORT).show()
                                return@FilledTonalButton
                            }
                            scope.launch {
                                isCollectingDiag = true
                                diagText = controller.collectDiagnostics()
                                isCollectingDiag = false
                            }
                        },
                        enabled = !isCollectingDiag,
                        modifier = Modifier.weight(1f)
                    ) {
                        if (isCollectingDiag) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp
                            )
                            Spacer(Modifier.width(6.dp))
                        }
                        Text("读取")
                    }
                    OutlinedButton(
                        onClick = {
                            val content = diagText.ifBlank { controller.getLogs() }
                            if (content.isNotBlank()) {
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                cm.setPrimaryClip(ClipData.newPlainText("HotspotDiag", content))
                                Toast.makeText(context, "已复制", Toast.LENGTH_SHORT).show()
                            }
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_content_copy),
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("复制")
                    }
                }

                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerLowest,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(320.dp)
                ) {
                    SelectionContainer {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .verticalScroll(rememberScrollState())
                                .padding(14.dp)
                        ) {
                            Text(
                                text = diagText.ifBlank { "无日志" },
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp,
                                lineHeight = 16.sp
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HotspotMd3Button(
    label: String,
    @DrawableRes iconRes: Int,
    active: Boolean,
    busy: Boolean,
    enabled: Boolean,
    activeContainer: Color,
    activeContent: Color,
    onClick: () -> Unit
) {
    val container = if (active) activeContainer else MaterialTheme.colorScheme.surfaceContainerHigh
    val content = if (active) activeContent else MaterialTheme.colorScheme.onSurface

    FilledTonalButton(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(24.dp),
        colors = ButtonDefaults.filledTonalButtonColors(
            containerColor = container,
            contentColor = content,
            disabledContainerColor = container.copy(alpha = 0.6f),
            disabledContentColor = content.copy(alpha = 0.6f)
        ),
        modifier = Modifier
            .fillMaxWidth()
            .height(76.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (busy) {
                CircularProgressIndicator(
                    modifier = Modifier.size(22.dp),
                    color = content,
                    strokeWidth = 2.4.dp
                )
            } else {
                Icon(
                    painter = painterResource(iconRes),
                    contentDescription = null,
                    modifier = Modifier.size(24.dp)
                )
            }
            Spacer(Modifier.width(16.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.weight(1f)
            )
            if (active && !busy) {
                Icon(
                    painter = painterResource(R.drawable.ic_check_circle),
                    contentDescription = null,
                    modifier = Modifier.size(22.dp)
                )
            }
        }
    }
}
