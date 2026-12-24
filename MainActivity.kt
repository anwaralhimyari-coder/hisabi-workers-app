package com.hisabi.workers

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

private val PetrolBlue = Color(0xFF0D5C75)
private val PetrolDark = Color(0xFF083E50)
private val PetrolLightContainer = Color(0xFFD6EEF5)

private val LightLedgerColors = lightColorScheme(
    primary = PetrolBlue,
    onPrimary = Color.White,
    primaryContainer = PetrolLightContainer,
    onPrimaryContainer = PetrolDark,
    secondary = Color(0xFF2B6C7E),
    background = Color(0xFFF4F7F8),
    onBackground = Color(0xFF10181B),
    surface = Color.White,
    onSurface = Color(0xFF10181B),
    surfaceVariant = Color(0xFFE7EFF2),
    onSurfaceVariant = Color(0xFF33444A),
    outline = Color(0xFFB7C8CE)
)

private val DarkLedgerColors = darkColorScheme(
    primary = Color(0xFF4FB3D4),
    onPrimary = Color(0xFF04222C),
    primaryContainer = PetrolDark,
    onPrimaryContainer = Color(0xFFC9ECF7),
    secondary = Color(0xFF79C4DC),
    background = Color(0xFF090E11),
    onBackground = Color(0xFFEAF2F5),
    surface = Color(0xFF10181D),
    onSurface = Color(0xFFEAF2F5),
    surfaceVariant = Color(0xFF19252C),
    onSurfaceVariant = Color(0xFFB4C6CE),
    outline = Color(0xFF2B3D47)
)

data class DayEntry(
    val day: Int,
    val workUnits: Double = 0.0,
    val withdrawal: Double = 0.0
)

data class WorkerLedger(
    val id: String,
    val name: String,
    val piecePrice: Double,
    val entries: List<DayEntry>
) {
    val totalWork: Double get() = entries.sumOf { it.workUnits }
    val totalWithdrawals: Double get() = entries.sumOf { it.withdrawal }
    val totalDue: Double get() = totalWork * piecePrice
    val netBalance: Double get() = totalDue - totalWithdrawals
}

data class AccountSession(
    val supabaseUrl: String = "",
    val anonKey: String = "",
    val accessToken: String = "",
    val userId: String = ""
) {
    val isConfigured: Boolean
        get() = supabaseUrl.isNotBlank() && anonKey.isNotBlank()
}

class CloudBackupClient {
    suspend fun pushLedgerJson(session: AccountSession, payloadJson: String): Result<String> =
        withContext(Dispatchers.IO) {
            if (!session.isConfigured) {
                return@withContext Result.failure(IllegalStateException("إعدادات Supabase غير مكتملة"))
            }
            runCatching {
                val base = session.supabaseUrl.trimEnd('/')
                val endpoint = URL("$base/rest/v1/ledger_backups")
                val conn = (endpoint.openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 15000
                    readTimeout = 15000
                    doOutput = true
                    setRequestProperty("apikey", session.anonKey)
                    setRequestProperty(
                        "Authorization",
                        "Bearer ${session.accessToken.ifBlank { session.anonKey }}"
                    )
                    setRequestProperty("Content-Type", "application/json")
                    setRequestProperty("Prefer", "resolution=merge-duplicates")
                }
                val body = JSONObject().apply {
                    put("user_id", session.userId.ifBlank { "default_workshop" })
                    put("package_name", "com.hisabi.workers")
                    put("payload", payloadJson)
                }.toString()

                conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                val code = conn.responseCode
                conn.disconnect()
                if (code in 200..299) "تمت المزامنة السحابية ($code)"
                else error("فشل المزامنة السحابية: HTTP $code")
            }
        }
}

object LedgerStorage {
    private const val PREFS_NAME = "hisabi_workers_prefs"
    private const val KEY_WORKERS = "workers_json"
    private const val KEY_DARK = "dark_mode"

    fun defaultWorkers(): List<WorkerLedger> {
        val sampleEntries = (1..15).map { day ->
            DayEntry(
                day = day,
                workUnits = if (day % 3 == 0) 0.0 else 4.0,
                withdrawal = if (day == 5) 500.0 else 0.0
            )
        }
        return listOf(
            WorkerLedger(
                id = "w1",
                name = "عامل 1",
                piecePrice = 250.0,
                entries = sampleEntries
            )
        )
    }

