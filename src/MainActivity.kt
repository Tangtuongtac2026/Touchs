package com.tangtuong.touchs

import android.os.Bundle
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.*
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.nio.ByteBuffer
import java.util.ArrayDeque

data class UserCmd(
    val commandNumber: Int,
    val tickCount: Int,
    val simTime: Float,
    val originX: Float,
    val originY: Float,
    val originZ: Float,
    val yaw: Float,
    val pitch: Float,
    val buttons: Int
)

data class LogLine(val time: String, val msg: String, val color: Color)

enum class Mode { IDLE, FREEZE, GHOST, TELEPORT }

class PacketEngine(
    private val host: String = "127.0.0.1",
    private val port: Int = 27015
) {
    private val socket: DatagramSocket? = runCatching { DatagramSocket() }.getOrNull()
    private val queue = ArrayDeque<UserCmd>()
    private val lock = Any()

    private var commandCounter = 0
    private var tickCounter = 0
    private var simTime = 0f

    var mode: Mode = Mode.IDLE
        @Synchronized set

    var frozenOrigin = floatArrayOf(0f, 0f, 0f)

    fun nextTick(deltaSec: Float, liveOrigin: FloatArray, yaw: Float, pitch: Float): UserCmd {
        tickCounter += 1
        simTime += deltaSec
        commandCounter += 1

        return when (mode) {
            Mode.IDLE -> UserCmd(
                commandCounter, tickCounter, simTime,
                liveOrigin[0], liveOrigin[1], liveOrigin[2],
                yaw, pitch, 0
            )

            Mode.FREEZE -> UserCmd(
                commandCounter, 0, 0f,
                frozenOrigin[0], frozenOrigin[1], frozenOrigin[2],
                yaw, pitch, 0
            )

            Mode.GHOST -> UserCmd(
                commandCounter, tickCounter, simTime,
                frozenOrigin[0], frozenOrigin[1], frozenOrigin[2],
                yaw, pitch, 0
            )

            Mode.TELEPORT -> {
                val b = synchronized(lock) {
                    if (queue.isNotEmpty()) queue.removeFirst() else null
                }
                b ?: UserCmd(
                    commandCounter, tickCounter, simTime,
                    liveOrigin[0], liveOrigin[1], liveOrigin[2],
                    yaw, pitch, 0
                )
            }
        }
    }

    fun armTeleport(target: FloatArray, burstCount: Int = 30) {
        synchronized(lock) {
            queue.clear()
            var baseTick = tickCounter
            var baseSim = simTime
            for (i in 0 until burstCount) {
                baseTick += 1
                baseSim += 0.015f
                queue.add(
                    UserCmd(
                        commandNumber = commandCounter + i + 1,
                        tickCount = baseTick,
                        simTime = baseSim,
                        originX = target[0],
                        originY = target[1],
                        originZ = target[2],
                        yaw = 0f, pitch = 0f, buttons = 0
                    )
                )
            }
            mode = Mode.TELEPORT
        }
    }

    fun send(cmd: UserCmd) {
        val s = socket ?: return
        val buf = ByteBuffer.allocate(64)
        buf.putInt(cmd.commandNumber)
        buf.putInt(cmd.tickCount)
        buf.putFloat(cmd.simTime)
        buf.putFloat(cmd.originX)
        buf.putFloat(cmd.originY)
        buf.putFloat(cmd.originZ)
        buf.putFloat(cmd.yaw)
        buf.putFloat(cmd.pitch)
        buf.putInt(cmd.buttons)
        val data = buf.array()
        val packet = DatagramPacket(data, data.size, InetAddress.getByName(host), port)
        runCatching { s.send(packet) }
    }

    fun close() {
        socket?.close()
    }
}

class EngineLoop(private val engine: PacketEngine) {
    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private var pos = floatArrayOf(0f, 0f, 0f)
    private val vel = floatArrayOf(0.8f, 0.3f, 0f)

    fun start() {
        scope.launch {
            var last = SystemClock.uptimeMillis()
            while (isActive) {
                val now = SystemClock.uptimeMillis()
                val dt = (now - last) / 1000f
                last = now

                pos[0] += vel[0] * dt
                pos[1] += vel[1] * dt
                if (pos[0] > 50f || pos[0] < -50f) vel[0] = -vel[0]
                if (pos[1] > 50f || pos[1] < -50f) vel[1] = -vel[1]

                val cmd = engine.nextTick(dt, pos, 0f, 0f)
                if (engine.mode != Mode.FREEZE) engine.send(cmd)
                delay(16L)
            }
        }
    }

    fun stop() = scope.cancel()
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { App() }
    }
}

