package it.deamon.dai

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.ContactsContract
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import java.util.Locale

private val demonRed = Color(0xFFFF3945)
private data class PendingAction(val kind: String, val value: String, val label: String)

class MainActivity : ComponentActivity() {
    private var tts: TextToSpeech? = null
    private var afterSpeech: (() -> Unit)? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val quick = intent?.action == Intent.ACTION_ASSIST ||
            intent?.action == "android.intent.action.VOICE_COMMAND"
        tts = TextToSpeech(this) { result ->
            if (result == TextToSpeech.SUCCESS) {
                tts?.language = Locale.ITALIAN
                tts?.setPitch(0.82f)
                tts?.setSpeechRate(1.05f)
                tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {}
                    override fun onDone(utteranceId: String?) {
                        if (utteranceId == "dai_prompt") runOnUiThread {
                            val action = afterSpeech
                            afterSpeech = null
                            action?.invoke()
                        }
                    }
                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        if (utteranceId == "dai_prompt") runOnUiThread {
                            val action = afterSpeech
                            afterSpeech = null
                            action?.invoke()
                        }
                    }
                })
            }
        }
        setContent {
            DeamonApp(
                quickLaunch = quick,
                onSpeak = { speak(it) },
                onSpeakAndListen = { text, next -> speakThenListen(text, next) },
                onExit = { finish() }
            )
        }
    }

    private fun speak(text: String) {
        tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "dai_reply")
    }

    private fun speakThenListen(text: String, next: (() -> Unit)? = null) {
        afterSpeech = next
        val engine = tts
        if (engine == null) {
            afterSpeech = null
            next?.invoke()
        } else {
            engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, "dai_prompt")
        }
    }

    override fun onDestroy() {
        afterSpeech = null
        tts?.stop()
        tts?.shutdown()
        super.onDestroy()
    }
}

