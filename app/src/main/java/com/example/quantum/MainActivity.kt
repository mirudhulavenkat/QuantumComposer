package com.example.quantum

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.setContent
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.PI
import kotlin.math.roundToInt

// Emulator address. On a real phone use your computer's IP, e.g. http://192.168.1.5:8000
const val SERVER = "http://10.0.2.2:8000"

data class Op(val gate: String, val qubits: List<Int>, val params: List<Double> = emptyList())

val PALETTE = listOf(
    "h", "x", "cx", "ccx", "swap", "i",
    "t", "s", "z", "tdg", "sdg", "p",
    "rz", "measure", "reset", "barrier",
    "sx", "sxdg", "y", "rx", "ry", "u"
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val bars = SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
        setContent { MaterialTheme(colorScheme = lightColorScheme()) { Composer() } }
    }
}

fun gateColor(g: String) = when (g) {
    "h" -> Color(0xFFFA5C5C)
    "x", "cx", "ccx", "swap", "i" -> Color(0xFF0A2E8C)
    "t", "s", "z", "tdg", "sdg", "p", "rz" -> Color(0xFF57AEF7)
    "sx", "sxdg", "y", "rx", "ry", "u" -> Color(0xFF9F1F5C)
    else -> Color(0xFFA8A8A8)
}

fun gateLabel(g: String) = when (g) {
    "x" -> "⊕"
    "swap" -> "✕"
    "sdg" -> "S†"
    "tdg" -> "T†"
    "sx" -> "√X"
    "sxdg" -> "√X†"
    "reset" -> "|0⟩"
    "barrier" -> "┆"
    else -> g.uppercase()
}

/** A new gate dropped on wire q. Multi-qubit gates use the next wires. */
fun newOp(g: String, q: Int, n: Int): Op {
    val size = when (g) { "ccx" -> 3; "cx", "swap" -> 2; else -> 1 }
    val qubits = List(size) { (q + it) % n }
    val params = when (g) {
        "rx", "ry", "rz", "p" -> listOf(PI / 2)
        "u" -> listOf(PI / 2, 0.0, PI)
        else -> emptyList()
    }
    return Op(g, qubits, params)
}

fun qiskitCode(n: Int, ops: List<Op>): String {
    val measured = ops.any { it.gate == "measure" }
    val lines = mutableListOf(
        "from qiskit import QuantumCircuit, transpile",
        "from qiskit_aer import AerSimulator",
        "",
        if (measured) "qc = QuantumCircuit($n, $n)" else "qc = QuantumCircuit($n)"
    )
    for (op in ops) {
        val name = if (op.gate == "i") "id" else op.gate
        val args = when (op.gate) {
            "measure" -> "${op.qubits[0]}, ${op.qubits[0]}"
            else -> (op.params.map { it.toString() } + op.qubits.map { it.toString() }).joinToString(", ")
        }
        lines += "qc.$name($args)"
    }
    if (!measured) lines += "qc.measure_all()"
    lines += listOf(
        "",
        "sim = AerSimulator()",
        "result = sim.run(transpile(qc, sim), shots=1024).result()",
        "print(result.get_counts())"
    )
    return lines.joinToString("\n")
}

