package com.diy.dlmscontroller

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import okhttp3.*
import org.json.JSONObject
import kotlin.math.cos
import kotlin.math.sin

enum class DspModule(val label: String) {
    ROUTING("Routing"), GATE("Gate"), COMP("Comp"), XOVER("Xover"), PEQ("PEQ"), DELAY("Delay")
}

data class ChannelStripState(
    val id: String,
    val name: String,
    val isOutput: Boolean,
    val activeModules: Set<DspModule> = emptySet(),
    val isMuted: Boolean = false,
    val gainDb: Float = 0f,
    val vuLevel: Float = 0.5f
)

data class PeqBand(val index: Int, val freqHz: Float, val gainDb: Float, val q: Float)

data class YsproUiState(
    val selectedTab: String = "CHANNEL",
    val selectedChannelIndex: Int = 4,
    val selectedModule: DspModule = DspModule.PEQ,
    val selectedBandIndex: Int = 0,
    val channels: List<ChannelStripState> = listOf(
        ChannelStripState("in_a", "IN A", false, setOf(DspModule.ROUTING, DspModule.GATE, DspModule.COMP, DspModule.XOVER, DspModule.PEQ), false, -5.0f, 0.75f),
        ChannelStripState("in_b", "IN B", false, setOf(DspModule.COMP), false, -19.0f, 0.70f),
        ChannelStripState("usb_l", "USB L", false, setOf(DspModule.XOVER), true, -27.0f, 0.2f),
        ChannelStripState("usb_r", "USB R", false, setOf(DspModule.COMP), true, -16.0f, 0.2f),
        ChannelStripState("out_3", "MIDHI", true, setOf(DspModule.ROUTING, DspModule.COMP, DspModule.XOVER, DspModule.PEQ), false, 3.0f, 0.85f),
        ChannelStripState("out_4", "LOW", true, setOf(DspModule.ROUTING, DspModule.XOVER), false, 3.0f, 0.80f)
    ),
    val rtaBars: List<Float> = List(31) { (0.2f + (it % 7) * 0.1f).coerceAtMost(0.95f) },
    val peqBands: List<PeqBand> = List(10) { i -> PeqBand(i + 1, 31.5f * (1 shl i), 0f, 1.4f) }
)

class DlmsSocketClient {
    private val client = OkHttpClient()
    private var webSocket: WebSocket? = null
    private val _isConnected = MutableStateFlow(false)
    val isConnected: StateFlow<Boolean> = _isConnected

    fun connect(url: String = "ws://192.168.4.1/ws") {
        val request = Request.Builder().url(url).build()
        webSocket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(ws: WebSocket, response: Response) { _isConnected.value = true }
            override fun onClosed(ws: WebSocket, code: Int, reason: String) { _isConnected.value = false }
            override fun onFailure(ws: WebSocket, t: Throwable, response: Response?) { _isConnected.value = false }
        })
    }

    fun sendParam(path: String, value: Any) {
        val payload = JSONObject().apply {
            put("cmd", "set")
            put("path", path)
            put("value", value)
        }
        webSocket?.send(payload.toString())
    }

    fun disconnect() {
        webSocket?.close(1000, "Closed")
        webSocket = null
    }
}

class MainActivity : ComponentActivity() {
    private val socketClient = DlmsSocketClient()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        socketClient.connect("ws://192.168.4.1/ws")

        setContent {
            var uiState by remember { mutableStateOf(YsproUiState()) }
            val connected by socketClient.isConnected.collectAsState()

            YsproDlmsScreen(
                state = uiState,
                isConnected = connected,
                onReconnect = { socketClient.connect("ws://192.168.4.1/ws") },
                onSelectChannel = { idx -> uiState = uiState.copy(selectedChannelIndex = idx) },
                onSelectModule = { mod -> uiState = uiState.copy(selectedModule = mod) },
                onToggleMute = { idx ->
                    val updated = uiState.channels.mapIndexed { i, ch ->
                        if (i == idx) ch.copy(isMuted = !ch.isMuted) else ch
                    }
                    uiState = uiState.copy(channels = updated)
                    socketClient.sendParam("ch.$idx.mute", updated[idx].isMuted)
                },
                onGainChange = { idx, db ->
                    val updated = uiState.channels.mapIndexed { i, ch ->
                        if (i == idx) ch.copy(gainDb = db) else ch
                    }
                    uiState = uiState.copy(channels = updated)
                    socketClient.sendParam("ch.$idx.gain", db)
                },
                onSelectBand = { bandIdx -> uiState = uiState.copy(selectedBandIndex = bandIdx) },
                onUpdateBand = { freq, q ->
                    val bIdx = uiState.selectedBandIndex
                    val updatedBands = uiState.peqBands.mapIndexed { i, b ->
                        if (i == bIdx) b.copy(freqHz = freq, q = q) else b
                    }
                    uiState = uiState.copy(peqBands = updatedBands)
                    socketClient.sendParam("peq.${uiState.selectedChannelIndex}.$bIdx", "$freq,$q")
                }
            )
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        socketClient.disconnect()
    }
}

