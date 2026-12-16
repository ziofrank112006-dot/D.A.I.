package it.deamon.dai
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.Manifest
import android.os.Build
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.RecognitionListener
import android.telecom.Call
import android.telecom.InCallService
import android.telecom.TelecomManager
import android.provider.ContactsContract
import android.view.Gravity
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.EditText
import android.text.InputType
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale

object DeamonCallState {
 @Volatile var call: Call? = null
 @Volatile var caller: String = "Numero sconosciuto"
}
class DeamonInCallService : InCallService() {
 override fun onCallAdded(call: Call) {
  super.onCallAdded(call)
  DeamonCallState.call = call
  DeamonCallState.caller = resolveCaller(this, call.details.handle?.schemeSpecificPart.orEmpty())
  call.registerCallback(object : Call.Callback() {
   override fun onStateChanged(call: Call, state: Int) {
    if (state == Call.STATE_DISCONNECTED) { DeamonCallState.call = null; CallScreenActivity.closeScreen() } else { CallScreenActivity.updateCallState(state) }
   }
  })
  if (call.state == Call.STATE_RINGING) {
   showIncomingCall(call)
  } else {
   showOngoingCall()
  }
 }
 override fun onCallRemoved(call: Call) {
  if (DeamonCallState.call === call) DeamonCallState.call = null
  CallScreenActivity.closeScreen()
  (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(INCOMING_CALL_NOTIFICATION)
  super.onCallRemoved(call)
 }
}
private const val INCOMING_CALL_CHANNEL = "deamon_incoming_calls"
private const val INCOMING_CALL_NOTIFICATION = 4107

private fun InCallService.showOngoingCall() {
 val screenIntent = Intent(this, CallScreenActivity::class.java)
  .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
 runCatching { startActivity(screenIntent) }
}
private fun InCallService.showIncomingCall(call: Call) {
 val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
 if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
  manager.createNotificationChannel(NotificationChannel(INCOMING_CALL_CHANNEL, "Chiamate in arrivo", NotificationManager.IMPORTANCE_HIGH).apply {
   description = "Avvisi per le chiamate telefoniche in arrivo"
   lockscreenVisibility = Notification.VISIBILITY_PUBLIC
  })
 }
 val screenIntent = Intent(this, CallScreenActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
 val pending = PendingIntent.getActivity(this, INCOMING_CALL_NOTIFICATION, screenIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
 val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) Notification.Builder(this, INCOMING_CALL_CHANNEL) else Notification.Builder(this)
 val notification = builder.setSmallIcon(android.R.drawable.sym_call_incoming)
  .setContentTitle("DEMON · Chiamata in arrivo")
  .setContentText(DeamonCallState.caller)
  .setCategory(Notification.CATEGORY_CALL)
  .setPriority(Notification.PRIORITY_MAX)
  .setVisibility(Notification.VISIBILITY_PUBLIC)
  .setOngoing(true)
  .setAutoCancel(false)
  .setFullScreenIntent(pending, true)
  .setContentIntent(pending)
  .build()
 manager.notify(INCOMING_CALL_NOTIFICATION, notification)
 runCatching { startActivity(screenIntent) }
}
private fun resolveCaller(context: Context, number: String): String {
 if (number.isBlank()) return "Numero sconosciuto"
 return try {
  val uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number))
  context.contentResolver.query(uri, arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME), null, null, null)?.use {
   if (it.moveToFirst()) it.getString(0)?.takeIf { n -> n.isNotBlank() } ?: number else number
  } ?: number
 } catch (_: Exception) { number }
}
class CallScreenActivity : Activity(), TextToSpeech.OnInitListener {
 private var tts: TextToSpeech? = null
 private var recognizer: SpeechRecognizer? = null
 private lateinit var status: TextView
 private var promptDone = false
 override fun onCreate(savedInstanceState: Bundle?) {
  super.onCreate(savedInstanceState)
  window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
  if (android.os.Build.VERSION.SDK_INT >= 27) setShowWhenLocked(true)
  val root = LinearLayout(this).apply { orientation=LinearLayout.VERTICAL; gravity=Gravity.CENTER; setPadding(28,36,28,36); setBackgroundColor(0xFF09090D.toInt()) }
  val ringing = DeamonCallState.call?.state == Call.STATE_RINGING
  root.addView(TextView(this).apply { text=if(ringing) "D.A.I. · CHIAMATA IN ARRIVO" else "D.A.I. · CHIAMATA IN CORSO"; textSize=20f; setTextColor(0xFFFF555D.toInt()); gravity=Gravity.CENTER })
  root.addView(TextView(this).apply { text=DeamonCallState.caller; textSize=28f; setTextColor(-1); gravity=Gravity.CENTER })
  status=TextView(this).apply { text=if(ringing) "Vuoi accettare o rifiutare?" else "CHIAMATA ATTIVA"; textSize=18f; setTextColor(0xFFFF7777.toInt()); gravity=Gravity.CENTER }
  root.addView(status)
  if (ringing) {
   root.addView(button("ACCETTA") { answer() })
   root.addView(button("RIFIUTA") { reject() })
  }
  root.addView(button("ASCOLTA COMANDO VOCALE") { listen() })
  root.addView(button("TERMINA CHIAMATA") { endCall() })
  setContentView(root)
  tts=TextToSpeech(this,this)
 }
 private fun button(label:String, action:()->Unit)=Button(this).apply { text=label; setOnClickListener { action() }; layoutParams=LinearLayout.LayoutParams(-1,-2).apply { topMargin=12 } }
 override fun onInit(result:Int) {
  if(result==TextToSpeech.SUCCESS) {
   tts?.language=Locale.ITALIAN; tts?.setPitch(0.82f); tts?.setSpeechRate(0.95f)
   if(!promptDone) {
    promptDone=true
    tts?.setOnUtteranceProgressListener(object:UtteranceProgressListener() {
     override fun onStart(id:String?) {}
     override fun onDone(id:String?) { if(id=="incoming_call" || id=="ongoing_call") runOnUiThread { listen() } }
     override fun onError(id:String?) { if(id=="incoming_call" || id=="ongoing_call") runOnUiThread { listen() } }
    })
    if (DeamonCallState.call?.state == Call.STATE_RINGING) {
     tts?.speak("Ti sta chiamando "+DeamonCallState.caller+". Vuoi accettare o rifiutare?",TextToSpeech.QUEUE_FLUSH,null,"incoming_call")
    } else {
     tts?.speak("Chiamata in corso. Per terminare dì: DEMON, termina la chiamata.",TextToSpeech.QUEUE_FLUSH,null,"ongoing_call")
    }
   }
  }
 }
 private fun listen() {
  if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
   status.text = "Autorizza il microfono per rispondere a voce"
   requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 4108)
   return
  }
  if (Build.VERSION.SDK_INT < 31 || !SpeechRecognizer.isOnDeviceRecognitionAvailable(this)) {
   status.text="Riconoscimento vocale offline non disponibile"
   return
  }
  recognizer?.destroy()
  recognizer=SpeechRecognizer.createOnDeviceSpeechRecognizer(this).also { sr ->
   sr.setRecognitionListener(object:RecognitionListener {
    override fun onReadyForSpeech(params:Bundle?) { status.text="Ti ascolto: accetta o rifiuta" }
    override fun onBeginningOfSpeech() {}
    override fun onRmsChanged(rmsdB:Float) {}
    override fun onBufferReceived(buffer:ByteArray?) {}
    override fun onEndOfSpeech() { status.text="Controllo comando..." }
    override fun onError(error:Int) { status.text="Non ho capito. Riprova o usa i pulsanti." }
    override fun onResults(results:Bundle?) {
     val said=results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.lowercase(Locale.ITALIAN).orEmpty()
     when {
      said.contains("stacca") || said.contains("riaggancia") || said.contains("termina") || said.contains("chiudi chiamata") -> endCall()
      said.contains("accetta") || said.contains("rispondi") -> answer()
      said.contains("rifiuta") -> reject()
      else -> status.text=if(DeamonCallState.call?.state == Call.STATE_RINGING) "Di' accetta oppure rifiuta." else "Di' stacca o riaggancia per terminare."
     }
    }
    override fun onPartialResults(partialResults:Bundle?) {}
    override fun onEvent(eventType:Int,params:Bundle?) {}
   })
   sr.startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply { putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL,RecognizerIntent.LANGUAGE_MODEL_FREE_FORM); putExtra(RecognizerIntent.EXTRA_LANGUAGE,"it-IT"); putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE,true) })
  }
 }
 private fun answer() {
  DeamonCallState.call?.answer(android.telecom.VideoProfile.STATE_AUDIO_ONLY)
  status.text="CHIAMATA IN CORSO"
  tts?.speak("Chiamata attiva. Per terminare dì: DEMON, termina la chiamata.",TextToSpeech.QUEUE_FLUSH,null,"ongoing_call")
 }
 private fun reject() { DeamonCallState.call?.reject(false,null); finish() }
 private fun endCall() { DeamonCallState.call?.disconnect(); finish() }
 override fun onRequestPermissionsResult(requestCode:Int, permissions:Array<out String>, grantResults:IntArray) {
  super.onRequestPermissionsResult(requestCode, permissions, grantResults)
  if (requestCode == 4108) {
   if (grantResults.isNotEmpty() && grantResults[0] == android.content.pm.PackageManager.PERMISSION_GRANTED) listen()
   else status.text = "Microfono non autorizzato: usa i pulsanti"
  }
 }
 override fun onDestroy() { recognizer?.destroy(); tts?.stop(); tts?.shutdown(); current=null; super.onDestroy() }
 companion object {
  @Volatile private var current:CallScreenActivity?=null
  fun closeScreen() { current?.runOnUiThread { current?.finish() } }
  fun updateCallState(state:Int) { current?.runOnUiThread { if(state==Call.STATE_ACTIVE) current?.status?.text="CHIAMATA IN CORSO"; if(state==Call.STATE_RINGING) current?.status?.text="CHIAMATA IN ARRIVO" } }
 }
 override fun onStart() { super.onStart(); current=this }
}
class DialerActivity : Activity() {
 override fun onCreate(savedInstanceState:Bundle?) {
  super.onCreate(savedInstanceState)
  val number=intent.data?.schemeSpecificPart.orEmpty()
  val field=EditText(this).apply { inputType=InputType.TYPE_CLASS_PHONE; setText(number); textSize=24f }
  val call=Button(this).apply { text="CHIAMA"; setOnClickListener { (getSystemService(TELECOM_SERVICE) as TelecomManager).placeCall(Uri.fromParts("tel",field.text.toString(),null),Bundle()); finish() } }
  setContentView(LinearLayout(this).apply { orientation=LinearLayout.VERTICAL; gravity=Gravity.CENTER; setPadding(24,24,24,24); addView(TextView(this@DialerActivity).apply { text="D.A.I. · TELEFONO"; textSize=22f }); addView(field); addView(call) })
 }
}