@Composable
private fun DeamonApp(
    quickLaunch: Boolean,
    onSpeak: (String) -> Unit,
    onSpeakAndListen: (String, () -> Unit) -> Unit,
    onExit: () -> Unit
) {
    val context = LocalContext.current
    var status by remember { mutableStateOf("PRONTO") }
    var pending by remember { mutableStateOf<PendingAction?>(null) }
    var listening by remember { mutableStateOf(false) }
    var recognizer by remember { mutableStateOf<SpeechRecognizer?>(null) }

    fun startRecognition() {
        val sr = recognizer
        if (sr == null) {
            status = "RICONOSCIMENTO OFFLINE NON DISPONIBILE"
            onSpeak("Riconoscimento vocale offline non disponibile.")
            return
        }
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            status = "AUTORIZZA IL MICROFONO"
            return
        }
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "it-IT")
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
        }
        runCatching { sr.startListening(intent); listening = true; status = "TI ASCOLTO" }
            .onFailure { listening = false; status = "MICROFONO NON DISPONIBILE" }
    }

    val latestStart by rememberUpdatedState { startRecognition() }
    val latestStatus by rememberUpdatedState<(String) -> Unit>({ status = it })
    val latestPending by rememberUpdatedState(pending)
    val latestOnSpeak by rememberUpdatedState(onSpeak)
    val latestOnExit by rememberUpdatedState(onExit)

    val micPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) onSpeakAndListen("Cosa posso fare?") { startRecognition() }
        else status = "PERMESSO MICROFONO NEGATO"
    }
    val contactsPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    val callPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val action = pending
        if (granted && action?.kind == "call") {
            runCatching {
                context.startActivity(Intent(Intent.ACTION_CALL, Uri.parse("tel:" + Uri.encode(action.value))))
            }.onSuccess { status = "CHIAMATA AVVIATA"; pending = null; if (quickLaunch) onExit() }
                .onFailure { status = "ERRORE DURANTE LA CHIAMATA"; onSpeak("Non riesco ad avviare la chiamata.") }
        } else if (!granted) {
            status = "CHIAMATA NON AUTORIZZATA"
            pending = null
        }
    }

    fun findNumber(target: String): String? {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return null
        val uri = ContactsContract.CommonDataKinds.Phone.CONTENT_URI
        val projection = arrayOf(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER)
        return runCatching {
            context.contentResolver.query(uri, projection, null, null, null)?.use { cursor ->
                val ni = cursor.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                val pi = cursor.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Phone.NUMBER)
                while (cursor.moveToNext()) {
                    if (cursor.getString(ni).equals(target, ignoreCase = true)) return@use cursor.getString(pi)
                }
                null
            }
        }.getOrNull()
    }

    fun findApp(target: String): Pair<String, String>? {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return context.packageManager.queryIntentActivities(intent, 0).firstOrNull {
            it.loadLabel(context.packageManager).toString().contains(target, ignoreCase = true)
        }?.let { it.activityInfo.packageName to it.loadLabel(context.packageManager).toString() }
    }

    fun executePending(action: PendingAction) {
        when (action.kind) {
            "call" -> {
                if (ContextCompat.checkSelfPermission(context, Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED) {
                    runCatching { context.startActivity(Intent(Intent.ACTION_CALL, Uri.parse("tel:" + Uri.encode(action.value)))) }
                        .onSuccess { status = "CHIAMATA AVVIATA"; pending = null; if (quickLaunch) onExit() }
                        .onFailure { status = "ERRORE CHIAMATA"; onSpeak("Non riesco ad avviare la chiamata.") }
                } else callPermission.launch(Manifest.permission.CALL_PHONE)
            }
            "app" -> {
                val launch = context.packageManager.getLaunchIntentForPackage(action.value)
                if (launch != null) {
                    runCatching { context.startActivity(launch) }
                        .onSuccess { status = "APPLICAZIONE APERTA"; pending = null; if (quickLaunch) onExit() }
                        .onFailure { status = "NON RIESCO AD APRIRE L'APPLICAZIONE" }
                } else {
                    status = "APPLICAZIONE NON TROVATA"
                    pending = null
                }
            }
        }
    }

    val latestSubmit by rememberUpdatedState<(String) -> Unit>({ spoken ->
        val command = spoken.lowercase(Locale.ITALIAN).replace("’", "'")
            .replace(Regex("[^\\p{L}\\p{N}+ ]"), " ").replace(Regex("\\s+"), " ").trim()
        val waiting = pending
        if (waiting != null) {
            when (command) {
                "si procedi", "sì procedi" -> {
                    status = "ESEGUO"
                    executePending(waiting)
                }
                "non procedere" -> {
                    pending = null
                    status = "AZIONE ANNULLATA"
                    if (quickLaunch) { onSpeak("Annullato."); onExit() } else onSpeak("Va bene, annullato.")
                }
                else -> {
                    status = "CONFERMA NON RICONOSCIUTA"
                    onSpeakAndListen("Di' sì, procedi oppure non procedere.") { latestStart() }
                }
            }
            return@rememberUpdatedState
        }

        when {
            command.startsWith("chiama ") || command.startsWith("telefona a ") -> {
                val target = command.removePrefix("telefona a ").removePrefix("chiama ").trim()
                val directNumber = target.filter { it.isDigit() || it == '+' }
                val hasContactsPermission = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED
                val number = if (directNumber.count { it.isDigit() } >= 5) directNumber else if (hasContactsPermission) findNumber(target) else null
                if (number == null && !hasContactsPermission && directNumber.count { it.isDigit() } < 5) {
                    status = "AUTORIZZA RUBRICA"
                    onSpeak("Per chiamare un contatto devo accedere alla rubrica. Autorizza il permesso e ripeti il comando.")
                    contactsPermission.launch(Manifest.permission.READ_CONTACTS)
                } else if (number != null && number.count { it.isDigit() } >= 5) {
                    pending = PendingAction("call", number, target)
                    status = "IN ATTESA DI CONFERMA"
                    onSpeakAndListen("Confermi? Di' sì, procedi oppure non procedere.") { latestStart() }
                } else {
                    status = "CONTATTO NON TROVATO"
                    onSpeak("Non trovo il contatto. Controlla il nome nella rubrica.")
                    if (quickLaunch) onExit()
                }
            }
            command.startsWith("apri ") || command.startsWith("avvia ") -> {
                val target = command.removePrefix("apri ").removePrefix("avvia ").trim()
                val app = findApp(target)
                if (app != null) {
                    pending = PendingAction("app", app.first, app.second)
                    status = "IN ATTESA DI CONFERMA"
                    onSpeakAndListen("Confermi? Di' sì, procedi oppure non procedere.") { latestStart() }
                } else {
                    status = "APPLICAZIONE NON TROVATA"
                    onSpeak("Non trovo questa applicazione.")
                    if (quickLaunch) onExit()
                }
            }
            else -> {
                status = "COMANDO NON RICONOSCIUTO"
                onSpeak("Per ora posso chiamare un contatto oppure aprire un'applicazione.")
                if (quickLaunch) onExit()
            }
        }
    })

    DisposableEffect(Unit) {
        val sr = if (Build.VERSION.SDK_INT >= 31 && SpeechRecognizer.isOnDeviceRecognitionAvailable(context)) {
            SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
        } else null
        recognizer = sr
        sr?.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) { latestStatus("TI ASCOLTO") }
            override fun onBeginningOfSpeech() { latestStatus("VOCE RILEVATA") }
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() { latestStatus("ELABORO IL COMANDO") }
            override fun onError(error: Int) {
                listening = false
                latestStatus(if (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) "NON HO CAPITO · RIPROVA" else "ERRORE MICROFONO OFFLINE")
            }
            override fun onResults(results: Bundle?) {
                listening = false
                val result = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                if (!result.isNullOrBlank()) latestSubmit(result) else latestStatus("NON HO CAPITO")
            }
            override fun onPartialResults(partialResults: Bundle?) {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        onDispose { sr?.destroy(); recognizer = null }
    }

    LaunchedEffect(Unit) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            onSpeakAndListen("Cosa posso fare?") { startRecognition() }
        } else {
            micPermission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    MaterialTheme(colorScheme = darkColorScheme(primary = demonRed, background = Color(0xFF09090D), surface = Color(0xFF17171D))) {
        if (quickLaunch) {
            Box(Modifier.fillMaxSize().background(Color(0xE609090D)), contentAlignment = Alignment.Center) {
                Column(
                    Modifier.padding(24.dp).background(Color(0xFF17171D), RoundedCornerShape(28.dp)).padding(horizontal = 34.dp, vertical = 30.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Box(Modifier.size(76.dp).background(demonRed, CircleShape), contentAlignment = Alignment.Center) {
                        Text("D", color = Color.White, fontSize = 42.sp, fontWeight = FontWeight.Black)
                    }
                    Spacer(Modifier.height(12.dp))
                    Text("D.A.I.", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                    Text("DEMON", color = demonRed, fontSize = 12.sp, letterSpacing = 3.sp)
                    Spacer(Modifier.height(12.dp))
                    Text(if (listening) "MICROFONO ATTIVO" else status, color = Color.White, fontSize = 12.sp)
                }
            }
        } else {
            Surface(Modifier.fillMaxSize(), color = Color(0xFF09090D)) {
                Column(Modifier.fillMaxSize().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                    Box(Modifier.size(100.dp).background(demonRed, CircleShape), contentAlignment = Alignment.Center) {
                        Text("D", color = Color.White, fontSize = 56.sp, fontWeight = FontWeight.Black)
                    }
                    Spacer(Modifier.height(14.dp))
                    Text("D.A.I. · DEMON", color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                    Text("ASSISTENTE LOCALE", color = demonRed, fontSize = 12.sp, letterSpacing = 2.sp)
                    Spacer(Modifier.height(24.dp))
                    Text(status, color = Color.White)
                    Spacer(Modifier.height(18.dp))
                    Spacer(Modifier.height(8.dp))
                    TextButton(onClick = {
                        val rm = context.getSystemService(android.app.role.RoleManager::class.java)
                        if (Build.VERSION.SDK_INT >= 29 && rm != null && rm.isRoleAvailable(android.app.role.RoleManager.ROLE_ASSISTANT))
                            context.startActivity(rm.createRequestRoleIntent(android.app.role.RoleManager.ROLE_ASSISTANT))
                    }) { Text("IMPOSTA COME ASSISTENTE") }
                    TextButton(onClick = {
                        val rm = context.getSystemService(android.app.role.RoleManager::class.java)
                        if (Build.VERSION.SDK_INT >= 29 && rm != null && rm.isRoleAvailable(android.app.role.RoleManager.ROLE_DIALER))
                            context.startActivity(rm.createRequestRoleIntent(android.app.role.RoleManager.ROLE_DIALER))
                    }) { Text("IMPOSTA COME APP TELEFONO") }
                }
            }
        }
    }
}