/** Sends the circuit to the Qiskit Aer backend and returns state -> probability. */
suspend fun runCircuit(n: Int, ops: List<Op>): List<Pair<String, Float>> = withContext(Dispatchers.IO) {
    val body = JSONObject().put("num_qubits", n).put("shots", 1024)
    body.put("operations", JSONArray(ops.map {
        JSONObject().put("gate", it.gate)
            .put("qubits", JSONArray(it.qubits))
            .put("params", JSONArray(it.params))
    }))
    val conn = URL("$SERVER/run").openConnection() as HttpURLConnection
    try {
        conn.requestMethod = "POST"
        conn.connectTimeout = 5000
        conn.readTimeout = 15000
        conn.doOutput = true
        conn.setRequestProperty("Content-Type", "application/json")
        conn.outputStream.use { it.write(body.toString().toByteArray()) }
        if (conn.responseCode != 200) error(conn.errorStream?.bufferedReader()?.readText() ?: "Server error")
        val probs = JSONObject(conn.inputStream.bufferedReader().readText()).getJSONObject("probabilities")
        probs.keys().asSequence().map { it to probs.getDouble(it).toFloat() }.sortedBy { it.first }.toList()
    } finally {
        conn.disconnect()
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun Composer() {
    var n by remember { mutableIntStateOf(3) }
    val ops = remember { mutableStateListOf<Op>() }
    var dragging by remember { mutableStateOf<String?>(null) }
    var dragPos by remember { mutableStateOf(Offset.Zero) }
    var rootPos by remember { mutableStateOf(Offset.Zero) }
    val wires = remember { mutableMapOf<Int, Rect>() }
    var editing by remember { mutableStateOf<Int?>(null) }
    var result by remember { mutableStateOf<List<Pair<String, Float>>>(emptyList()) }
    var error by remember { mutableStateOf<String?>(null) }
    val clipboard = LocalClipboardManager.current
    val circuit = ops.toList()
    val code = qiskitCode(n, circuit)

    // Re-run shortly after every change
    LaunchedEffect(n, circuit) {
        delay(300)
        try {
            result = runCircuit(n, circuit)
            error = null
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            result = emptyList()
            error = "Could not run: ${e.message}"
        }
    }

    Surface(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().onGloballyPositioned { rootPos = it.positionInRoot() }) {
            Column(Modifier.fillMaxSize().safeDrawingPadding().padding(12.dp)) {
                Text("Operations (drag onto a wire)", fontSize = 18.sp)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    PALETTE.forEach { g ->
                        var coords by remember { mutableStateOf<LayoutCoordinates?>(null) }
                        GateChip(g, Modifier
                            .onGloballyPositioned { coords = it }
                            .pointerInput(g) {
                                detectDragGestures(
                                    onDragStart = { start ->
                                        dragging = g
                                        dragPos = coords!!.positionInRoot() + start
                                    },
                                    onDrag = { change, amount -> change.consume(); dragPos += amount },
                                    onDragCancel = { dragging = null },
                                    onDragEnd = {
                                        wires.entries.firstOrNull { it.key < n && it.value.contains(dragPos) }
                                            ?.let {
                                                val op = newOp(g, it.key, n)
                                                if (op.qubits.distinct().size == op.qubits.size) ops.add(op)
                                            }
                                        dragging = null
                                    }
                                )
                            })
                    }
                }

                Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Circuit", fontSize = 18.sp, modifier = Modifier.weight(1f))
                        TextButton(onClick = {
                            if (n > 1) { n--; ops.removeAll { op -> op.qubits.any { it >= n } } }
                        }) { Text("− qubit") }
                        TextButton(onClick = { if (n < 8) n++ }) { Text("+ qubit") }
                        TextButton(onClick = { ops.clear() }) { Text("Clear") }
                    }

                    val scroll = rememberScrollState()
                    repeat(n) { q ->
                        Row(
                            Modifier.fillMaxWidth().height(48.dp)
                                .onGloballyPositioned { wires[q] = it.boundsInRoot() },
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("q[$q]", Modifier.width(44.dp))
                            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                                HorizontalDivider()
                                Row(Modifier.fillMaxHeight().horizontalScroll(scroll)) {
                                    ops.forEachIndexed { i, op ->
                                        val top = op.qubits.min()
                                        val bottom = op.qubits.max()
                                        val linked = op.gate in listOf("cx", "ccx", "swap")
                                        Box(
                                            Modifier.width(52.dp).fillMaxHeight().drawBehind {
                                                if (linked && q in top..bottom) {
                                                    drawLine(
                                                        gateColor(op.gate),
                                                        Offset(size.width / 2, if (q > top) 0f else size.height / 2),
                                                        Offset(size.width / 2, if (q < bottom) size.height else size.height / 2),
                                                        strokeWidth = 2.dp.toPx()
                                                    )
                                                }
                                            },
                                            contentAlignment = Alignment.Center
                                        ) {
                                            if (q in op.qubits) {
                                                PlacedGate(op, q, Modifier.clickable { editing = i })
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    Spacer(Modifier.height(12.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Qiskit code", fontSize = 18.sp, modifier = Modifier.weight(1f))
                        TextButton(onClick = { clipboard.setText(AnnotatedString(code)) }) { Text("Copy") }
                    }
                    SelectionContainer {
                        Text(
                            code,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 13.sp,
                            modifier = Modifier.fillMaxWidth()
                                .background(Color(0xFFF2F4F8), RoundedCornerShape(8.dp))
                                .padding(10.dp)
                        )
                    }

                    Spacer(Modifier.height(12.dp))
                    Text("Probabilities", fontSize = 18.sp)
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    BarChart(result)
                }
            }
            dragging?.let { g ->
                GateChip(g, Modifier.offset {
                    val p = dragPos - rootPos
                    IntOffset(p.x.roundToInt() - 20.dp.roundToPx(), p.y.roundToInt() - 20.dp.roundToPx())
                })
            }
        }
    }

    editing?.let { i ->
        val op = ops.getOrNull(i) ?: return@let
        var qubits by remember(i) { mutableStateOf(op.qubits.joinToString(",")) }
        var params by remember(i) { mutableStateOf(op.params.joinToString(",")) }
        val q = qubits.split(",").mapNotNull { it.trim().toIntOrNull() }
        val p = params.split(",").mapNotNull { it.trim().toDoubleOrNull() }
        val valid = q.size == op.qubits.size && q.distinct().size == q.size &&
            q.all { it in 0 until n } && p.size == op.params.size
        AlertDialog(
            onDismissRequest = { editing = null },
            title = { Text("Edit ${op.gate}") },
            text = {
                Column {
                    OutlinedTextField(qubits, { qubits = it }, label = { Text("Qubits (target last)") })
                    if (op.params.isNotEmpty())
                        OutlinedTextField(params, { params = it }, label = { Text("Angles in radians") })
                }
            },
            confirmButton = {
                TextButton(enabled = valid, onClick = { ops[i] = Op(op.gate, q, p); editing = null }) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { editing = null; ops.removeAt(i) }) { Text("Delete") }
            }
        )
    }
}

@Composable
fun GateChip(g: String, modifier: Modifier = Modifier) {
    val color = gateColor(g)
    val ink = if (color == Color(0xFF57AEF7) || color == Color(0xFFA8A8A8)) Color(0xFF111111) else Color.White
    Box(
        modifier.size(40.dp).background(color, RoundedCornerShape(3.dp)),
        contentAlignment = Alignment.Center
    ) {
        when (g) {
            "cx", "ccx" -> Canvas(Modifier.fillMaxSize()) {
                val cx = size.width / 2
                val h = size.height
                val line = 1.5.dp.toPx()
                val r = h * 0.18f
                val target = Offset(cx, h * 0.68f)
                val dots = if (g == "ccx") listOf(0.16f, 0.36f) else listOf(0.24f)
                drawLine(ink, Offset(cx, h * dots.first()), Offset(cx, target.y + r), line)
                dots.forEach { drawCircle(ink, h * 0.07f, Offset(cx, h * it)) }
                drawCircle(ink, r, target, style = Stroke(line))
                drawLine(ink, Offset(cx - r, target.y), Offset(cx + r, target.y), line)
            }
            "measure" -> Canvas(Modifier.fillMaxSize()) {
                val w = size.width
                val h = size.height
                val line = 1.5.dp.toPx()
                drawArc(
                    ink, 180f, 180f, false,
                    topLeft = Offset(w * 0.2f, h * 0.38f),
                    size = androidx.compose.ui.geometry.Size(w * 0.6f, h * 0.55f),
                    style = Stroke(line)
                )
                drawLine(ink, Offset(w * 0.5f, h * 0.66f), Offset(w * 0.72f, h * 0.26f), line)
            }
            else -> Text(gateLabel(g), color = ink, fontSize = if (g == "x") 24.sp else 14.sp)
        }
    }
}

/** How one gate looks on wire q of the circuit. */
@Composable
fun PlacedGate(op: Op, q: Int, modifier: Modifier) {
    val color = gateColor(op.gate)
    val controlled = op.gate == "cx" || op.gate == "ccx"
    when {
        controlled && q != op.qubits.last() ->
            Box(modifier.size(28.dp), contentAlignment = Alignment.Center) {
                Box(Modifier.size(12.dp).background(color, CircleShape))
            }
        controlled ->
            Box(modifier.size(34.dp).background(color, CircleShape), contentAlignment = Alignment.Center) {
                Text("+", color = Color.White, fontSize = 22.sp)
            }
        else -> GateChip(op.gate, modifier)
    }
}

@Composable
fun BarChart(data: List<Pair<String, Float>>) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.Bottom
    ) {
        data.forEach { (state, p) ->
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("%.3f".format(p), fontSize = 12.sp)
                Box(Modifier.width(44.dp).height((160 * p).dp).background(Color(0xFF5BC466)))
                Text("|$state⟩", fontSize = 12.sp)
            }
        }
    }
}
