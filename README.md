# D.A.I. – DEAMON

Assistente Android con **corpo sul telefono** e **cervello AI nel cloud**.

## Architettura
- Android: interfaccia chat, riconoscimento vocale tramite il servizio vocale del dispositivo, sintesi vocale Android e futura esecuzione locale di azioni autorizzate.
- Cloudflare Worker: gateway cloud che interroga i provider in sequenza, uno alla volta.
- Provider predisposti: Gemini, Groq e OpenRouter. Se un provider fallisce (quota esaurita, servizio non disponibile o chiave non configurata), il gateway prova il successivo.
- Le chiavi API restano nei segreti del cloud e non vengono inserite nell'app o nel repository.
- La cronologia recente viene inviata al gateway per mantenere il contesto tra i provider.

## Pubblicazione del gateway
Serve un account Cloudflare e Wrangler. Il piano gratuito ha limiti e condizioni variabili: non garantisce uso illimitato o disponibilità continua.

1. Dalla cartella `cloudflare-worker`, pubblicare il Worker con Wrangler.
2. Configurare i segreti del Worker: `GEMINI_API_KEY`, `GROQ_API_KEY`, `OPENROUTER_API_KEY`.
3. Verificare `https://<worker>.workers.dev/health`.
4. Nell'app D.A.I., aprire Impostazioni e inserire `https://<worker>.workers.dev`.

## Build APK
GitHub Actions compila l'APK debug e la rende disponibile come artifact `DAI-debug-apk`.

## Stato
Implementata la base Android con chat, riconoscimento vocale, lettura vocale e client del gateway cloud. Implementato il gateway multi-provider in sequenza. L'AI diventa operativa dopo la pubblicazione del Worker e la configurazione dei segreti dei provider. Le azioni Android avanzate (chiamate, WhatsApp, sveglie e automazioni) richiedono implementazioni e autorizzazioni separate.