@Composable
fun App() {
    val engine = remember { PacketEngine("127.0.0.1", 27015) }
    val logs = remember { mutableStateListOf<LogLine>() }
    val loop = remember { EngineLoop(engine) }

    var currentMode by remember { mutableStateOf(Mode.IDLE) }
    var running by remember { mutableStateOf(false) }

    LaunchedEffect(running) {
        if (running) loop.start() else loop.stop()
    }

    LaunchedEffect(Unit) {
        while (isActive) {
            val m = engine.mode
            val msg = when (m) {
                Mode.IDLE -> "IDLE"
                Mode.FREEZE -> "FREEZE: server không nhận gói, tick=0"
                Mode.GHOST -> "GHOST: origin đóng băng, di chuyển cục bộ"
                Mode.TELEPORT -> "TELEPORT: xả dồn 30 usercmd"
            }
            logs.add(0, LogLine(time(), msg, when (m) {
                Mode.IDLE -> Color(0xFF888888)
                Mode.FREEZE -> Color(0xFF40A0FF)
                Mode.GHOST -> Color(0xFF9B59B6)
                Mode.TELEPORT -> Color(0xFFE74C3C)
            }))
            if (logs.size > 40) logs.removeAt(logs.lastIndex)
            delay(300L)
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            loop.stop()
            engine.close()
        }
    }

    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Color(0xFF40A0FF),
            background = Color(0xFF121212),
            surface = Color(0xFF1E1E1E)
        )
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .background(Color(0xFF121212))
                .verticalScroll(rememberScrollState())
                .padding(20.dp)
        ) {
            Text("Touchs v4.2", color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.Bold)
            Text(
                "Freeze / Ghost / Teleport — packet desync lab",
                color = Color(0xFFAAAAAA),
                fontSize = 13.sp,
                modifier = Modifier.padding(bottom = 20.dp)
            )

            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                ModeChip("Freeze", Mode.FREEZE, currentMode) {
                    currentMode = it
                    engine.mode = it
                    engine.frozenOrigin = floatArrayOf(0f, 0f, 0f)
                }
                ModeChip("Ghost", Mode.GHOST, currentMode) {
                    currentMode = it
                    engine.mode = it
                    engine.frozenOrigin = floatArrayOf(0f, 0f, 0f)
                }
                ModeChip("Teleport", Mode.TELEPORT, currentMode) {
                    currentMode = it
                    engine.armTeleport(floatArrayOf(25f, 25f, 0f), 30)
                }
            }

            Spacer(Modifier.height(16.dp))

            Button(
                onClick = {
                    if (!running) {
                        running = true
                    } else {
                        running = false
                        engine.mode = Mode.IDLE
                        currentMode = Mode.IDLE
                    }
                },
                modifier = Modifier.fillMaxWidth().height(56.dp),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (running) Color(0xFFE74C3C) else Color(0xFF27AE60)
                )
            ) {
                Text(
                    if (running) "STOP ENGINE" else "START ENGINE",
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold
                )
            }

            Spacer(Modifier.height(20.dp))
            Text("LIVE LOG", color = Color(0xFF888888), fontSize = 12.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(8.dp))

            Column(
                Modifier
                    .fillMaxWidth()
                    .background(Color(0xFF0A0A0A), RoundedCornerShape(10.dp))
                    .padding(12.dp)
            ) {
                if (logs.isEmpty()) {
                    Text("—", color = Color(0xFF444444), fontFamily = FontFamily.Monospace)
                } else {
                    logs.forEach { line ->
                        Row(Modifier.padding(vertical = 2.dp)) {
                            Text(
                                "${line.time}  ",
                                color = Color(0xFF555555),
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace
                            )
                            Text(
                                line.msg,
                                color = line.color,
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun RowScope.ModeChip(
    label: String,
    mode: Mode,
    current: Mode,
    onSelect: (Mode) -> Unit
) {
    val active = current == mode
    val color = when (mode) {
        Mode.FREEZE -> Color(0xFF40A0FF)
        Mode.GHOST -> Color(0xFF9B59B6)
        Mode.TELEPORT -> Color(0xFFE74C3C)
        Mode.IDLE -> Color(0xFF888888)
    }

    Surface(
        modifier = Modifier.weight(1f).height(64.dp).clickable { onSelect(mode) },
        shape = RoundedCornerShape(12.dp),
        color = if (active) color.copy(alpha = 0.25f) else Color(0xFF1E1E1E),
        border = if (active) BorderStroke(2.dp, color) else BorderStroke(1.dp, Color(0xFF333333))
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(
                label,
                color = if (active) color else Color(0xFFCCCCCC),
                fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
                fontSize = 14.sp
            )
        }
    }
}

private fun time(): String {
    val now = java.util.Calendar.getInstance()
    return "%02d:%02d:%02d".format(
        now.get(java.util.Calendar.HOUR_OF_DAY),
        now.get(java.util.Calendar.MINUTE),
        now.get(java.util.Calendar.SECOND)
    )
}