@Composable
fun YsproDlmsScreen(
    state: YsproUiState,
    isConnected: Boolean,
    onReconnect: () -> Unit,
    onSelectChannel: (Int) -> Unit,
    onSelectModule: (DspModule) -> Unit,
    onToggleMute: (Int) -> Unit,
    onGainChange: (Int, Float) -> Unit,
    onSelectBand: (Int) -> Unit,
    onUpdateBand: (Float, Float) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0B0E13))
            .padding(8.dp)
    ) {
        TopNavBar(selectedTab = state.selectedTab, isConnected = isConnected, onReconnect = onReconnect)
        Spacer(Modifier.height(6.dp))
        Row(
            modifier = Modifier.fillMaxSize(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.weight(1.18f).fillMaxHeight(),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                state.channels.forEachIndexed { idx, ch ->
                    ChannelStripColumn(
                        channel = ch,
                        isSelected = idx == state.selectedChannelIndex,
                        onSelectChannel = { onSelectChannel(idx) },
                        onModuleClick = { mod ->
                            onSelectChannel(idx)
                            onSelectModule(mod)
                        },
                        onToggleMute = { onToggleMute(idx) },
                        onGainChange = { db -> onGainChange(idx, db) },
                        modifier = Modifier.weight(1f).fillMaxHeight()
                    )
                }
            }
            RightDspEditorPanel(
                state = state,
                onSelectModule = onSelectModule,
                onSelectBand = onSelectBand,
                onUpdateBand = onUpdateBand,
                modifier = Modifier.weight(1f).fillMaxHeight()
            )
        }
    }
}

@Composable
private fun TopNavBar(selectedTab: String, isConnected: Boolean, onReconnect: () -> Unit) {
    val tabs = listOf("CHANNEL", "RTA", "PRESET", "PENGATURAN", "INFO")
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(34.dp)
            .background(Color(0xFF131820), RoundedCornerShape(6.dp))
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Box(Modifier.size(8.dp).background(if (isConnected) Color(0xFF22C55E) else Color(0xFFEF4444), CircleShape))
            Text("DLMS", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp)
            Box(
                modifier = Modifier
                    .background(Color(0xFF0284C7), RoundedCornerShape(4.dp))
                    .padding(horizontal = 6.dp, vertical = 2.dp)
            ) {
                Text("2IN 4OUT", color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold)
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            tabs.forEach { tab ->
                Text(
                    text = tab,
                    color = if (tab == selectedTab) Color.White else Color(0xFF9CA3AF),
                    fontWeight = if (tab == selectedTab) FontWeight.Bold else FontWeight.Normal,
                    fontSize = 11.sp
                )
            }
        }
        Text(
            text = if (isConnected) "WIFI: OK" else "CONNECT",
            color = if (isConnected) Color(0xFF22C55E) else Color(0xFF38BDF8),
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.clickable(onClick = onReconnect)
        )
    }
}