    fun loadDarkMode(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_DARK, false)

    fun saveDarkMode(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_DARK, enabled).apply()
    }

    fun loadWorkers(context: Context): List<WorkerLedger> {
        val raw = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_WORKERS, null) ?: return defaultWorkers()
        return runCatching { parseWorkersJson(raw) }.getOrElse { defaultWorkers() }
    }

    fun saveWorkers(context: Context, workers: List<WorkerLedger>) {
        val json = toWorkersJson(workers)
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_WORKERS, json).apply()
    }

    fun toWorkersJson(workers: List<WorkerLedger>): String {
        val arr = JSONArray()
        workers.forEach { w ->
            val entriesArr = JSONArray()
            w.entries.forEach { e ->
                entriesArr.put(
                    JSONObject()
                        .put("day", e.day)
                        .put("workUnits", e.workUnits)
                        .put("withdrawal", e.withdrawal)
                )
            }
            arr.put(
                JSONObject()
                    .put("id", w.id)
                    .put("name", w.name)
                    .put("piecePrice", w.piecePrice)
                    .put("entries", entriesArr)
            )
        }
        return arr.toString()
    }

    private fun parseWorkersJson(raw: String): List<WorkerLedger> {
        val arr = JSONArray(raw)
        if (arr.length() == 0) return defaultWorkers()
        return (0 until arr.length()).map { i ->
            val obj = arr.getJSONObject(i)
            val entriesArr = obj.optJSONArray("entries") ?: JSONArray()
            val entries = (0 until entriesArr.length()).map { j ->
                val e = entriesArr.getJSONObject(j)
                DayEntry(
                    day = e.optInt("day", j + 1),
                    workUnits = e.optDouble("workUnits", 0.0),
                    withdrawal = e.optDouble("withdrawal", 0.0)
                )
            }
            WorkerLedger(
                id = obj.optString("id", "w_${i + 1}"),
                name = obj.optString("name", "عامل ${i + 1}"),
                piecePrice = obj.optDouble("piecePrice", 0.0),
                entries = entries
            )
        }
    }
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            val context = LocalContext.current
            var darkMode by rememberSaveable { mutableStateOf(LedgerStorage.loadDarkMode(context)) }
            var workers by remember { mutableStateOf(LedgerStorage.loadWorkers(context)) }
            var selectedWorkerIndex by rememberSaveable { mutableIntStateOf(0) }

            val scheme = if (darkMode) DarkLedgerColors else LightLedgerColors
            MaterialTheme(colorScheme = scheme) {
                LedgerScreen(
                    workers = workers,
                    selectedIndex = selectedWorkerIndex.coerceIn(0, (workers.size - 1).coerceAtLeast(0)),
                    darkMode = darkMode,
                    onToggleDark = {
                        darkMode = !darkMode
                        LedgerStorage.saveDarkMode(context, darkMode)
                    },
                    onSelectWorker = { selectedWorkerIndex = it },
                    onUpdateWorkers = { updated ->
                        workers = updated
                        LedgerStorage.saveWorkers(context, updated)
                    }
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LedgerScreen(
    workers: List<WorkerLedger>,
    selectedIndex: Int,
    darkMode: Boolean,
    onToggleDark: () -> Unit,
    onSelectWorker: (Int) -> Unit,
    onUpdateWorkers: (List<WorkerLedger>) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val cloudClient = remember { CloudBackupClient() }
    val session = remember { AccountSession() }

    val currentWorker = workers[selectedIndex]
    var showEditWorkerDialog by remember { mutableStateOf(false) }
    var showAddWorkerDialog by remember { mutableStateOf(false) }
    var editingCell by remember { mutableStateOf<Pair<Int, Boolean>?>(null) } // (dayIndex, isWithdrawal)

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    titleContentColor = MaterialTheme.colorScheme.onPrimary,
                    actionIconContentColor = MaterialTheme.colorScheme.onPrimary
                ),
                title = {
                    Text(
                        text = "حسابي للعمال",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        fontWeight = FontWeight.Bold
                    )
                },
                actions = {
                    IconButton(onClick = onToggleDark) {
                        Icon(
                            imageVector = if (darkMode) Icons.Default.LightMode else Icons.Default.DarkMode,
                            contentDescription = "تبديل الوضع"
                        )
                    }
                    IconButton(
                        onClick = {
                            scope.launch {
                                val json = LedgerStorage.toWorkersJson(workers)
                                val res = cloudClient.pushLedgerJson(session, json)
                                snackbarHostState.showSnackbar(
                                    res.getOrElse { it.message ?: "تعذرت المزامنة" }
                                )
                            }
                        }
                    ) {
                        Icon(Icons.Default.CloudUpload, contentDescription = "مزامنة سحابية")
                    }
                    IconButton(
                        onClick = {
                            shareLedgerSummary(context, currentWorker)
                        }
                    ) {
                        Icon(Icons.Default.Share, contentDescription = "مشاركة")
                    }
                }
            )
        },
        bottomBar = {
            Surface(
                tonalElevation = 4.dp,
                color = MaterialTheme.colorScheme.surfaceVariant
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    MetricItem("الإجمالي", formatMoney(currentWorker.totalDue), Modifier.weight(1f))
                    MetricItem("المسحوب", formatMoney(currentWorker.totalWithdrawals), Modifier.weight(1f))
                    MetricItem("الصافي", formatMoney(currentWorker.netBalance), Modifier.weight(1f))
                }
            }
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .background(MaterialTheme.colorScheme.background)
        ) {
            // شريط اختيار العمال + إضافة عامل
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                workers.forEachIndexed { idx, worker ->
                    FilterChip(
                        selected = idx == selectedIndex,
                        onClick = { onSelectWorker(idx) },
                        label = {
                            Text(
                                text = worker.name,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        },
                        modifier = Modifier.weight(1f, fill = false)
                    )
                }
                IconButton(onClick = { showAddWorkerDialog = true }) {
                    Icon(Icons.Default.Add, contentDescription = "إضافة عامل")
                }
            }

            // شريط معلومات العامل وتعديل الاسم والسعر
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp),
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = currentWorker.name,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "سعر القطعة: ${formatMoney(currentWorker.piecePrice)} | الإنتاج: ${formatNum(currentWorker.totalWork)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    IconButton(onClick = { showEditWorkerDialog = true }) {
                        Icon(Icons.Default.Edit, contentDescription = "تعديل العامل")
                    }
                }
            }

            Spacer(modifier = Modifier.height(6.dp))

            // رأس الجدول بعرض الشاشة الكامل بدون تمرير أفقي
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp)
                    .background(MaterialTheme.colorScheme.primaryContainer, RoundedCornerShape(8.dp))
                    .padding(vertical = 8.dp, horizontal = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("اليوم", modifier = Modifier.weight(0.8f), fontWeight = FontWeight.Bold)
                Text("العمل", modifier = Modifier.weight(1.1f), fontWeight = FontWeight.Bold)
                Text("السحب", modifier = Modifier.weight(1.1f), fontWeight = FontWeight.Bold)
                Text("المستحق", modifier = Modifier.weight(1.2f), fontWeight = FontWeight.Bold)
            }

            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 8.dp),
                contentPadding = PaddingValues(vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                itemsIndexed(currentWorker.entries) { dayIdx, entry ->
                    val rowDue = entry.workUnits * currentWorker.piecePrice
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.5f))
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 10.dp, horizontal = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("${entry.day}", modifier = Modifier.weight(0.8f))
                            Text(
                                text = formatNum(entry.workUnits),
                                modifier = Modifier
                                    .weight(1.1f)
                                    .clickable { editingCell = dayIdx to false },
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = formatMoney(entry.withdrawal),
                                modifier = Modifier
                                    .weight(1.1f)
                                    .clickable { editingCell = dayIdx to true },
                                color = MaterialTheme.colorScheme.secondary,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = formatMoney(rowDue),
                                modifier = Modifier.weight(1.2f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
    }

    if (showEditWorkerDialog) {
        WorkerFormDialog(
            title = "تعديل بيانات العامل",
            initialName = currentWorker.name,
            initialPrice = formatNum(currentWorker.piecePrice),
            onDismiss = { showEditWorkerDialog = false },
            onConfirm = { name, price ->
                val updated = workers.mapIndexed { idx, w ->
                    if (idx == selectedIndex) w.copy(name = name, piecePrice = price) else w
                }
                onUpdateWorkers(updated)
                showEditWorkerDialog = false
            }
        )
    }

    if (showAddWorkerDialog) {
        WorkerFormDialog(
            title = "إضافة عامل جديد",
            initialName = "عامل ${workers.size + 1}",
            initialPrice = formatNum(currentWorker.piecePrice),
            onDismiss = { showAddWorkerDialog = false },
            onConfirm = { name, price ->
                val newWorker = WorkerLedger(
                    id = "w_${System.currentTimeMillis()}",
                    name = name,
                    piecePrice = price,
                    entries = (1..15).map { DayEntry(day = it) }
                )
                val updated = workers + newWorker
                onUpdateWorkers(updated)
                onSelectWorker(updated.lastIndex)
                showAddWorkerDialog = false
            }
        )
    }

    editingCell?.let { (dayIdx, isWithdrawal) ->
        val entry = currentWorker.entries[dayIdx]
        val currentVal = if (isWithdrawal) entry.withdrawal else entry.workUnits
        NumberInputDialog(
            title = if (isWithdrawal) "سحب يوم ${entry.day}" else "عمل يوم ${entry.day}",
            initialValue = formatNum(currentVal),
            onDismiss = { editingCell = null },
            onConfirm = { value ->
                val updatedEntries = currentWorker.entries.mapIndexed { i, e ->
                    if (i != dayIdx) e
                    else if (isWithdrawal) e.copy(withdrawal = value)
                    else e.copy(workUnits = value)
                }
                val updatedWorkers = workers.mapIndexed { idx, w ->
                    if (idx == selectedIndex) w.copy(entries = updatedEntries) else w
                }
                onUpdateWorkers(updatedWorkers)
                editingCell = null
            }
        )
    }
}

