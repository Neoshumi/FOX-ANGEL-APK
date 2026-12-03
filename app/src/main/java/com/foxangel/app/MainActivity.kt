package com.foxangel.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.Normalizer
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

private val Bg = Color(0xFF080B12)
private val Panel = Color(0xFF151C29)
private val Blue = Color(0xFF38BDF8)

private data class FoxDevice(
    val id: Long,
    val name: String,
    val ip: String,
    val key: String,
    val connected: Boolean = false,
    val state: String = "DISCONNECTED",
    val busy: Boolean = false
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { FoxAngelScreen() }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FoxAngelScreen() {
    val context = androidx.compose.ui.platform.LocalContext.current
    val prefs = remember { context.getSharedPreferences("fox_private", 0) }
    val scope = rememberCoroutineScope()

    fun loadDevices(): List<FoxDevice> {
        val raw = prefs.getString("devices", null)
        if (raw != null) {
            return try {
                val array = JSONArray(raw)
                (0 until array.length()).map { i ->
                    val obj = array.getJSONObject(i)
                    FoxDevice(
                        id = obj.optLong("id", i.toLong() + 1),
                        name = obj.optString("name", "FOX ${i + 1}"),
                        ip = obj.optString("ip", ""),
                        key = obj.optString("key", "")
                    )
                }
            } catch (_: Exception) {
                emptyList()
            }
        }
        val oldIp = prefs.getString("ip", "192.168.0.178") ?: "192.168.0.178"
        val oldKey = prefs.getString("key", "") ?: ""
        return if (oldKey.isNotBlank()) listOf(FoxDevice(1L, "FOX SALON", oldIp, oldKey))
        else listOf(FoxDevice(1L, "FOX SALON", oldIp, ""))
    }

    val devices = remember { mutableStateListOf<FoxDevice>().apply { addAll(loadDevices()) } }
    var speechLanguage by remember { mutableStateOf("fr-FR") }
    var menuExpanded by remember { mutableStateOf(false) }
    var showAddDialog by remember { mutableStateOf(false) }
    var editingDevice by remember { mutableStateOf<FoxDevice?>(null) }
    var listening by remember { mutableStateOf(false) }
    var autoListening by remember { mutableStateOf(false) }
    var audioLevel by remember { mutableStateOf(0f) }
    var message by remember { mutableStateOf("Ajoutez un appareil FOX puis connectez-vous") }
    var speechRecognizer by remember { mutableStateOf<SpeechRecognizer?>(null) }

    fun saveDevices() {
        val array = JSONArray()
        devices.forEach { d ->
            array.put(JSONObject().apply {
                put("id", d.id)
                put("name", d.name)
                put("ip", d.ip)
                put("key", d.key)
            })
        }
        prefs.edit().putString("devices", array.toString()).apply()
    }

    fun updateDevice(id: Long, transform: (FoxDevice) -> FoxDevice) {
        val index = devices.indexOfFirst { it.id == id }
        if (index >= 0) devices[index] = transform(devices[index])
    }

    suspend fun request(device: FoxDevice, path: String): String = withContext(Dispatchers.IO) {
        val encoded = URLEncoder.encode(device.key, "UTF-8")
        val cleanIp = device.ip.trim().removePrefix("http://").removeSuffix("/")
        val connection = (URL("http://$cleanIp/$encoded/$path").openConnection() as HttpURLConnection)
        connection.connectTimeout = 5000
        connection.readTimeout = 5000
        connection.requestMethod = "GET"
        try {
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val body = stream?.bufferedReader()?.use { it.readText() } ?: "HTTP $code"
            if (code !in 200..299) error("HTTP $code: $body")
            body
        } finally {
            connection.disconnect()
        }
    }

    fun connectDevice(id: Long) {
        val device = devices.firstOrNull { it.id == id } ?: return
        if (device.ip.isBlank() || device.key.isBlank()) {
            message = "Complétez l'adresse IP et la clé API de ${device.name}"
            return
        }
        updateDevice(id) { it.copy(busy = true) }
        scope.launch {
            try {
                val state = request(device, "get_state/")
                updateDevice(id) { it.copy(connected = true, state = state.take(80), busy = false) }
                message = "${device.name}: connexion réussie"
            } catch (e: Exception) {
                updateDevice(id) { it.copy(connected = false, state = "DISCONNECTED", busy = false) }
                message = "${device.name}: ${e.message ?: "connexion impossible"}"
            }
        }
    }

    fun disconnectDevice(id: Long) {
        updateDevice(id) { it.copy(connected = false, state = "DISCONNECTED", busy = false) }
        message = "Appareil déconnecté de l'application"
    }

    fun runDevice(id: Long, path: String, label: String) {
        val device = devices.firstOrNull { it.id == id } ?: return
        if (!device.connected || device.busy) return
        updateDevice(id) { it.copy(busy = true) }
        scope.launch {
            try {
                val result = request(device, path)
                val currentState = if (path == "get_state/") result else request(device, "get_state/")
                updateDevice(id) { it.copy(state = currentState.take(80), busy = false) }
                message = "${device.name} — $label: $result"
            } catch (e: Exception) {
                updateDevice(id) { it.copy(connected = false, state = "DISCONNECTED", busy = false) }
                message = "${device.name}: ${e.message ?: "erreur FOX"}"
            }
        }
    }

    fun normalize(value: String): String =
        Normalizer.normalize(value.lowercase(Locale.ROOT), Normalizer.Form.NFD)
            .replace("\\p{Mn}+".toRegex(), "")
            .replace("’", " ").replace("'", " ").trim()

    fun handleVoice(text: String) {
        val normalized = normalize(text)
        val words = normalized.split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotBlank() }
        val wake = words.any { it in setOf("angel", "angeul", "أنجل", "انجل", "انجيل") }
        if (!wake) {
            message = "Entendu: $text — dites ANGEL avant la commande"
            return
        }

        val offWords = setOf(
            "off", "eteins", "eteint", "eteindre", "coupe", "couper", "arrete",
            "طفي", "اطفي", "اطفئ", "اطفى", "سكر", "سكّر", "طفيلي"
        )
        val onWords = setOf(
            "on", "allume", "allumer", "allumez", "active", "activer", "demarre",
            "شعل", "اشعل", "شغل", "شغّل", "ولع", "ولّع"
        )
        val stateWords = setOf("state", "status", "statut", "etat", "حالة", "الحالة", "شنية", "شنو")

        val matchedDevice = devices.firstOrNull { d ->
            val normalizedName = normalize(d.name)
            normalizedName.isNotBlank() && normalized.contains(normalizedName)
        }
        val target = matchedDevice ?: devices.filter { it.connected }.singleOrNull()
        if (target == null) {
            message = if (devices.count { it.connected } > 1)
                "سمّي الجهاز في الأمر الصوتي، مثلاً: Angel شعل FOX SALON"
            else "ما فماش جهاز متصل. اعمل CONNECT الأول."
            return
        }

        when {
            words.any { it in offWords } ->
                runDevice(target.id, "set_state/?state=off", "OFF")
            words.any { it in onWords } ->
                runDevice(target.id, "set_state/?state=on", "ON")
            words.any { it in stateWords } ->
                runDevice(target.id, "get_state/", "STATE")
            else -> message = "Entendu: $text — commande ANGEL non reconnue"
        }
    }

    fun stopVoiceRecognition(showMessage: Boolean = true) {
        autoListening = false
        listening = false
        audioLevel = 0f
        speechRecognizer?.let {
            try { it.cancel() } catch (_: Exception) {}
            try { it.destroy() } catch (_: Exception) {}
        }
        speechRecognizer = null
        if (showMessage) message = "Écoute arrêtée"
    }

    fun startVoiceRecognition() {
        if (!autoListening) return
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            stopVoiceRecognition(false)
            message = "Service de reconnaissance vocale indisponible"
            return
        }

        try {
            speechRecognizer?.let {
                try { it.cancel() } catch (_: Exception) {}
                try { it.destroy() } catch (_: Exception) {}
            }
            val recognizer = SpeechRecognizer.createSpeechRecognizer(context)
            speechRecognizer = recognizer

            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, speechLanguage)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, speechLanguage)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
            }

            fun restartListening() {
                if (autoListening) {
                    scope.launch {
                        delay(650)
                        if (autoListening) startVoiceRecognition()
                    }
                }
            }

            recognizer.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    if (speechRecognizer === recognizer && autoListening) {
                        listening = true
                        message = "ANGEL écoute…"
                    }
                }

                override fun onBeginningOfSpeech() {
                    if (speechRecognizer === recognizer) message = "Voix détectée…"
                }

                override fun onRmsChanged(rmsdB: Float) {
                    if (speechRecognizer === recognizer) {
                        audioLevel = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
                    }
                }

                override fun onBufferReceived(buffer: ByteArray?) = Unit

                override fun onEndOfSpeech() {
                    if (speechRecognizer === recognizer) {
                        listening = false
                        audioLevel = 0f
                        message = "Analyse de la commande…"
                    }
                }

                override fun onError(error: Int) {
                    if (speechRecognizer === recognizer) {
                        speechRecognizer = null
                        listening = false
                        audioLevel = 0f
                        try { recognizer.destroy() } catch (_: Exception) {}
                        message = when (error) {
                            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Permission microphone refusée"
                            SpeechRecognizer.ERROR_NO_MATCH -> "Aucune parole reconnue — ANGEL reste en écoute"
                            SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Aucune parole entendue — ANGEL reste en écoute"
                            SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT ->
                                "Erreur réseau du service vocal — nouvelle tentative"
                            SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE ->
                                "Langue non disponible sur le téléphone"
                            else -> "Erreur de reconnaissance vocale: $error — nouvelle tentative"
                        }
                        if (error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS ||
                            error == SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED ||
                            error == SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE) {
                            stopVoiceRecognition(false)
                        } else {
                            restartListening()
                        }
                    }
                }

                override fun onResults(results: Bundle?) {
                    if (speechRecognizer === recognizer) {
                        speechRecognizer = null
                        listening = false
                        audioLevel = 0f
                        val heard = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            ?.firstOrNull().orEmpty()
                        if (heard.isBlank()) {
                            message = "Aucune parole reconnue"
                        } else {
                            handleVoice(heard)
                        }
                        try { recognizer.destroy() } catch (_: Exception) {}
                        restartListening()
                    } else {
                        try { recognizer.destroy() } catch (_: Exception) {}
                    }
                }

                override fun onPartialResults(partialResults: Bundle?) {
                    if (speechRecognizer === recognizer) {
                        val partial = partialResults
                            ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            ?.firstOrNull()
                        if (!partial.isNullOrBlank()) message = "J'entends: $partial"
                    }
                }

                override fun onEvent(eventType: Int, params: Bundle?) = Unit
            })

            message = "Démarrage de l'écoute…"
            recognizer.startListening(intent)
        } catch (e: Exception) {
            speechRecognizer?.let {
                try { it.destroy() } catch (_: Exception) {}
            }
            speechRecognizer = null
            listening = false
            audioLevel = 0f
            message = "Impossible de démarrer la reconnaissance: ${e.message ?: "erreur"}"
            if (autoListening) {
                scope.launch {
                    delay(1200)
                    if (autoListening) startVoiceRecognition()
                }
            }
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            autoListening = true
            startVoiceRecognition()
        } else {
            stopVoiceRecognition(false)
            message = "Autorisation microphone refusée"
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            autoListening = false
            speechRecognizer?.let {
                try { it.cancel() } catch (_: Exception) {}
                try { it.destroy() } catch (_: Exception) {}
            }
            speechRecognizer = null
        }
    }

    val animatedLevel by animateFloatAsState(
        targetValue = if (listening) audioLevel else 0f,
        label = "voice-level"
    )

    MaterialTheme(
        colorScheme = darkColorScheme(
            background = Bg,
            surface = Panel,
            primary = Blue,
            onBackground = Color.White,
            onSurface = Color.White
        )
    ) {
        Scaffold(containerColor = Bg) { padding ->
            Column(
                modifier = Modifier.fillMaxSize().background(Bg).padding(padding).padding(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("FOX ANGEL", style = MaterialTheme.typography.headlineLarge, color = Color.White)
                        Text("MULTI FOX CONTROL", color = Color(0xFF8B9BB4))
                    }
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Box {
                            IconButton(onClick = { menuExpanded = true }) {
                                Text("⋮", color = Color.White, style = MaterialTheme.typography.headlineMedium)
                            }
                            DropdownMenu(
                                expanded = menuExpanded,
                                onDismissRequest = { menuExpanded = false }
                            ) {
                                DropdownMenuItem(
                                    text = { Text("العربية") },
                                    onClick = {
                                        speechLanguage = "ar-TN"
                                        menuExpanded = false
                                        message = "لغة الصوت: العربية"
                                    },
                                    trailingIcon = { if (speechLanguage == "ar-TN") Text("✓") }
                                )
                                DropdownMenuItem(
                                    text = { Text("English") },
                                    onClick = {
                                        speechLanguage = "en-US"
                                        menuExpanded = false
                                        message = "Voice language: English"
                                    },
                                    trailingIcon = { if (speechLanguage == "en-US") Text("✓") }
                                )
                                DropdownMenuItem(
                                    text = { Text("Français") },
                                    onClick = {
                                        speechLanguage = "fr-FR"
                                        menuExpanded = false
                                        message = "Langue vocale : Français"
                                    },
                                    trailingIcon = { if (speechLanguage == "fr-FR") Text("✓") }
                                )
                            }
                        }
                        Text(
                            when (speechLanguage) {
                                "ar-TN" -> "ع"
                                "en-US" -> "ENG"
                                else -> "FR"
                            },
                            color = Blue,
                            style = MaterialTheme.typography.labelMedium
                        )
                    }
                }

                Spacer(Modifier.height(12.dp))
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("MY FOX DEVICES", color = Color.White, style = MaterialTheme.typography.titleMedium)
                    Button(onClick = { editingDevice = null; showAddDialog = true }) {
                        Text("+ ADD DEVICE")
                    }
                }

                LazyColumn(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    contentPadding = PaddingValues(vertical = 8.dp)
                ) {
                    items(devices, key = { it.id }) { device ->
                        Card(
                            colors = CardDefaults.cardColors(containerColor = Panel),
                            shape = RoundedCornerShape(16.dp)
                        ) {
                            Column(
                                Modifier.fillMaxWidth().padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        device.name,
                                        color = Color.White,
                                        style = MaterialTheme.typography.titleMedium,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Text(
                                        if (device.connected) "CONNECTED" else "DISCONNECTED",
                                        color = if (device.connected) Color(0xFF4ADE80) else Color(0xFFF87171)
                                    )
                                }
                                Text(
                                    "IP: ${device.ip}",
                                    color = Color(0xFF8B9BB4),
                                    style = MaterialTheme.typography.bodySmall
                                )
                                Text("FOX STATE: ${device.state}", color = Color(0xFFB6C5D9))
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    OutlinedButton(
                                        onClick = { editingDevice = device; showAddDialog = true },
                                        modifier = Modifier.weight(1f)
                                    ) { Text("EDIT") }

                                    Button(
                                        onClick = {
                                            if (device.connected) disconnectDevice(device.id)
                                            else connectDevice(device.id)
                                        },
                                        enabled = !device.busy,
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Text(
                                            if (device.busy) "WAIT…"
                                            else if (device.connected) "DISCONNECT"
                                            else "CONNECT"
                                        )
                                    }
                                }

                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Button(
                                        onClick = { runDevice(device.id, "set_state/?state=on", "ON") },
                                        enabled = device.connected && !device.busy,
                                        modifier = Modifier.weight(1f),
                                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF14532D))
                                    ) { Text("ON") }

                                    Button(
                                        onClick = { runDevice(device.id, "set_state/?state=off", "OFF") },
                                        enabled = device.connected && !device.busy,
                                        modifier = Modifier.weight(1f),
                                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF7F1D1D))
                                    ) { Text("OFF") }

                                    OutlinedButton(
                                        onClick = { runDevice(device.id, "get_state/", "STATE") },
                                        enabled = device.connected && !device.busy,
                                        modifier = Modifier.weight(1f)
                                    ) { Text("STATE") }
                                }
                            }
                        }
                    }
                }

                VoiceDots(
                    level = animatedLevel,
                    active = autoListening,
                    modifier = Modifier.size(112.dp)
                )

                Button(
                    onClick = {
                        if (autoListening) {
                            stopVoiceRecognition()
                        } else {
                            val permission = ContextCompat.checkSelfPermission(
                                context,
                                Manifest.permission.RECORD_AUDIO
                            )
                            if (permission == PackageManager.PERMISSION_GRANTED) {
                                autoListening = true
                                startVoiceRecognition()
                            } else {
                                permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                            }
                        }
                    },
                    enabled = devices.any { it.connected },
                    modifier = Modifier.fillMaxWidth().height(54.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF4C1D95))
                ) {
                    Text(if (autoListening) "STOP ANGEL" else "VOICE ANGEL")
                }

                Spacer(Modifier.height(8.dp))
                Text(message, color = Color(0xFFCBD5E1), style = MaterialTheme.typography.bodySmall)
                Text(
                    "Say: ANGEL + command. When several devices are connected, say the device name.",
                    color = Color(0xFF64748B),
                    style = MaterialTheme.typography.labelSmall
                )
            }
        }
    }

    if (showAddDialog) {
        var name by remember(showAddDialog, editingDevice) {
            mutableStateOf(editingDevice?.name ?: "")
        }
        var ip by remember(showAddDialog, editingDevice) {
            mutableStateOf(editingDevice?.ip ?: "")
        }
        var key by remember(showAddDialog, editingDevice) {
            mutableStateOf(editingDevice?.key ?: "")
        }

        AlertDialog(
            onDismissRequest = { showAddDialog = false; editingDevice = null },
            title = { Text(if (editingDevice == null) "Add FOX device" else "Edit FOX device") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        label = { Text("Device name") },
                        singleLine = true
                    )
                    OutlinedTextField(
                        value = ip,
                        onValueChange = { ip = it },
                        label = { Text("IP address") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                        singleLine = true
                    )
                    OutlinedTextField(
                        value = key,
                        onValueChange = { key = it },
                        label = { Text("REST API KEY") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (name.isBlank() || ip.isBlank() || key.isBlank()) return@TextButton
                        val old = editingDevice
                        if (old == null) {
                            val nextId = (devices.maxOfOrNull { it.id } ?: 0L) + 1L
                            devices.add(FoxDevice(nextId, name.trim(), ip.trim(), key))
                        } else {
                            val index = devices.indexOfFirst { it.id == old.id }
                            if (index >= 0) {
                                devices[index] = old.copy(
                                    name = name.trim(),
                                    ip = ip.trim(),
                                    key = key,
                                    connected = false,
                                    state = "DISCONNECTED"
                                )
                            }
                        }
                        saveDevices()
                        showAddDialog = false
                        editingDevice = null
                        message = "Appareil enregistré"
                    }
                ) { Text("SAVE") }
            },
            dismissButton = {
                Row {
                    if (editingDevice != null) {
                        TextButton(
                            onClick = {
                                devices.removeAll { it.id == editingDevice!!.id }
                                saveDevices()
                                showAddDialog = false
                                editingDevice = null
                                message = "Appareil supprimé"
                            }
                        ) { Text("DELETE", color = Color(0xFFF87171)) }
                    }
                    TextButton(
                        onClick = { showAddDialog = false; editingDevice = null }
                    ) { Text("CANCEL") }
                }
            }
        )
    }
}

@Composable
private fun VoiceDots(
    level: Float,
    active: Boolean,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        val center = Offset(size.width / 2f, size.height / 2f)
        val baseRadius = size.minDimension * 0.34f
        val strength = if (active) level.coerceIn(0f, 1f) else 0f
        val count = 36

        for (i in 0 until count) {
            val angle = (2.0 * PI * i / count).toFloat()
            val wave = 0.5f + 0.5f * sin((angle * 3f + strength * 5f).toDouble()).toFloat()
            val radius = baseRadius * (0.72f + 0.28f * wave) * (1f + strength * 0.18f)
            val x = center.x + cos(angle.toDouble()).toFloat() * radius
            val y = center.y + sin(angle.toDouble()).toFloat() * radius
            val dotRadius = size.minDimension * (0.012f + 0.012f * wave + 0.012f * strength)
            drawCircle(
                color = Color.White.copy(alpha = if (active) 0.55f + strength * 0.45f else 0.45f),
                radius = dotRadius,
                center = Offset(x, y)
            )
        }
    }
}