@Composable
private fun ChannelStripColumn(
    channel: ChannelStripState,
    isSelected: Boolean,
    onSelectChannel: () -> Unit,
    onModuleClick: (DspModule) -> Unit,
    onToggleMute: () -> Unit,
    onGainChange: (Float) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .background(Color(0xFF12161F), RoundedCornerShape(6.dp))
            .border(
                width = if (isSelected) 1.5.dp else 1.dp,
                color = if (isSelected) Color(0xFF38BDF8) else Color(0xFF232A36),
                shape = RoundedCornerShape(6.dp)
            )
            .padding(4.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier.fillMaxWidth().clickable(onClick = onSelectChannel).padding(vertical = 3.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = channel.name,
                color = if (channel.isOutput) Color(0xFF38BDF8) else Color(0xFFFACC15),
                fontWeight = FontWeight.Bold,
                fontSize = 11.sp
            )
        }
        DspModule.entries.forEach { module ->
            val active = module in channel.activeModules
            val badgeColor = when {
                !active -> Color(0xFF1E2430)
                module == DspModule.ROUTING -> Color(0xFF7E22CE)
                module == DspModule.GATE -> Color(0xFF1D4ED8)
                module == DspModule.COMP -> Color(0xFFEA580C)
                module == DspModule.XOVER -> Color(0xFFD97706)
                module == DspModule.PEQ -> Color(0xFFDC2626)
                else -> Color(0xFF0D9488)
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 1.5.dp)
                    .height(17.dp)
                    .background(badgeColor, RoundedCornerShape(3.dp))
                    .clickable { onModuleClick(module) },
                contentAlignment = Alignment.Center
            ) {
                Text(module.label, color = if (active) Color.White else Color(0xFF6B7280), fontSize = 9.sp, fontWeight = FontWeight.SemiBold)
            }
        }
        Spacer(Modifier.height(4.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(22.dp)
                .background(if (channel.isMuted) Color(0xFFDC2626) else Color(0xFF1F2937), RoundedCornerShape(4.dp))
                .clickable(onClick = onToggleMute),
            contentAlignment = Alignment.Center
        ) {
            Text("MUTE", color = Color.White, fontSize = 9.sp, fontWeight = FontWeight.Bold)
        }
        Text(
            text = "${if (channel.gainDb >= 0) "+" else ""}${"%.1f".format(channel.gainDb)} dB",
            color = Color(0xFFE5E7EB),
            fontSize = 9.sp,
            modifier = Modifier.padding(vertical = 3.dp)
        )
        Row(
            modifier = Modifier.fillMaxWidth().weight(1f).padding(horizontal = 4.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.SpaceEvenly
        ) {
            VerticalFader(valueDb = channel.gainDb, onValueChange = onGainChange, modifier = Modifier.width(24.dp).fillMaxHeight())
            LedVuMeter(level = if (channel.isMuted) 0f else channel.vuLevel, modifier = Modifier.width(8.dp).fillMaxHeight())
        }
    }
}

@Composable
private fun VerticalFader(valueDb: Float, onValueChange: (Float) -> Unit, modifier: Modifier = Modifier) {
    val minDb = -60f
    val maxDb = 12f
    val norm = ((valueDb - minDb) / (maxDb - minDb)).coerceIn(0f, 1f)
    Canvas(
        modifier = modifier.pointerInput(Unit) {
            detectDragGestures { change, _ ->
                change.consume()
                val ratio = 1f - (change.position.y / size.height).coerceIn(0f, 1f)
                onValueChange(minDb + ratio * (maxDb - minDb))
            }
        }
    ) {
        val centerX = size.width / 2f
        drawLine(Color(0xFF090C10), Offset(centerX, 8f), Offset(centerX, size.height - 8f), strokeWidth = 4.dp.toPx())
        val knobH = 18.dp.toPx()
        val knobY = (1f - norm) * (size.height - knobH)
        drawRoundRect(Color(0xFFE5E7EB), Offset(2f, knobY), Size(size.width - 4f, knobH), CornerRadius(3.dp.toPx()))
        drawLine(Color(0xFF111827), Offset(4f, knobY + knobH / 2f), Offset(size.width - 4f, knobY + knobH / 2f), strokeWidth = 2.dp.toPx())
    }
}

@Composable
private fun LedVuMeter(level: Float, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val segments = 14
        val gap = 2.dp.toPx()
        val segH = (size.height - gap * (segments - 1)) / segments
        val litCount = (level * segments).toInt()
        for (i in 0 until segments) {
            val fromBottom = segments - 1 - i
            val isLit = fromBottom < litCount
            val color = when {
                !isLit -> Color(0xFF1F2937)
                fromBottom >= 12 -> Color(0xFFEF4444)
                fromBottom >= 9 -> Color(0xFFFACC15)
                else -> Color(0xFF22C55E)
            }
            drawRect(color, Offset(0f, i * (segH + gap)), Size(size.width, segH))
        }
    }
}

