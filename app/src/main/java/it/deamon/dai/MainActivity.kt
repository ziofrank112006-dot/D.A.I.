package it.deamon.dai

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.RecognizerIntent
import android.speech.tts.TextToSpeech
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.Executors

private data class ChatMessage(val role: String, val text: String)
private val network = Executors.newSingleThreadExecutor()

class MainActivity : ComponentActivity() {
    private var tts: TextToSpeech? = null
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        tts = TextToSpeech(this) { result ->
            if (result == TextToSpeech.SUCCESS) tts?.language = Locale.ITALIAN
        }
        setContent { DeamonApp { text -> tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "deamon_reply") } }
    }
    override fun onDestroy() { tts?.stop(); tts?.shutdown(); super.onDestroy() }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DeamonApp(onSpeak: (String) -> Unit) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("deamon", 0) }
    var endpoint by remember { mutableStateOf(prefs.getString("endpoint", "") ?: "") }
    var draftEndpoint by remember { mutableStateOf(endpoint) }
    var showSettings by remember { mutableStateOf(false) }
    var input by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("Configura il server cloud per collegare il cervello AI.") }
    val messages = remember { mutableStateListOf(ChatMessage("assistant", "Ciao! Sono DEAMON. Il mio corpo è sul telefono e il mio cervello AI vive nel cloud. Apri le impostazioni per configurare il server.")) }

    val speechLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            input = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull().orEmpty()
        }
    }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) launchSpeech(speechLauncher) else status = "Permesso microfono negato."
    }

    MaterialTheme(colorScheme = darkColorScheme()) {
        Scaffold(topBar = {
            TopAppBar(
                title = { Column { Text("D.A.I. – DEAMON"); Text("Corpo sul telefono · Cervello cloud", style = MaterialTheme.typography.labelSmall) } },
                actions = { TextButton(onClick = { draftEndpoint = endpoint; showSettings = true }) { Text("⚙") } }
            )
        }) { padding ->
            Column(Modifier.fillMaxSize().padding(padding).padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = RoundedCornerShape(12.dp)) {
                    Text(status, Modifier.fillMaxWidth().padding(10.dp), style = MaterialTheme.typography.bodySmall)
                }
                LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(messages) { message ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = if (message.role == "user") Arrangement.End else Arrangement.Start) {
                            Surface(
                                shape = RoundedCornerShape(16.dp),
                                color = if (message.role == "user") MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                                modifier = Modifier.widthIn(max = 320.dp)
                            ) { Text(message.text, Modifier.padding(12.dp)) }
                        }
                    }
                    if (busy) item { Text("DEAMON sta pensando…", style = MaterialTheme.typography.labelMedium) }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    IconButton(onClick = {
                        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) launchSpeech(speechLauncher)
                        else permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                    }) { Text("🎙") }
                    OutlinedTextField(value = input, onValueChange = { input = it }, modifier = Modifier.weight(1f), placeholder = { Text("Scrivi a DEAMON…") }, singleLine = true)
                    Button(enabled = !busy && input.isNotBlank(), onClick = {
                        val question = input.trim()
                        input = ""
                        messages.add(ChatMessage("user", question))
                        if (endpoint.isBlank()) {
                            status = "Server cloud non configurato. Apri le impostazioni ⚙."
                        } else {
                            busy = true
                            status = "Contatto il cervello cloud…"
                            val history = JSONArray()
                            messages.takeLast(20).forEach { m ->
                                history.put(JSONObject().put("role", m.role).put("content", m.text))
                            }
                            network.execute {
                                val result = callCloud(endpoint, history)
                                (context as? Activity)?.runOnUiThread {
                                    busy = false
                                    if (result.first != null) {
                                        messages.add(ChatMessage("assistant", result.first!!))
                                        status = "DEAMON online · " + (result.second ?: "AI cloud")
                                        onSpeak(result.first!!)
                                    } else {
                                        messages.add(ChatMessage("assistant", result.second ?: "Errore di collegamento."))
                                        status = "Connessione non riuscita"
                                    }
                                }
                            }
                        }
                    }) { Text("Invia") }
                }
            }
        }
        if (showSettings) {
            AlertDialog(
                onDismissRequest = { showSettings = false },
                title = { Text("Cervello cloud") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Inserisci l'indirizzo HTTPS del tuo server DEAMON. Le chiavi dei servizi AI resteranno sul cloud, mai nell'app.")
                        OutlinedTextField(value = draftEndpoint, onValueChange = { draftEndpoint = it }, label = { Text("URL server HTTPS") }, singleLine = true)
                        Text("Il server deve essere pubblicato e configurato prima che la chat AI funzioni.", style = MaterialTheme.typography.bodySmall)
                    }
                },
                confirmButton = { TextButton(onClick = {
                    endpoint = draftEndpoint.trim().removeSuffix("/")
                    prefs.edit().putString("endpoint", endpoint).apply()
                    status = if (endpoint.isBlank()) "Server cloud non configurato." else "Indirizzo server salvato."
                    showSettings = false
                }) { Text("Salva") } },
                dismissButton = { TextButton(onClick = { showSettings = false }) { Text("Annulla") } }
            )
        }
    }
}

private fun launchSpeech(launcher: androidx.activity.result.ActivityResultLauncher<Intent>) {
    val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        putExtra(RecognizerIntent.EXTRA_LANGUAGE, "it-IT")
        putExtra(RecognizerIntent.EXTRA_PROMPT, "Parla con DEAMON")
    }
    runCatching { launcher.launch(intent) }
}

private fun callCloud(endpoint: String, history: JSONArray): Pair<String?, String?> {
    var connection: HttpURLConnection? = null
    return try {
        val url = if (endpoint.endsWith("/chat")) endpoint else "$endpoint/chat"
        connection = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 20000
            readTimeout = 60000
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
        }
        connection.outputStream.use { it.write(JSONObject().put("messages", history).toString().toByteArray(Charsets.UTF_8)) }
        val code = connection.responseCode
        val stream = if (code in 200..299) connection.inputStream else connection.errorStream
        val body = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
        if (code in 200..299) {
            val json = JSONObject(body)
            Pair(json.optString("reply").takeIf { it.isNotBlank() }, json.optString("provider", "AI cloud"))
        } else Pair(null, "Il server cloud ha risposto con errore $code.")
    } catch (e: Exception) {
        Pair(null, "Non riesco a raggiungere il cervello cloud. Controlla Internet e l'indirizzo del server.")
    } finally { connection?.disconnect() }
}
