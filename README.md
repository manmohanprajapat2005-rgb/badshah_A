# BADSHAH AI (Android, Kotlin + Jetpack Compose)

## APK kaise banayein
**A) Android Studio (PC):** File > Open > is folder ko kholo > sync hone do > Build > Build APK(s).
APK: app/build/outputs/apk/debug/app-debug.apk -> phone mein copy karke install karo.

**B) PC nahi hai?** Is folder ko GitHub repo mein upload karo. Actions tab > "Build APK" > Run workflow.
Khatam hone par "BadshahAI-debug-apk" artifact download karo.

## Phone par pehli baar
1. App kholo > Setup card mein sab Allow karo.
2. Settings mein apna naam daalo.
3. Assistant service ON karo (mic notification dikhegi).
4. OPPO: Battery optimisation hatao, Auto-start ON, "Display pop-ups while running in background" ON.

## Gemini
Settings > Online brain mein SIRF API key paste karo, phir "Key test karo" dabao (sahi hai ya Google ne kya error diya, seedha dikhega).
Model ka naam kuch nahi dalna: Badshah Google se available models ki list maangta hai aur sabse naya chalne wala Flash model khud chunta hai
(purane naam jaise gemini-2.0-flash band ho chuke hain, gemini-2.5-flash naye keys par 404 deta hai).
Offline commands ko bypass karke seedha Gemini se poochne ke liye bolo: "Gemini, <sawal>".

## Naye features (v1.1)
- Incoming call par caller ka naam bolta hai (Call screening role zaroori).
- "Tumhara developer kaun hai?" -> "Mujhe Manmohan sir ne develop kiya hai, aur mera dimag Gemini ki API key hai."
- "X ko message bhejo ki ..." -> WhatsApp chat khulti hai aur Send khud dabta hai (Accessibility ON karo). Message sirf wahi jaata hai jo "ki" ke baad bola.
- "X ko call karo" -> default SIM 1. "SIM 2 se call karo" bolne par SIM 2.
- "<gaana> bajao" -> pehle phone ke downloaded gaane, nahi mile to YouTube par seedha play. "YouTube pe <gaana> bajao" -> seedha YouTube.
- Badshah KABHI call nahi uthata. Call miss ho to bolta hai, History mein save karta hai, aur (optional) caller ko SMS bhejta hai ki WhatsApp par voice message bhej do (Settings > Calls).
- "X ko WhatsApp call karo" / "X ko WhatsApp video call karo" -> seedha WhatsApp call. WhatsApp par incoming/missed call ka naam bhi bolta hai.
- Battery 20/10/5% aur full hone par apne aap bolta hai (Assistant service ON ho tab).
- WhatsApp message padhne ke 2 second baad mic khulta hai: reply boliye (turant bhej deta hai) ya chup rahiye.
- Male voice: Settings > "Agli male voice try karo" se voice chuniye, pitch slider se gehrai.

## v1.3 changes
- Gemini: hardcoded purane model names hataye, models.list se auto-select, key test button, key saaf karne ka behtar logic.
- Music: "gaana bajao" -> phone ke gaane default music player mein (shuffle). "<naam> bajao" -> phone mein dhundta hai.
  "agla gaana / gaana badlo / dusra gaana", "pichla gaana", "gaana band karo / music stop" ab sach mein music rokte hain.
  Settings > Music mein "phone mein na mile to YouTube" ON/OFF.
- WhatsApp safety:
  - Reply / message bhejne se pehle poochna ab DEFAULT ON hai (pehle aas-paas ki awaaz seedha bhej di jaati thi).
  - "nahi, mat bhejo" ab sahi se cancel hota hai (pehle "bhejo" shabd ki wajah se bhej deta tha).
  - Reply sirf usi insaan ko jata hai jiska message padha tha; beech mein naya message aaye to cancel. Group message reply-target nahi banta.
  - Apna bheja hua reply notification mein dubara "naya message" bankar padha nahi jaata (isse mic baar-baar khulta tha).
  - Backup / WhatsApp Web / progress jaise ongoing notification ab padhe nahi jaate.
  - Auto-send ab tabhi Send dabata hai jab message box mein bilkul wahi text ho jo aapne bola; Home sirf tab dabta hai jab WhatsApp aage ho.
  - Padhe hue WhatsApp message chat history aur Gemini ko nahi jaate.
- Missed call watcher: ring der se shuru ho to bhi kaam karta hai; busy mode mein caller ko do SMS nahi jaate.