@Composable
private fun RightDspEditorPanel(
    state: YsproUiState,
    onSelectModule: (DspModule) -> Unit,
    onSelectBand: (Int) -> Unit,
    onUpdateBand: (Float, Float) -> Unit,
    modifier: Modifier = Modifier
) {
    val activeChannel = state.channels.getOrNull(state.selectedChannelIndex)
    val activeBand = state.peqBands.getOrElse(state.selectedBandIndex) { state.peqBands.first() }
    Column(
        modifier = modifier
            .background(Color(0xFF12161F), RoundedCornerShape(6.dp))
            .border(1.dp, Color(0xFF232A36), RoundedCornerShape(6.dp))
            .padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier.background(Color(0xFF22C55E), RoundedCornerShape(12.dp)).padding(horizontal = 10.dp, vertical = 3.dp)
            ) {
                Text(activeChannel?.name ?: "OUT 3", color = Color.Black, fontWeight = FontWeight.Bold, fontSize = 11.sp)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                DspModule.entries.forEach { mod ->
                    val selected = mod == state.selectedModule
                    Box(
                        modifier = Modifier
                            .background(if (selected) Color(0xFF0284C7) else Color(0xFF1F2937), RoundedCornerShape(4.dp))
                            .clickable { onSelectModule(mod) }
                            .padding(horizontal = 6.dp, vertical = 3.dp)
                    ) {
                        Text(mod.label, color = Color.White, fontSize = 9.sp)
                    }
                }
            }
        }
        Text("PEQ 10 BAND + RTA 31-BAND ISO", color = Color(0xFF9CA3AF), fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
        RtaAndPeqCanvas(
            rtaBars = state.rtaBars,
            bands = state.peqBands,
            modifier = Modifier.fillMaxWidth().weight(1f).background(Color(0xFF090D12), RoundedCornerShape(6.dp)).padding(6.dp)
        )
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            state.peqBands.forEachIndexed { idx, band ->
                val selected = idx == state.selectedBandIndex
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .background(if (selected) Color(0xFFE5E7EB) else Color(0xFF1F2937), RoundedCornerShape(4.dp))
                        .clickable { onSelectBand(idx) }
                        .padding(vertical = 4.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text("${band.index}", color = if (selected) Color.Black else Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth().height(82.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically
        ) {
            RotaryKnobControl(
                label = "FREKUENSI",
                valueText = "${activeBand.freqHz.toInt()} Hz",
                normalized = ((activeBand.freqHz - 20f) / 19980f).coerceIn(0f, 1f),
                onChange = { norm -> onUpdateBand(20f + norm * 19980f, activeBand.q) }
            )
            RotaryKnobControl(
                label = "Q FACTOR",
                valueText = "%.2f".format(activeBand.q),
                normalized = ((activeBand.q - 0.3f) / 14.7f).coerceIn(0f, 1f),
                onChange = { norm -> onUpdateBand(activeBand.freqHz, 0.3f + norm * 14.7f) }
            )
        }
    }
}

@Composable
private fun RtaAndPeqCanvas(rtaBars: List<Float>, bands: List<PeqBand>, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val midY = h / 2f
        drawLine(Color(0xFF263040), Offset(0f, midY), Offset(w, midY), strokeWidth = 1f)
        if (rtaBars.isNotEmpty()) {
            val slotW = w / rtaBars.size
            val barW = slotW * 0.65f
            rtaBars.forEachIndexed { idx, level ->
                val barH = level.coerceIn(0f, 1f) * h
                drawRect(Color(0xFF22C55E).copy(alpha = 0.75f), Offset(idx * slotW, h - barH), Size(barW, barH))
            }
        }
        if (bands.size > 1) {
            val path = Path()
            val stepX = w / (bands.size - 1)
            bands.forEachIndexed { idx, band ->
                val x = idx * stepX
                val y = midY - (band.gainDb.coerceIn(-15f, 15f) / 15f) * (h * 0.42f)
                if (idx == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            drawPath(path, Color(0xFF38BDF8), style = Stroke(width = 2.5.dp.toPx()))
        }
    }
}

@Composable
private fun RotaryKnobControl(label: String, valueText: String, normalized: Float, onChange: (Float) -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(label, color = Color(0xFF9CA3AF), fontSize = 9.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(2.dp))
        Canvas(
            modifier = Modifier.size(46.dp).pointerInput(Unit) {
                detectDragGestures { change, dragAmount ->
                    change.consume()
                    val delta = (-dragAmount.y + dragAmount.x) / 180f
                    onChange((normalized + delta).coerceIn(0f, 1f))
                }
            }
        ) {
            val radius = size.minDimension / 2f
            drawCircle(Color(0xFF1F2937), radius = radius)
            drawCircle(Color(0xFF38BDF8), radius = radius, style = Stroke(width = 2.dp.toPx()))
            val angleRad = Math.toRadians((-225.0 + normalized * 270.0))
            val end = Offset(
                x = center.x + (radius * 0.7f * cos(angleRad)).toFloat(),
                y = center.y + (radius * 0.7f * sin(angleRad)).toFloat()
            )
            drawLine(Color(0xFF38BDF8), center, end, strokeWidth = 3.dp.toPx())
        }
        Text(valueText, color = Color.White, fontSize = 10.sp)
    }
}
