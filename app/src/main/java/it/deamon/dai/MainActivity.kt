package it.deamon.dai
import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.ContactsContract
import android.net.Uri
import android.app.role.RoleManager
import android.os.Bundle
import android.speech.SpeechRecognizer
import android.speech.RecognitionListener
import android.speech.SpeechRecognizer.ERROR_AUDIO
import android.speech.SpeechRecognizer.ERROR_CLIENT
import android.speech.SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS
import android.speech.SpeechRecognizer.ERROR_NETWORK
import android.speech.SpeechRecognizer.ERROR_NETWORK_TIMEOUT
import android.speech.SpeechRecognizer.ERROR_NO_MATCH
import android.speech.SpeechRecognizer.ERROR_RECOGNIZER_BUSY
import android.speech.SpeechRecognizer.ERROR_SPEECH_TIMEOUT
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.coroutines.delay

private data class ChatMessage(val role: String, val text: String)
private val network = Executors.newSingleThreadExecutor()
private val red = Color(0xFFFF3038)
private val dark = Color(0xFF07070A)

class MainActivity : ComponentActivity() {
    private var tts: TextToSpeech? = null
    private var speechFinished: (() -> Unit)? = null
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (intent?.action == Intent.ACTION_ASSIST || intent?.action == "android.intent.action.VOICE_COMMAND") {
            window.setBackgroundDrawableResource(android.R.color.transparent)
            window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        }
        tts = TextToSpeech(this) { result ->
            if (result == TextToSpeech.SUCCESS) {
                val engine = tts ?: return@TextToSpeech
                engine.language = Locale.ITALIAN
                val male = engine.voices?.firstOrNull { voice ->
                    voice.locale.language == "it" &&
                    listOf("male", "masculine", "maschio").any { voice.name.lowercase(Locale.ROOT).contains(it) }
                }
                if (male != null) engine.voice = male
                engine.setPitch(0.78f)
                engine.setSpeechRate(0.94f)
                engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {}
                    override fun onDone(utteranceId: String?) {
                        if (utteranceId == "deamon_confirm" || utteranceId == "deamon_finish") runOnUiThread {
                            val callback = speechFinished
                            speechFinished = null
                            callback?.invoke()
                        }
                    }
                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        if (utteranceId == "deamon_confirm" || utteranceId == "deamon_finish") runOnUiThread {
                            val callback = speechFinished
                            speechFinished = null
                            callback?.invoke()
                        }
                    }
                })
            }
        }
        setContent {
            DeamonApp(
                quickLaunch = intent?.action == Intent.ACTION_ASSIST || intent?.action == "android.intent.action.VOICE_COMMAND",
                onExitQuick = { finish() },
                onSpeak = { tts?.speak(it, TextToSpeech.QUEUE_FLUSH, null, "deamon_reply") },
                onSpeakAndThen = { message, after ->
                    speechFinished = after
                    tts?.speak(message, TextToSpeech.QUEUE_FLUSH, null, "deamon_confirm")
                        ?: run { speechFinished = null; after() }
                },
                onSpeakAndFinish = { message ->
                    speechFinished = { finish() }
                    tts?.speak(message, TextToSpeech.QUEUE_FLUSH, null, "deamon_finish") ?: run { speechFinished = null; finish() }
                },
                onStopSpeech = { tts?.stop(); speechFinished = null }
            )
        }
    }
    override fun onDestroy() { tts?.stop(); tts?.shutdown(); super.onDestroy() }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DeamonApp(quickLaunch: Boolean, onExitQuick: () -> Unit, onSpeak: (String) -> Unit, onSpeakAndThen: (String, () -> Unit) -> Unit, onSpeakAndFinish: (String) -> Unit, onStopSpeech: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("deamon", 0) }
    val contactsPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { } 
    LaunchedEffect(Unit) { if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) contactsPermissionLauncher.launch(Manifest.permission.READ_CONTACTS) }
    var endpoint by remember { mutableStateOf(prefs.getString("endpoint", "") ?: "") }
    var draftEndpoint by remember { mutableStateOf(endpoint) }
    var showSettings by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("SISTEMA ATTIVO — IN ATTESA DI COMANDO") }
    val dialerRoleLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result -> status = if (result.resultCode == Activity.RESULT_OK) "D.A.I. È L’APP TELEFONO PREDEFINITA" else "IMPOSTAZIONE APP TELEFONO NON COMPLETATA" }
    var pendingCallNumber by remember { mutableStateOf<String?>(null) }
    var pendingCallName by remember { mutableStateOf<String?>(null) }
    val callPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val number = pendingCallNumber
        if (granted && !number.isNullOrBlank()) {
            runCatching { context.startActivity(Intent(Intent.ACTION_CALL, Uri.parse("tel:" + Uri.encode(number)))) }
                .onSuccess { status = "CHIAMATA AVVIATA"; pendingCallNumber = null; pendingCallName = null; if (quickLaunch) onExitQuick() }
                .onFailure { status = "IMPOSSIBILE AVVIARE LA CHIAMATA"; onSpeak("Non riesco ad avviare la chiamata.") }
        } else {
            pendingCallNumber = null; pendingCallName = null
            status = "CHIAMATA NON AUTORIZZATA"; onSpeak("Non ho il permesso per effettuare la chiamata.")
        }
    }
    val messages = remember { mutableStateListOf(ChatMessage("assistant", "DEMON online. Sono pronto: dimmi cosa devo fare.")) }
    var startListeningAction: (() -> Unit)? = null

    val submitMessage: (String) -> Unit = { raw ->
        val question = raw.trim()
        if (question.isNotEmpty()) {
            val command = question.lowercase(Locale.ITALIAN)
                .replace("’", "'")
                .replace(Regex("[^\\p{L}\\p{N}+ ]"), " ")
                .replace(Regex("\\s+"), " ")
                .removePrefix("deamon ")
                .trim()
            when {
                pendingCallNumber != null && (
                    command == "avvia la chiamata" ||
                    command.startsWith("avvia la chiamata ") ||
                    command == "si" || command == "sì" || command == "si chiama" || command == "sì chiama" ||
                    command == "confermo" || command == "procedi" || command == "vai"
                ) -> {
                    val number = pendingCallNumber
                    if (!number.isNullOrBlank()) {
                        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED) {
                            runCatching { context.startActivity(Intent(Intent.ACTION_CALL, Uri.parse("tel:" + Uri.encode(number)))) }
                                .onSuccess { status = "CHIAMATA AVVIATA"; pendingCallNumber = null; pendingCallName = null; if (quickLaunch) onExitQuick() }
                                .onFailure { status = "IMPOSSIBILE AVVIARE LA CHIAMATA"; onSpeak("Non riesco ad avviare la chiamata.") }
                        } else {
                            onSpeak("Per effettuare la chiamata, autorizza D.A.I. a usare il telefono.")
                            callPermissionLauncher.launch(Manifest.permission.CALL_PHONE)
                        }
                    }
                }
                pendingCallNumber != null && (
                    command == "annulla la chiamata" ||
                    command.startsWith("annulla la chiamata ") ||
                    command == "non chiamare" || command == "no" || command == "no grazie" || command == "annulla" ||
                    command == "lascia perdere"
                ) -> {
                    pendingCallNumber = null; pendingCallName = null
                    status = "CHIAMATA ANNULLATA"; if (quickLaunch) onSpeakAndFinish("Va bene, non chiamo.") else onSpeak("Va bene, non chiamo.")
                }
                pendingCallNumber != null -> {
                    onSpeakAndThen("Di' avvia la chiamata per confermare oppure annulla la chiamata per annullare.") { startListeningAction?.invoke() }
                    status = "IN ATTESA DI CONFERMA VOCALE · MICROFONO ATTIVO"
                }
                command.startsWith("chiama ") || command.startsWith("chiama il ") || command.startsWith("telefona a ") || command.startsWith("fai una chiamata a ") -> {
                    val target = command.removePrefix("fai una chiamata a ").removePrefix("telefona a ").removePrefix("chiama il ").removePrefix("chiama ").trim()
                    val number = findContactNumber(context, target) ?: target.filter { it.isDigit() || it == '+' }
                    if (number.count { it.isDigit() } >= 5) {
                        pendingCallNumber = number
                        pendingCallName = target
                        status = "IN ATTESA DI CONFERMA VOCALE"
                        onSpeakAndThen("Confermi la chiamata?") { startListeningAction?.invoke() }
                    } else {
                        val error = "Non trovo il numero di $target nei contatti. Prova a dire il numero completo."
                        status = "CONTATTO NON TROVATO"; messages.add(ChatMessage("assistant", error)); onSpeak(error)
                    }
                }
                command == "apri impostazioni" || command == "mostra impostazioni" || command == "impostazioni" -> { draftEndpoint = endpoint; showSettings = true; status = "APERTURA CONFIGURAZIONE CLOUD" }
                command == "silenzio" || command == "ferma voce" || command == "stop voce" -> { onStopSpeech(); status = "SINTESI VOCALE INTERROTTA" }
                command == "aiuto" || command == "quali comandi vocali" -> {
                    val help = "Puoi parlare normalmente con DEMON. Puoi dire: chiama seguito dal nome di un contatto o da un numero; ti chiederò conferma a voce prima di chiamare. Puoi anche dire apri impostazioni oppure silenzio."
                    messages.add(ChatMessage("assistant", help)); if (quickLaunch) onSpeakAndFinish(help) else onSpeak(help)
                }
                else -> {
                    messages.add(ChatMessage("user", question))
                    if (endpoint.isBlank()) {
                        val warning = "Il cervello cloud non è ancora configurato. Apri le impostazioni e inserisci l'indirizzo del server."
                        status = "CERVELLO CLOUD NON CONFIGURATO"; messages.add(ChatMessage("assistant", warning)); if (quickLaunch) onSpeakAndFinish(warning) else onSpeak(warning)
                    } else {
                        busy = true; status = "ELABORAZIONE AI IN CORSO"
                        val history = JSONArray()
                        messages.takeLast(20).forEach { m -> history.put(JSONObject().put("role", m.role).put("content", m.text)) }
                        network.execute {
                            val result = callCloud(endpoint, history)
                            (context as? Activity)?.runOnUiThread {
                                busy = false
                                if (result.first != null) {
                                    val answer = result.first!!
                                    messages.add(ChatMessage("assistant", answer)); status = "ONLINE · MOTORE " + (result.second ?: "CLOUD"); if (quickLaunch) onSpeakAndFinish(answer) else onSpeak(answer)
                                } else {
                                    val error = result.second ?: "Errore di collegamento."
                                    messages.add(ChatMessage("assistant", error)); status = "CONNESSIONE NON DISPONIBILE"; if (quickLaunch) onSpeakAndFinish(error) else onSpeak(error)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    val speechRecognizer = remember(context) {
        if (SpeechRecognizer.isRecognitionAvailable(context)) SpeechRecognizer.createSpeechRecognizer(context) else null
    }
    val latestSubmit by rememberUpdatedState(submitMessage)
    val latestStatus by rememberUpdatedState<(String) -> Unit>({ status = it })
    DisposableEffect(speechRecognizer) {
        val recognizer = speechRecognizer
        if (recognizer != null) {
            recognizer.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) { latestStatus("ASCOLTO ATTIVO · PARLA CON DEAMON") }
                override fun onBeginningOfSpeech() { latestStatus("VOCE RILEVATA") }
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() { latestStatus("ELABORAZIONE VOCALE") }
                override fun onError(error: Int) {
                    if (pendingCallNumber != null && (error == ERROR_NO_MATCH || error == ERROR_SPEECH_TIMEOUT)) {
                        latestStatus("IN ATTESA DI CONFERMA · DI' AVVIA LA CHIAMATA O ANNULLA LA CHIAMATA")
                        startListeningAction?.invoke()
                        return
                    }
                    val message = when (error) {
                        ERROR_NO_MATCH, ERROR_SPEECH_TIMEOUT -> "NON HO CAPITO · TOCCA IL NUCLEO PER RIPROVARE"
                        ERROR_INSUFFICIENT_PERMISSIONS -> "PERMESSO MICROFONO NEGATO"
                        ERROR_NETWORK, ERROR_NETWORK_TIMEOUT -> "RETE NON DISPONIBILE PER IL RICONOSCIMENTO VOCALE"
                        ERROR_RECOGNIZER_BUSY -> "RICONOSCIMENTO OCCUPATO · RIPROVA TRA POCO"
                        ERROR_AUDIO -> "ERRORE MICROFONO"
                        ERROR_CLIENT -> "ASCOLTO INTERROTTO"
                        else -> "ERRORE RICONOSCIMENTO VOCALE ($error)"
                    }
                    latestStatus(message)
                }
                override fun onResults(results: Bundle?) {
                    val spoken = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                    if (!spoken.isNullOrBlank()) latestSubmit(spoken)
                    else if (pendingCallNumber != null) startListeningAction?.invoke()
                    else latestStatus("VOCE NON RICONOSCIUTA · RIPROVA")
                }
                override fun onPartialResults(partialResults: Bundle?) {}
                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
        }
        onDispose { recognizer?.destroy() }
    }
    fun beginListening() {
        if (speechRecognizer == null) {
            status = "RICONOSCIMENTO VOCALE NON DISPONIBILE SU QUESTO DISPOSITIVO"
            return
        }
        val intent = Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL, android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE, "it-IT")
            putExtra(android.speech.RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
        }
        status = "ATTIVAZIONE MICROFONO"
        runCatching { speechRecognizer.startListening(intent) }
            .onFailure { status = "IMPOSSIBILE AVVIARE IL MICROFONO" }
    }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) beginListening() else status = "PERMESSO MICROFONO NEGATO"
    }
    val startListening = {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) beginListening()
        else permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
    }
    startListeningAction = startListening
    LaunchedEffect(quickLaunch) {
        if (quickLaunch) {
            delay(300)
            onSpeakAndThen("Sono DEMON. Dimmi, cosa vuoi fare?") { startListening() }
        }
    }

    MaterialTheme(colorScheme = darkColorScheme(primary = red, secondary = Color(0xFFFF7777), background = dark, surface = Color(0xFF101014))) {
        if (quickLaunch) {
            Box(Modifier.fillMaxSize().background(Color.Transparent))
        } else {
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0xFF09090D), dark, Color(0xFF160609))))) {
            Column(Modifier.fillMaxSize().padding(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Color(0xCC111116)).padding(14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    Column {
                        Text("D.A.I. / DEAMON", color = Color.White, fontWeight = FontWeight.Bold, letterSpacing = 2.sp)
                        Text("NEURAL INTERFACE", color = Color(0xFF92929B), fontSize = 10.sp, letterSpacing = 2.sp)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Column(horizontalAlignment = Alignment.End) {
                            Text("● STATUS: ONLINE", color = Color(0xFF8DFF9A), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            Text("SECURE LINK · CLOUD AI", color = Color(0xFF72C8C8), fontSize = 9.sp)
                            Text("CORE v1.3 · ANDROID", color = Color.LightGray, fontSize = 9.sp)
                        }
                        IconButton(onClick = { draftEndpoint = endpoint; showSettings = true }) {
                            Text("⚙", color = Color.White, fontSize = 23.sp)
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
                Box(Modifier.weight(1f).fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Color(0x66050004)), contentAlignment = Alignment.Center) {
                    Box(Modifier.fillMaxWidth().align(Alignment.Center), contentAlignment = Alignment.Center) {
                        NeuralCore(busy, startListening)
                    }
                    Text(status, modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 18.dp), color = Color(0xFFFF737B), fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
                }
            }
        }
        }
        if (showSettings) {
            AlertDialog(onDismissRequest = { showSettings = false }, title = { Text("CERVELLO CLOUD") },
                text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Inserisci l'indirizzo HTTPS del server DEAMON. Le chiavi AI restano sul cloud.")
                    TextButton(onClick = {
                        val rm = context.getSystemService(RoleManager::class.java)
                        if (rm != null && android.os.Build.VERSION.SDK_INT >= 29 && rm.isRoleAvailable(RoleManager.ROLE_ASSISTANT))
                            context.startActivity(rm.createRequestRoleIntent(RoleManager.ROLE_ASSISTANT))
                        else status = "RUOLO ASSISTENTE NON DISPONIBILE SU QUESTO ANDROID"
                    }) { Text("IMPOSTA D.A.I. COME ASSISTENTE") }
                    TextButton(onClick = { val rm = context.getSystemService(RoleManager::class.java); if (rm != null && rm.isRoleAvailable(RoleManager.ROLE_DIALER)) dialerRoleLauncher.launch(rm.createRequestRoleIntent(RoleManager.ROLE_DIALER)) else status = "RUOLO TELEFONO NON DISPONIBILE" }) { Text("IMPOSTA D.A.I. COME APP TELEFONO") }
                    OutlinedTextField(value = draftEndpoint, onValueChange = { draftEndpoint = it }, label = { Text("URL server HTTPS") }, singleLine = true)
                } },
                confirmButton = { TextButton(onClick = {
                    endpoint = draftEndpoint.trim().removeSuffix("/")
                    prefs.edit().putString("endpoint", endpoint).apply()
                    status = if (endpoint.isBlank()) "CERVELLO CLOUD NON CONFIGURATO" else "INDIRIZZO CLOUD SALVATO"
                    showSettings = false
                }) { Text("SALVA") } },
                dismissButton = { TextButton(onClick = { showSettings = false }) { Text("ANNULLA") } }
            )
        }
    }
}