@Composable
private fun MetricItem(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier = modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}

@Composable
private fun WorkerFormDialog(
    title: String,
    initialName: String,
    initialPrice: String,
    onDismiss: () -> Unit,
    onConfirm: (String, Double) -> Unit
) {
    var name by remember { mutableStateOf(initialName) }
    var priceText by remember { mutableStateOf(initialPrice) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("اسم العامل") },
                    singleLine = true
                )
                OutlinedTextField(
                    value = priceText,
                    onValueChange = { priceText = it },
                    label = { Text("سعر القطعة") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal)
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val cleanName = name.trim().ifBlank { "عامل" }
                    val price = priceText.replace(',', '.').toDoubleOrNull() ?: 0.0
                    onConfirm(cleanName, price.coerceAtLeast(0.0))
                }
            ) { Text("حفظ") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("إلغاء") }
        }
    )
}

@Composable
private fun NumberInputDialog(
    title: String,
    initialValue: String,
    onDismiss: () -> Unit,
    onConfirm: (Double) -> Unit
) {
    var text by remember { mutableStateOf(initialValue) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal)
            )
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val value = text.replace(',', '.').toDoubleOrNull() ?: 0.0
                    onConfirm(value.coerceAtLeast(0.0))
                }
            ) { Text("تأكيد") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("إلغاء") }
        }
    )
}

private fun shareLedgerSummary(context: Context, worker: WorkerLedger) {
    val exportDir = File(context.cacheDir, "exports").apply { mkdirs() }
    val outFile = File(exportDir, "ledger_${worker.id}.txt")
    val report = buildString {
        appendLine("كشف حساب: ${worker.name}")
        appendLine("سعر القطعة: ${formatMoney(worker.piecePrice)}")
        appendLine("الإنتاج الكلي: ${formatNum(worker.totalWork)}")
        appendLine("الإجمالي: ${formatMoney(worker.totalDue)}")
        appendLine("المسحوب: ${formatMoney(worker.totalWithdrawals)}")
        appendLine("الصافي: ${formatMoney(worker.netBalance)}")
    }
    outFile.writeText(report, Charsets.UTF_8)

    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", outFile)
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_STREAM, uri)
        putExtra(Intent.EXTRA_TEXT, report)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(intent, "مشاركة الكشف"))
}

private fun formatNum(value: Double): String =
    if (value % 1.0 == 0.0) value.toLong().toString()
    else String.format(Locale.US, "%.2f", value)

private fun formatMoney(value: Double): String =
    String.format(Locale.US, "%.0f", value)
