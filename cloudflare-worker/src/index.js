const SYSTEM_PROMPT = "Sei DEAMON, l'assistente personale dell'app D.A.I. Rispondi in italiano, in modo utile, chiaro e naturale. Mantieni continuità con la cronologia. Non affermare di aver eseguito azioni sul telefono: puoi solo proporle; l'app locale eseguirà in futuro le azioni autorizzate.";

export default {
  async fetch(request, env) {
    const cors = { "Access-Control-Allow-Origin": "*", "Access-Control-Allow-Methods": "POST, GET, OPTIONS", "Access-Control-Allow-Headers": "Content-Type" };
    if (request.method === "OPTIONS") return new Response(null, { headers: cors });
    const url = new URL(request.url);
    if (request.method === "GET" && url.pathname === "/health") return Response.json({ ok: true, service: "DEAMON cloud gateway" }, { headers: cors });
    if (request.method !== "POST" || url.pathname !== "/chat") return Response.json({ error: "Not found" }, { status: 404, headers: cors });
    let body;
    try { body = await request.json(); } catch { return Response.json({ error: "JSON non valido" }, { status: 400, headers: cors }); }
    const messages = Array.isArray(body.messages) ? body.messages.slice(-20) : [];
    if (!messages.length) return Response.json({ error: "Cronologia vuota" }, { status: 400, headers: cors });

    const providers = [
      { name: "Gemini", run: () => askGemini(env.GEMINI_API_KEY, messages) },
      { name: "Groq", run: () => askCompatible("https://api.groq.com/openai/v1/chat/completions", env.GROQ_API_KEY, env.GROQ_MODEL || "llama-3.3-70b-versatile", messages) },
      { name: "OpenRouter", run: () => askCompatible("https://openrouter.ai/api/v1/chat/completions", env.OPENROUTER_API_KEY, env.OPENROUTER_MODEL || "meta-llama/llama-3.3-70b-instruct:free", messages) }
    ];
    const failures = [];
    for (const provider of providers) {
      try {
        const reply = await provider.run();
        if (reply) return Response.json({ reply, provider: provider.name }, { headers: cors });
      } catch (error) {
        failures.push(provider.name + ": " + String(error.message || error).slice(0, 160));
      }
    }
    return Response.json({ error: "Tutti i motori AI configurati non sono disponibili o hanno esaurito la quota gratuita.", details: failures }, { status: 503, headers: cors });
  }
};

async function askGemini(key, messages) {
  if (!key) throw new Error("Chiave Gemini non configurata");
  const contents = messages.filter(m => m.role !== "system").map(m => ({
    role: m.role === "assistant" ? "model" : "user",
    parts: [{ text: String(m.content || "") }]
  }));
  const response = await fetch("https://generativelanguage.googleapis.com/v1beta/models/gemini-2.0-flash:generateContent?key=" + encodeURIComponent(key), {
    method: "POST", headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ systemInstruction: { parts: [{ text: SYSTEM_PROMPT }] }, contents, generationConfig: { temperature: 0.7, maxOutputTokens: 1200 } })
  });
  const data = await response.json();
  if (!response.ok) throw new Error(data.error?.message || "Gemini HTTP " + response.status);
  const answer = data.candidates?.[0]?.content?.parts?.map(p => p.text || "").join("").trim();
  if (!answer) throw new Error("Gemini non ha restituito testo");
  return answer;
}

async function askCompatible(url, key, model, messages) {
  if (!key) throw new Error("Chiave non configurata");
  const response = await fetch(url, {
    method: "POST",
    headers: { "Authorization": "Bearer " + key, "Content-Type": "application/json" },
    body: JSON.stringify({
      model,
      messages: [{ role: "system", content: SYSTEM_PROMPT }, ...messages.map(m => ({ role: m.role === "assistant" ? "assistant" : "user", content: String(m.content || "") }))],
      temperature: 0.7, max_tokens: 1200
    })
  });
  const data = await response.json();
  if (!response.ok) throw new Error(data.error?.message || "Provider HTTP " + response.status);
  const answer = data.choices?.[0]?.message?.content?.trim();
  if (!answer) throw new Error("Il provider non ha restituito testo");
  return answer;
}
