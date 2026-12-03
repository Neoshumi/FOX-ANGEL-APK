package com.foxangel.app

import android.Manifest
import android.content.Intent
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material.icons.filled.WifiOff
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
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

private val Bg = Color(0xFF071B38)
private val Panel = Color.Transparent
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

@Composable
private fun VoiceParticleMic(active: Boolean, level: Float) {
    val transition = rememberInfiniteTransition(label = "voice-particles")
    val rotation by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(animation = tween(1800, easing = LinearEasing)),
        label = "particle-rotation"
    )
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val centerX = size.width / 2f
            val centerY = size.height / 2f
            val baseRadius = size.minDimension * 0.34f
            val strength = if (active) level.coerceIn(0f, 1f) else 0f
            val phase = if (active) rotation else 0f
            val count = 52
            for (i in 0 until count) {
                val angle = (i * 360f / count + phase) * (PI.toFloat() / 180f)
                val wave = if (active) sin(angle * 3f + phase * 0.035f) else 0f
                val radius = baseRadius + wave * size.minDimension * 0.075f * strength
                val x = centerX + cos(angle) * radius
                val y = centerY + sin(angle) * radius
                val dotSize = if (active) 1.4f + strength * 1.8f else 1.25f
                drawCircle(
                    color = Color.White.copy(alpha = if (active) 0.88f else 0.42f),
                    radius = dotSize,
                    center = Offset(x, y)
                )
            }
        }
        Icon(
            imageVector = Icons.Filled.Mic,
            contentDescription = "Microphone",
            tint = Color.White,
            modifier = Modifier.size(34.dp)
        )
    }
}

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
            } catch (_: Exception) { emptyList() }
        }
        val oldIp = prefs.getString("ip", "192.168.0.178") ?: "192.168.0.178"
        val oldKey = prefs.getString("key", "") ?: ""
        return if (oldKey.isNotBlank()) listOf(FoxDevice(1L, "FOX SALON", oldIp, oldKey))
        else listOf(FoxDevice(1L, "FOX SALON", oldIp, ""))
    }

    val devices = remember { mutableStateListOf<FoxDevice>().apply { addAll(loadDevices()) } }
    var selectedDeviceId by remember { mutableStateOf(devices.firstOrNull()?.id) }
    var speechLanguage by remember { mutableStateOf("fr-FR") }
    var menuExpanded by remember { mutableStateOf(false) }
    var showAddDialog by remember { mutableStateOf(false) }
    var editingDevice by remember { mutableStateOf<FoxDevice?>(null) }
    var listening by remember { mutableStateOf(false) }
    var keepListening by remember { mutableStateOf(false) }
    var speechActive by remember { mutableStateOf(false) }
    var voiceLevel by remember { mutableStateOf(0f) }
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

        val offWords = setOf("off", "eteins", "eteint", "eteindre", "coupe", "couper", "arrete",
            "طفي", "اطفي", "اطفئ", "اطفى", "سكر", "سكّر", "طفيلي")
        val onWords = setOf("on", "allume", "allumer", "allumez", "active", "activer", "demarre",
            "شعل", "اشعل", "شغل", "شغّل", "ولع", "ولّع")
        val stateWords = setOf("state", "status", "statut", "etat", "حالة", "الحالة", "شنية", "شنو")

        val matchedDevice = devices.firstOrNull { d ->
            val nameWords = normalize(d.name).split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotBlank() }
            nameWords.isNotEmpty() && normalized.contains(normalize(d.name))
        }
        val target = matchedDevice ?: devices.firstOrNull { it.id == selectedDeviceId && it.connected }
            ?: devices.filter { it.connected }.singleOrNull()
        if (target == null) {
            message = if (devices.count { it.connected } > 1)
                "سمّي الجهاز في الأمر الصوتي، مثلاً: Angel شعل FOX SALON"
            else "ما فماش جهاز متصل. اعمل CONNECT الأول."
            return
        }

        when {
            words.any { it in offWords } -> runDevice(target.id, "set_state/?state=off", "OFF")
            words.any { it in onWords } -> runDevice(target.id, "set_state/?state=on", "ON")
            words.any { it in stateWords } -> runDevice(target.id, "get_state/", "STATE")
            else -> message = "Entendu: $text — commande ANGEL non reconnue"
        }
    }

    fun showMicNotification(open: Boolean) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        val manager = context.getSystemService(android.content.Context.NOTIFICATION_SERVICE) as NotificationManager
        val channelId = "foxangel_microphone"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                channelId, "FOX ANGEL microphone", NotificationManager.IMPORTANCE_LOW
            ).apply {
                setSound(null, null)
                enableVibration(false)
            }
            manager.createNotificationChannel(channel)
        }
        val notification = Notification.Builder(context, channelId)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("FOX ANGEL")
            .setContentText(if (open) "الميكروفون مفتوح — ANGEL تستمع" else "الميكروفون مغلق — ANGEL توقفت")
            .setAutoCancel(true)
            .build()
        manager.notify(if (open) 731 else 732, notification)
    }

    fun startVoiceRecognition() {
        // Android SpeechRecognizer has no supported API flag to disable provider-generated start/end beeps.
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            keepListening = false
            message = "Service de reconnaissance vocale indisponible"
            showMicNotification(false)
            return
        }
        try {
            speechRecognizer?.cancel()
            speechRecognizer?.destroy()
            val recognizer = SpeechRecognizer.createSpeechRecognizer(context)
            speechRecognizer = recognizer
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, speechLanguage)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, speechLanguage)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
            }
            recognizer.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    if (speechRecognizer === recognizer) {
                        listening = true
                        showMicNotification(true)
                        message = "ANGEL écoute…"
                    }
                }
                override fun onBeginningOfSpeech() {
                    speechActive = true
                    message = "Voix détectée…"
                }
                override fun onRmsChanged(rmsdB: Float) {
                    voiceLevel = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
                }
                override fun onBufferReceived(buffer: ByteArray?) = Unit
                override fun onEndOfSpeech() {
                    speechActive = false
                    voiceLevel = 0f
                    message = "Analyse de la commande…"
                }
                override fun onError(error: Int) {
                    val isCurrent = speechRecognizer === recognizer
                    if (isCurrent) {
                        speechRecognizer = null
                        listening = false
                        speechActive = false
                        voiceLevel = 0f
                        message = when (error) {
                            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Permission microphone refusée"
                            SpeechRecognizer.ERROR_NO_MATCH -> "ما سمعتش أمر واضح — نعاود نسمع"
                            SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "نستنى في صوتك…"
                            SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Erreur réseau du service vocal"
                            SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> "Langue non disponible sur le téléphone"
                            else -> "Erreur de reconnaissance vocale: $error"
                        }
                    }
                    recognizer.destroy()
                    val retry = keepListening && error in setOf(
                        SpeechRecognizer.ERROR_NO_MATCH,
                        SpeechRecognizer.ERROR_SPEECH_TIMEOUT
                    )
                    if (retry) {
                        scope.launch {
                            delay(450)
                            if (keepListening) startVoiceRecognition()
                        }
                    } else if (keepListening) {
                        keepListening = false
                        showMicNotification(false)
                    }
                }
                override fun onResults(results: Bundle?) {
                    val isCurrent = speechRecognizer === recognizer
                    if (isCurrent) {
                        speechRecognizer = null
                        listening = false
                        speechActive = false
                        voiceLevel = 0f
                        val heard = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            ?.firstOrNull().orEmpty()
                        if (heard.isBlank()) message = "Aucune parole reconnue" else handleVoice(heard)
                    }
                    recognizer.destroy()
                    if (isCurrent && keepListening) {
                        scope.launch {
                            delay(450)
                            if (keepListening) startVoiceRecognition()
                        }
                    }
                }
                override fun onPartialResults(partialResults: Bundle?) {
                    val partial = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                    if (!partial.isNullOrBlank()) message = "J'entends: $partial"
                }
                override fun onEvent(eventType: Int, params: Bundle?) = Unit
            })
            message = "Démarrage de l'écoute…"
            recognizer.startListening(intent)
        } catch (e: Exception) {
            speechRecognizer?.destroy()
            speechRecognizer = null
            listening = false
            keepListening = false
            speechActive = false
            voiceLevel = 0f
            showMicNotification(false)
            message = "Impossible de démarrer la reconnaissance: ${e.message ?: "erreur"}"
        }
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ ->
        // Speech can still start when notification permission is declined.
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            keepListening = true
            startVoiceRecognition()
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            if (Build.VERSION.SDK_INT >= 33 &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            else {
                keepListening = true
                startVoiceRecognition()
            }
        } else message = "Autorisation microphone refusée"
    }

    DisposableEffect(Unit) {
        onDispose {
            if (keepListening) showMicNotification(false)
            keepListening = false
            speechRecognizer?.cancel()
            speechRecognizer?.destroy()
            speechRecognizer = null
        }
    }

    MaterialTheme(colorScheme = darkColorScheme(
        background = Bg, surface = Panel, primary = Blue,
        onBackground = Color.White, onSurface = Color.White
    )) {
        Scaffold(containerColor = Bg) { padding ->
            Column(
                modifier = Modifier.fillMaxSize().background(Bg).padding(padding).padding(horizontal = 14.dp, vertical = 10.dp),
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
                            DropdownMenu(expanded = menuExpanded, onDismissRequest = { menuExpanded = false }) {
                                DropdownMenuItem(text = { Text("العربية") }, onClick = {
                                    speechLanguage = "ar-TN"; menuExpanded = false; message = "لغة الصوت: العربية"
                                }, trailingIcon = { if (speechLanguage == "ar-TN") Text("✓") })
                                DropdownMenuItem(text = { Text("Français") }, onClick = {
                                    speechLanguage = "fr-FR"; menuExpanded = false; message = "Langue vocale : Français"
                                }, trailingIcon = { if (speechLanguage == "fr-FR") Text("✓") })
                                DropdownMenuItem(text = { Text("English") }, onClick = {
                                    speechLanguage = "en-US"; menuExpanded = false; message = "Voice language: English"
                                }, trailingIcon = { if (speechLanguage == "en-US") Text("✓") })
                            }
                        }
                        Text(
                            when (speechLanguage) {
                                "ar-TN" -> "ع"
                                "en-US" -> "ENG"
                                else -> "FR"
                            },
                            color = Blue,
                            style = MaterialTheme.typography.labelSmall
                        )
                    }
                }

                Spacer(Modifier.height(12.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("MY FOX DEVICES", color = Color.White, style = MaterialTheme.typography.titleMedium)
                    Button(onClick = { editingDevice = null; showAddDialog = true }) { Text("+ ADD DEVICE") }
                }

                LazyColumn(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    contentPadding = PaddingValues(vertical = 8.dp)
                ) {
                    items(devices, key = { it.id }) { device ->
                        val lampOn = Regex("(?i)(^|[^a-z])on([^a-z]|$)").containsMatchIn(device.state)
                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(14.dp))
                                .clickable { selectedDeviceId = device.id },
                            colors = CardDefaults.cardColors(containerColor = Color.Transparent),
                            shape = RoundedCornerShape(14.dp)
                        ) {
                            Column(
                                Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        device.name,
                                        color = Color.White,
                                        style = MaterialTheme.typography.titleMedium,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Icon(
                                        imageVector = Icons.Filled.Lightbulb,
                                        contentDescription = "FOX power",
                                        tint = if (lampOn) Color(0xFFFFD54F) else Color.White.copy(alpha = 0.28f),
                                        modifier = Modifier.size(28.dp)
                                    )
                                    Spacer(Modifier.width(12.dp))
                                    Icon(
                                        imageVector = if (device.connected) Icons.Filled.Wifi else Icons.Filled.WifiOff,
                                        contentDescription = if (device.connected) "Connected" else "Disconnected",
                                        tint = if (device.connected) Color(0xFF38BDF8) else Color.White.copy(alpha = 0.28f),
                                        modifier = Modifier.size(25.dp)
                                    )
                                }
                                Text(
                                    if (selectedDeviceId == device.id) "SELECTED  •  ${device.state}" else device.state,
                                    color = Color(0xFFB6C5D9),
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 1
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                                    OutlinedButton(
                                        onClick = { editingDevice = device; showAddDialog = true },
                                        modifier = Modifier.weight(1f),
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                                    ) { Text("EDIT") }
                                    Button(
                                        onClick = { if (device.connected) disconnectDevice(device.id) else connectDevice(device.id) },
                                        enabled = !device.busy,
                                        modifier = Modifier.weight(1f),
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                                    ) {
                                        Text(if (device.busy) "WAIT…" else if (device.connected) "DISCONNECT" else "CONNECT")
                                    }
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                                    TextButton(
                                        onClick = { runDevice(device.id, "set_state/?state=on", "ON") },
                                        enabled = device.connected && !device.busy,
                                        modifier = Modifier.weight(1f)
                                    ) { Text("ON", color = Color(0xFFFFD54F)) }
                                    TextButton(
                                        onClick = { runDevice(device.id, "set_state/?state=off", "OFF") },
                                        enabled = device.connected && !device.busy,
                                        modifier = Modifier.weight(1f)
                                    ) { Text("OFF", color = Color.White.copy(alpha = 0.65f)) }
                                    TextButton(
                                        onClick = { runDevice(device.id, "get_state/", "STATE") },
                                        enabled = device.connected && !device.busy,
                                        modifier = Modifier.weight(1f)
                                    ) { Text("STATE", color = Blue) }
                                }
                            }
                        }
                    }
                }

                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(
                        modifier = Modifier
                            .size(154.dp)
                            .clickable {
                                if (keepListening || listening) {
                                    keepListening = false
                                    speechRecognizer?.cancel()
                                    speechRecognizer?.destroy()
                                    speechRecognizer = null
                                    listening = false
                                    speechActive = false
                                    voiceLevel = 0f
                                    showMicNotification(false)
                                    message = "Écoute arrêtée"
                                } else {
                                    val micGranted = ContextCompat.checkSelfPermission(
                                        context, Manifest.permission.RECORD_AUDIO
                                    ) == PackageManager.PERMISSION_GRANTED
                                    if (!micGranted) {
                                        permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                    } else if (
                                        Build.VERSION.SDK_INT >= 33 &&
                                        ContextCompat.checkSelfPermission(
                                            context, Manifest.permission.POST_NOTIFICATIONS
                                        ) != PackageManager.PERMISSION_GRANTED
                                    ) {
                                        notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                    } else {
                                        keepListening = true
                                        startVoiceRecognition()
                                    }
                                }
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        VoiceParticleMic(active = speechActive, level = voiceLevel)
                    }
                    Text(
                        if (keepListening || listening) "STOP ANGEL" else "VOICE ANGEL",
                        color = Color.White,
                        style = MaterialTheme.typography.titleMedium
                    )
                }

                Spacer(Modifier.height(8.dp))
                Text(message, color = Color(0xFFCBD5E1), style = MaterialTheme.typography.bodySmall)
                Text("Choose a device name in voice commands when several are connected.",
                    color = Color(0xFF64748B), style = MaterialTheme.typography.labelSmall)
            }
        }
    }

    if (showAddDialog) {
        var name by remember(showAddDialog, editingDevice) { mutableStateOf(editingDevice?.name ?: "") }
        var ip by remember(showAddDialog, editingDevice) { mutableStateOf(editingDevice?.ip ?: "") }
        var key by remember(showAddDialog, editingDevice) { mutableStateOf(editingDevice?.key ?: "") }
        AlertDialog(
            onDismissRequest = { showAddDialog = false; editingDevice = null },
            title = { Text(if (editingDevice == null) "Add FOX device" else "Edit FOX device") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Device name") }, singleLine = true)
                    OutlinedTextField(value = ip, onValueChange = { ip = it }, label = { Text("IP address") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), singleLine = true)
                    OutlinedTextField(value = key, onValueChange = { key = it }, label = { Text("REST API KEY") },
                        visualTransformation = PasswordVisualTransformation(), singleLine = true)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    if (name.isBlank() || ip.isBlank() || key.isBlank()) return@TextButton
                    val old = editingDevice
                    if (old == null) {
                        val nextId = (devices.maxOfOrNull { it.id } ?: 0L) + 1L
                        devices.add(FoxDevice(nextId, name.trim(), ip.trim(), key))
                        selectedDeviceId = nextId
                    } else {
                        val index = devices.indexOfFirst { it.id == old.id }
                        if (index >= 0) devices[index] = old.copy(name = name.trim(), ip = ip.trim(), key = key,
                            connected = false, state = "DISCONNECTED")
                    }
                    saveDevices()
                    showAddDialog = false
                    editingDevice = null
                    message = "Appareil enregistré"
                }) { Text("SAVE") }
            },
            dismissButton = {
                Row {
                    if (editingDevice != null) {
                        TextButton(onClick = {
                            val deletedId = editingDevice!!.id
                            devices.removeAll { it.id == deletedId }
                            if (selectedDeviceId == deletedId) selectedDeviceId = devices.firstOrNull()?.id
                            saveDevices()
                            showAddDialog = false
                            editingDevice = null
                            message = "Appareil supprimé"
                        }) { Text("DELETE", color = Color(0xFFF87171)) }
                    }
                    TextButton(onClick = { showAddDialog = false; editingDevice = null }) { Text("CANCEL") }
                }
            }
        )
    }
}