@Composable
private fun NeuralCore(busy: Boolean, onCoreClick: () -> Unit) {
    val transition = rememberInfiniteTransition(label = "core")
    val rotation by transition.animateFloat(0f, 360f, infiniteRepeatable(tween(18000, easing = LinearEasing)), label = "rotation")
    val pulse by transition.animateFloat(0.82f, 1.08f, infiniteRepeatable(tween(1600), RepeatMode.Reverse), label = "pulse")
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text("DEAMON", color = Color(0xFFFF555D), fontSize = 30.sp, fontWeight = FontWeight.Black, letterSpacing = 8.sp)
        Text(if (busy) "NEURAL PROCESSING" else "ENERGIA", color = Color(0xFFFF6B70), fontSize = 13.sp, fontWeight = FontWeight.Bold, letterSpacing = 4.sp)
        Spacer(Modifier.height(8.dp))
        Canvas(Modifier.fillMaxWidth().height(310.dp).clickable(enabled = !busy, onClick = onCoreClick)) {
            val c = Offset(size.width / 2f, size.height / 2f)
            val radius = size.minDimension * 0.43f
            drawCircle(Brush.radialGradient(listOf(Color(0x66FF252D), Color(0x22A00012), Color.Transparent), c, radius * 1.25f), radius * 1.25f, c)
            for (i in 0..5) {
                val r = radius * (0.36f + i * 0.105f) * pulse
                drawCircle(Color(0x66FF414A), r, c, style = Stroke(width = if (i == 5) 3.dp.toPx() else 1.dp.toPx()))
            }
            drawCircle(Color(0xFFFF565D), radius * 0.24f * pulse, c, style = Stroke(width = 3.dp.toPx()))
            drawCircle(Brush.radialGradient(listOf(Color(0xFFFFB0B0), Color(0xFFEC1B29), Color(0xFF370006)), c, radius * 0.22f), radius * 0.19f * pulse, c)
            for (i in 0 until 48) {
                val a = Math.toRadians((i * 7.5 + rotation).toDouble())
                val inner = radius * if (i % 4 == 0) 0.72f else 0.82f
                val outer = radius * if (i % 4 == 0) 0.94f else 0.88f
                val p1 = Offset(c.x + cos(a).toFloat() * inner, c.y + sin(a).toFloat() * inner)
                val p2 = Offset(c.x + cos(a).toFloat() * outer, c.y + sin(a).toFloat() * outer)
                drawLine(if (i % 4 == 0) red else Color(0xFF8C151D), p1, p2, strokeWidth = if (i % 4 == 0) 3.dp.toPx() else 1.dp.toPx())
            }
            drawArc(Color(0xFFFF3B45), rotation, 105f, false, Offset(c.x - radius, c.y - radius), androidx.compose.ui.geometry.Size(radius * 2, radius * 2), style = Stroke(width = 5.dp.toPx()))
            drawArc(Color(0x99FF9A9E), -rotation * 1.4f, 65f, false, Offset(c.x - radius * 0.78f, c.y - radius * 0.78f), androidx.compose.ui.geometry.Size(radius * 1.56f, radius * 1.56f), style = Stroke(width = 2.dp.toPx()))
        }
        Text("POTENZA: ${if (busy) "IN ELABORAZIONE" else "STABILE"}", color = Color(0xFFFF858A), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        Text("NUCLEO: ${if (busy) "ATTIVO" else "IN ATTESA"}", color = Color(0xFFFF858A), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
    }
}

private fun findContactNumber(context: android.content.Context, target: String): String? {
    if (target.isBlank()) return null
    if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return null
    val projection = arrayOf(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER)
    return runCatching {
        context.contentResolver.query(ContactsContract.CommonDataKinds.Phone.CONTENT_URI, projection, null, null,
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " COLLATE NOCASE ASC"
        )?.use { cursor ->
            val nameIndex = cursor.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
            val numberIndex = cursor.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Phone.NUMBER)
            while (cursor.moveToNext()) {
                if (cursor.getString(nameIndex).trim().equals(target.trim(), ignoreCase = true))
                    return@runCatching cursor.getString(numberIndex)
            }
            null
        }
    }.getOrNull()
}

private fun callCloud(endpoint: String, history: JSONArray): Pair<String?, String?> {
    var connection: HttpURLConnection? = null
    return try {
        val url = if (endpoint.endsWith("/chat")) endpoint else "$endpoint/chat"
        connection = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"; connectTimeout = 20000; readTimeout = 60000; doOutput = true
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
