package com.darkz94.talktype

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private var micGranted by mutableStateOf(false)
    private var serviceOn by mutableStateOf(false)
    private var btGranted by mutableStateOf(true)
    private var resumeTick by mutableStateOf(0)

    private val micLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { micGranted = it }

    private val btLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { btGranted = it }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val prefs = Prefs(this)
        setContent {
            TalkTypeTheme {
                SettingsScreen(
                    prefs = prefs,
                    micGranted = micGranted,
                    serviceOn = serviceOn,
                    btGranted = btGranted,
                    resumeTick = resumeTick,
                    onGrantBt = {
                        if (Build.VERSION.SDK_INT >= 31) btLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT)
                    },
                    onGrantMic = { micLauncher.launch(Manifest.permission.RECORD_AUDIO) },
                    onOpenAccessibility = {
                        startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                    },
                    onOpenAppInfo = {
                        startActivity(
                            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))
                        )
                    },
                    onOpenUrl = { url -> startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) },
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        micGranted = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        serviceOn = isServiceEnabled()
        resumeTick++
        btGranted = Build.VERSION.SDK_INT < 31 ||
            checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
    }

    private fun isServiceEnabled(): Boolean {
        val enabled = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            ?: return false
        val me = ComponentName(this, TalkTypeService::class.java)
        return enabled.split(':').any { ComponentName.unflattenFromString(it) == me }
    }
}

@Composable
fun TalkTypeTheme(content: @Composable () -> Unit) {
    val purple = Color(0xFF6C4CE0)
    val scheme = if (isSystemInDarkTheme()) {
        darkColorScheme(primary = Color(0xFFB4A1FF), secondary = purple)
    } else {
        lightColorScheme(primary = purple, secondary = purple)
    }
    MaterialTheme(colorScheme = scheme, content = content)
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    prefs: Prefs,
    micGranted: Boolean,
    serviceOn: Boolean,
    btGranted: Boolean,
    resumeTick: Int,
    onGrantBt: () -> Unit,
    onGrantMic: () -> Unit,
    onOpenAccessibility: () -> Unit,
    onOpenAppInfo: () -> Unit,
    onOpenUrl: (String) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var overlayEnabled by remember { mutableStateOf(prefs.overlayEnabled) }
    var onlyWithKeyboard by remember { mutableStateOf(prefs.onlyWithKeyboard) }
    var tone by remember { mutableStateOf(prefs.tone) }
    var emojis by remember { mutableStateOf(prefs.emojis) }
    var favEmojis by remember { mutableStateOf(prefs.favoriteEmojis) }
    var avoidEmojis by remember { mutableStateOf(prefs.avoidEmojis) }
    var skinTone by remember { mutableStateOf(prefs.skinTone) }
    var noEmojisWork by remember { mutableStateOf(prefs.noEmojisInWorkApps) }
    var matchChat by remember { mutableStateOf(prefs.matchChatEmojis) }
    var aiEnabled by remember { mutableStateOf(prefs.aiEnabled) }
    var apiKey by remember { mutableStateOf(prefs.apiKey) }
    var model by remember { mutableStateOf(prefs.model) }
    var translateTo by remember { mutableStateOf(prefs.translateTo) }
    var speechLang by remember { mutableStateOf(prefs.speechLanguage) }
    var preferOffline by remember { mutableStateOf(prefs.preferOffline) }
    var muteBeeps by remember { mutableStateOf(prefs.muteBeeps) }
    var engine by remember { mutableStateOf(prefs.engine) }
    var earphoneMic by remember { mutableStateOf(prefs.useEarphoneMic) }
    var noiseReduction by remember { mutableStateOf(prefs.noiseReduction) }
    var compressAudio by remember { mutableStateOf(prefs.compressAudio) }
    var bubbleSize by remember { mutableStateOf(prefs.bubbleSize) }
    var bubbleOpacity by remember { mutableStateOf(prefs.bubbleOpacity) }
    var snapToEdge by remember { mutableStateOf(prefs.snapToEdge) }
    var appTones by remember { mutableStateOf(prefs.appTones()) }
    var history by remember { mutableStateOf(prefs.history()) }
    var vocabulary by remember { mutableStateOf(prefs.vocabulary) }
    var groqKey by remember { mutableStateOf(prefs.groqKey) }
    var screenContext by remember { mutableStateOf(prefs.screenContext) }
    var privateMode by remember { mutableStateOf(prefs.privateMode) }
    var offlineStatus by remember { mutableStateOf("") }
    val localStatus by LocalWhisper.status.collectAsState()
    var localModel by remember { mutableStateOf(prefs.localModel) }
    var localTick by remember { mutableStateOf(0) }
    var historyEnabled by remember { mutableStateOf(prefs.historyEnabled) }
    var excludedApps by remember { mutableStateOf(prefs.excludedApps) }
    var aiStatus by remember { mutableStateOf("") }
    var downloadStatus by remember { mutableStateOf("") }
    var testText by remember { mutableStateOf("") }

    var keyCheck by remember { mutableStateOf("") }
    var lastError by remember { mutableStateOf(prefs.lastError) }
    var update by remember { mutableStateOf<Updater.UpdateInfo?>(null) }
    var updateStatus by remember { mutableStateOf("") }
    var updating by remember { mutableStateOf(false) }

    fun checkForUpdates(manual: Boolean) {
        if (manual) updateStatus = "Checking…"
        scope.launch {
            try {
                update = Updater.check()
                updateStatus = if (update == null && manual) "You're on the latest version ✓" else ""
            } catch (e: Exception) {
                if (manual) updateStatus = "Couldn't check: ${e.message}"
            }
        }
    }

    fun startUpdate(info: Updater.UpdateInfo) {
        if (updating) return
        if (!Updater.ensureInstallPermission(context)) {
            updateStatus = "Allow TalkType to install apps, then come back and tap Update again."
            return
        }
        updating = true
        updateStatus = "Downloading… 0%"
        scope.launch {
            try {
                val apk = Updater.download(context, info) { p ->
                    updateStatus = "Downloading… ${(p * 100).toInt()}%"
                }
                updateStatus = "Tap Update / Install on the next screen."
                Updater.install(context, apk)
            } catch (e: Exception) {
                updateStatus = "Update failed: ${e.message}"
            } finally {
                updating = false
            }
        }
    }

    LaunchedEffect(Unit) { checkForUpdates(manual = false) }

    // Pick up changes made from the bubble while the app was closed (e.g. words added).
    LaunchedEffect(resumeTick) {
        vocabulary = prefs.vocabulary
        lastError = prefs.lastError
        appTones = prefs.appTones()
        history = prefs.history()
    }
    val usage = remember(resumeTick, keyCheck) {
        "Today: ${prefs.usageToday("messages")} messages · Gemini ${prefs.usageToday("gemini")} · " +
            "Whisper ${prefs.usageToday("whisper")} · Groq AI ${prefs.usageToday("groq_ai")} requests"
    }

    Scaffold { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text("TalkType", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
            Text(
                "Tap a chat box, tap the bubble, talk, tap again. Your message gets typed in.",
                style = MaterialTheme.typography.bodyMedium,
            )

            Section(if (micGranted && serviceOn) "TalkType is ready" else "Finish setting up", initiallyExpanded = true) {
                Hint(if (micGranted && serviceOn) "Open a text box and tap the microphone bubble to dictate." else "Allow the microphone and turn on the accessibility service below.")
                Text("Speech: ${(if (privateMode) "🔒 " else "") + when (prefs.effectiveEngine) { Prefs.ENGINE_WHISPER -> "Groq Whisper"; Prefs.ENGINE_GEMINI -> "Gemini"; Prefs.ENGINE_LOCAL -> "On-phone Whisper"; else -> "Phone speech" }}  ·  Tone: ${tone.label}", style = MaterialTheme.typography.bodyMedium)
                OutlinedTextField(value = testText, onValueChange = { testText = it }, label = { Text("Try TalkType here") }, minLines = 2, modifier = Modifier.fillMaxWidth())
            }

            // ----- Update available -----
            update?.let { info ->
                Section("Update available – v${info.versionName}", initiallyExpanded = true) {
                    if (info.notes.isNotBlank()) Hint(info.notes)
                    Button(onClick = { startUpdate(info) }, enabled = !updating) {
                        Text(if (updating) "Updating…" else "Update now")
                    }
                    if (updateStatus.isNotEmpty()) Hint(updateStatus)
                }
            }

            // ----- Setup -----
            Section("Setup", initiallyExpanded = !micGranted || !serviceOn) {
                StatusRow("Microphone", micGranted, "Allow", onGrantMic)
                StatusRow("Overlay service", serviceOn, "Turn on", onOpenAccessibility)
                StatusRow("Bluetooth earphones", btGranted, "Allow", onGrantBt)
                if (!serviceOn) {
                    Hint(
                        "In Accessibility, open TalkType (it may be under 'Installed apps' or 'Downloaded apps') and switch it on. " +
                            "If it's greyed out as a 'Restricted setting', tap App info below, then the ⋮ menu → " +
                            "'Allow restricted settings', and try again."
                    )
                    OutlinedButton(onClick = onOpenAppInfo) { Text("Open App info") }
                }
            }

            Section("Privacy", initiallyExpanded = false) {
                SwitchRow("Private mode", "Nothing is sent online: no Whisper/Gemini/Groq, no screen context, no history. Listening happens on your phone, so it needs one of the offline options below.", privateMode) {
                    privateMode = it; prefs.privateMode = it
                }
                Text("On-phone Whisper (best for private mode)", style = MaterialTheme.typography.bodyLarge)
                Hint("Downloads a speech model once. After that, listening happens entirely on your phone. Private mode uses it automatically.")
                LocalWhisper.MODELS.forEach { m ->
                    val have = remember(localTick, localStatus) { LocalWhisper.isDownloaded(context, m) }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                "${m.label} · ${m.sizeMb} MB" + if (have && localModel == m.id) "  ✓ in use" else if (have) "  ✓" else "",
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Hint(m.note)
                        }
                        if (have) {
                            if (localModel != m.id) TextButton(onClick = { prefs.localModel = m.id; localModel = m.id }) { Text("Use") }
                            TextButton(onClick = { LocalWhisper.delete(context, m); localTick++ }) { Text("Delete") }
                        } else {
                            TextButton(
                                onClick = { LocalWhisper.download(context, m, prefs); localModel = m.id },
                                enabled = !LocalWhisper.isDownloading,
                            ) { Text("Download") }
                        }
                    }
                }
                if (localStatus.isNotEmpty()) Hint(localStatus)
                Hint("Keep TalkType open on Wi-Fi while it downloads.")

                Text("Phone's offline speech pack (backup)", style = MaterialTheme.typography.bodyLarge)
                if (offlineStatus.isNotEmpty()) Hint(offlineStatus)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = {
                        offlineStatus = "Checking…"
                        OfflineSpeech.checkStatus(context, prefs) { offlineStatus = it }
                    }) { Text("Check") }
                    Button(onClick = {
                        offlineStatus = "Starting download…"
                        OfflineSpeech.download(context, prefs) { offlineStatus = it }
                    }) { Text("Download") }
                }
                SwitchRow("Use screen context", "When online processing is enabled, visible text from the current app may be sent to the provider. Off during private mode.", screenContext) {
                    screenContext = it; prefs.screenContext = it
                }
                SwitchRow("Save message history", "Keeps the last 20 messages on this phone. Off during private mode.", historyEnabled) {
                    historyEnabled = it; prefs.historyEnabled = it
                }
                OutlinedTextField(value = excludedApps, onValueChange = { excludedApps = it; prefs.excludedApps = it },
                    label = { Text("Excluded app package names") },
                    supportingText = { Text("One Android package name per line, for example com.example.app. The bubble will not appear in these apps.") },
                    minLines = 2, modifier = Modifier.fillMaxWidth())
                Hint("API keys are encrypted using Android Keystore. Existing message history remains until you clear it below.")
            }

            // ----- Overlay -----
            Section("Bubble") {
                SwitchRow("Show the mic bubble", null, overlayEnabled) {
                    overlayEnabled = it; prefs.overlayEnabled = it
                }
                SwitchRow("Only when the keyboard is open", "Hides the bubble until you start typing", onlyWithKeyboard) {
                    onlyWithKeyboard = it; prefs.onlyWithKeyboard = it
                }
                Text("Size", style = MaterialTheme.typography.bodyLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("Small", "Medium", "Large").forEachIndexed { i, label ->
                        FilterChip(selected = bubbleSize == i, onClick = { bubbleSize = i; prefs.bubbleSize = i }, label = { Text(label) })
                    }
                }
                Text("See-through while waiting", style = MaterialTheme.typography.bodyLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(100 to "Solid", 75 to "75%", 50 to "50%").forEach { (v, label) ->
                        FilterChip(selected = bubbleOpacity == v, onClick = { bubbleOpacity = v; prefs.bubbleOpacity = v }, label = { Text(label) })
                    }
                }
                SwitchRow("Snap to the screen edge", "After you drag it, the bubble tucks against the nearest side", snapToEdge) {
                    snapToEdge = it; prefs.snapToEdge = it
                }
                Hint("Size changes apply the next time the bubble appears.")
                Hint(
                    "Tap = record / stop. Hold = quick tone menu (or, with a word selected, save it to My words). " +
                        "After a message is typed in, an Undo button shows for a few seconds."
                )
                Hint("Purple = ready, red = listening, amber = working, orange = tap to retry (hold to discard). A small label on the bubble shows a tone different from your main one.")
            }

            // ----- Tone -----
            Section("Tone", initiallyExpanded = true) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Tone.entries.forEach { t ->
                        FilterChip(
                            selected = tone == t,
                            onClick = { tone = t; prefs.tone = t },
                            label = { Text(t.label) },
                        )
                    }
                }
                SwitchRow("Add emojis", null, emojis) { emojis = it; prefs.emojis = it }
                if (emojis) {
                    OutlinedTextField(
                        value = favEmojis,
                        onValueChange = { favEmojis = it; prefs.favoriteEmojis = it },
                        label = { Text("Favourite emojis (used first), e.g. 😂🔥🙏👌") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = avoidEmojis,
                        onValueChange = { avoidEmojis = it; prefs.avoidEmojis = it },
                        label = { Text("Never use, e.g. 😊🙂") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text("Skin tone", style = MaterialTheme.typography.bodyLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        EmojiStyle.SKIN_TONES.indices.forEach { i ->
                            FilterChip(
                                selected = skinTone == i,
                                onClick = { skinTone = i; prefs.skinTone = i },
                                label = { Text(EmojiStyle.sample(i)) },
                            )
                        }
                    }
                    SwitchRow(
                        "No emojis in work apps",
                        "Gmail, Outlook, Teams, Slack, LinkedIn and similar. Formal tone never gets emojis.",
                        noEmojisWork,
                    ) { noEmojisWork = it; prefs.noEmojisInWorkApps = it }
                    SwitchRow(
                        "Match the chat",
                        "More emojis if the other person uses lots, fewer if they don't (needs screen context)",
                        matchChat,
                    ) { matchChat = it; prefs.matchChatEmojis = it }
                }
            }

            // ----- Tone per app -----
            Section("Tone per app") {
                Hint("Pick a tone that's used automatically in each app. You can also set it from the bubble: hold it → 📌 Always in this app.")
                val pinned = appTones
                val rows = (KNOWN_APPS + pinned.keys.filter { k -> KNOWN_APPS.none { it.second == k } }
                    .map { ScreenContext.appName(context, it) to it })
                rows.forEach { (name, pkg) ->
                    AppToneRow(name, pinned[pkg]) { t ->
                        prefs.setAppTone(pkg, t)
                        appTones = prefs.appTones()
                    }
                }
            }

            // ----- Translate -----
            Section("Translate") {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Languages.targets.forEach { l ->
                        FilterChip(
                            selected = translateTo == l.mlKitCode,
                            onClick = { translateTo = l.mlKitCode; prefs.translateTo = l.mlKitCode },
                            label = { Text(l.label) },
                        )
                    }
                }
                if (translateTo.isNotEmpty()) {
                    Hint("With AI on, Gemini translates and keeps your tone. Without it, the free offline translator is used.")
                    OutlinedButton(onClick = {
                        downloadStatus = "Downloading…"
                        val code = translateTo
                        scope.launch {
                            downloadStatus = try {
                                OfflineTranslator.download(code)
                                "Offline language pack ready ✓"
                            } catch (e: Exception) {
                                "Download failed: ${e.message}"
                            }
                        }
                    }) { Text("Download offline language pack") }
                    if (downloadStatus.isNotEmpty()) Hint(downloadStatus)
                }
            }

            // ----- AI -----
            Section("AI rewrite (Gemini – free)") {
                SwitchRow("Use AI for tone, emojis and translation", "Falls back to offline mode if it fails", aiEnabled) {
                    aiEnabled = it; prefs.aiEnabled = it
                }
                OutlinedTextField(
                    value = apiKey,
                    onValueChange = { apiKey = it; prefs.apiKey = it },
                    label = { Text("Gemini API key") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth(),
                )
                TextButton(onClick = { onOpenUrl("https://aistudio.google.com/apikey") }) {
                    Text("Get a free key at Google AI Studio")
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = model == Prefs.DEFAULT_MODEL,
                        onClick = { model = Prefs.DEFAULT_MODEL; prefs.model = Prefs.DEFAULT_MODEL },
                        label = { Text("Flash-Lite (fast)") },
                    )
                    FilterChip(
                        selected = model == Prefs.MODEL_ACCURATE,
                        onClick = { model = Prefs.MODEL_ACCURATE; prefs.model = Prefs.MODEL_ACCURATE },
                        label = { Text("Flash (more accurate)") },
                    )
                }
                Hint("Flash is smarter but has a lower free daily limit. If it says the limit is reached, switch back.")
                OutlinedTextField(
                    value = model,
                    onValueChange = { model = it; prefs.model = it },
                    label = { Text("Model") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Hint("Free-tier data may be used by Google to improve its products.")
                Button(onClick = {
                    aiStatus = "Testing…"
                    scope.launch {
                        val r = TextProcessor(context).process(
                            "um so yeah i'll be there in like ten minutes sorry traffic is terrible"
                        )
                        aiStatus = r.text + (r.note?.let { "\n($it)" } ?: "")
                    }
                }) { Text("Test with a sample sentence") }
                if (aiStatus.isNotEmpty()) Text(aiStatus, style = MaterialTheme.typography.bodyMedium)
            }

            // ----- Speech -----
            Section("Speech", initiallyExpanded = true) {
                Text("Who listens to you", style = MaterialTheme.typography.bodyLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(
                        Prefs.ENGINE_WHISPER to "Whisper (best)",
                        Prefs.ENGINE_GEMINI to "Gemini",
                        Prefs.ENGINE_LOCAL to "On-phone (private)",
                        Prefs.ENGINE_PHONE to "Phone speech",
                    ).forEach { (id, label) ->
                        FilterChip(
                            selected = engine == id,
                            onClick = { engine = id; prefs.engine = id },
                            label = { Text(label) },
                        )
                    }
                }
                val hasGemini = aiEnabled && apiKey.isNotBlank()
                Hint(
                    when (engine) {
                        Prefs.ENGINE_WHISPER -> when {
                            groqKey.isBlank() -> "Needs a free Groq key (below). Until then " +
                                (if (hasGemini) "Gemini listens instead." else "the phone's speech is used.")
                            hasGemini -> "Whisper writes down every word, then Gemini fixes grammar and applies your tone. Closest to Wispr Flow."
                            else -> "Whisper writes down every word. Add a Gemini key too for tone, emojis and smarter clean-up."
                        }
                        Prefs.ENGINE_LOCAL ->
                            if (LocalWhisper.ready(context, prefs) != null) "Whisper runs on your phone: no internet, no keys, no limits. Takes a few seconds per message."
                            else "Download an on-phone Whisper model under Privacy first. Until then the phone's speech is used."
                        Prefs.ENGINE_GEMINI ->
                            if (hasGemini) "Gemini listens and writes the message in one step. Needs internet."
                            else "Needs AI rewrite on and a Gemini key (above). Until then the phone's speech is used."
                        else -> "Android's speech service. Offline use depends on your phone and its downloaded language pack; it can miss words and restart on pauses."
                    }
                )
                if (engine == Prefs.ENGINE_WHISPER) {
                    OutlinedTextField(
                        value = groqKey,
                        onValueChange = { groqKey = it; prefs.groqKey = it },
                        label = { Text("Groq API key (free)") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    TextButton(onClick = { onOpenUrl("https://console.groq.com/keys") }) {
                        Text("Get a free key at console.groq.com")
                    }
                }
                SwitchRow(
                    "Use earphone mic",
                    "Records from your Bluetooth earphones/EarPods when they're connected",
                    earphoneMic,
                ) { earphoneMic = it; prefs.useEarphoneMic = it }
                SwitchRow(
                    "Compress audio",
                    "Sends recordings about 10× smaller (faster, less data). Turn off only if sending keeps failing.",
                    compressAudio,
                ) { compressAudio = it; prefs.compressAudio = it }
                SwitchRow(
                    "Noise reduction",
                    "Cleans up background noise and evens out your volume (Gemini mode)",
                    noiseReduction,
                ) { noiseReduction = it; prefs.noiseReduction = it }
                OutlinedTextField(
                    value = speechLang,
                    onValueChange = { speechLang = it; prefs.speechLanguage = it },
                    label = { Text("Speech language (e.g. en-ZA, en-GB, pt-PT)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                SwitchRow(
                    "Prefer offline speech recognition",
                    "Works without internet if your phone has the offline speech pack",
                    preferOffline,
                ) { preferOffline = it; prefs.preferOffline = it }
                SwitchRow(
                    "Silence beeps while recording",
                    "Mutes media and notification sounds until you tap stop",
                    muteBeeps,
                ) { muteBeeps = it; prefs.muteBeeps = it }
            }

            // ----- My words -----
            Section("My words") {
                Hint("Names and words it keeps getting wrong. Separate with commas or new lines. They'll be spelled exactly like this.")
                Hint("Shortcut: select a word in any chat box, then hold the bubble to add it here.")
                OutlinedTextField(
                    value = vocabulary,
                    onValueChange = { vocabulary = it; prefs.vocabulary = it },
                    label = { Text("e.g. Cladio, Voltronics, VFD, servo drive, Duynefontein") },
                    minLines = 3,
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            // ----- About -----
            // ----- History -----
            Section("History") {
                if (history.isEmpty()) {
                    Hint("Your last 20 messages will show here, so you can copy one again.")
                } else {
                    history.forEach { item ->
                        Column(Modifier.fillMaxWidth()) {
                            Text(item.text, style = MaterialTheme.typography.bodyMedium)
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    listOf(
                                        java.text.SimpleDateFormat("d MMM HH:mm", java.util.Locale.getDefault()).format(java.util.Date(item.time)),
                                        item.app,
                                    ).filter { it.isNotBlank() }.joinToString(" · "),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.weight(1f),
                                )
                                TextButton(onClick = { prefs.deleteHistory(item.time, item.app, item.text); history = prefs.history() }) { Text("Delete") }
                                TextButton(onClick = {
                                    val cm = context.getSystemService(android.content.ClipboardManager::class.java)
                                    cm?.setPrimaryClip(android.content.ClipData.newPlainText("TalkType", item.text))
                                    android.widget.Toast.makeText(context, "Copied", android.widget.Toast.LENGTH_SHORT).show()
                                }) { Text("Copy") }
                            }
                        }
                    }
                    TextButton(onClick = { prefs.clearHistory(); history = emptyList() }) { Text("Clear history") }
                }
            }

            // ----- Troubleshooting -----
            Section("Troubleshooting") {
                Text(usage, style = MaterialTheme.typography.bodyMedium)
                Hint("Free limits: Whisper about 2,000 a day. Gemini's daily limit depends on the model (Flash-Lite allows the most).")
                if (lastError.isNotEmpty()) {
                    Text("Last problem: $lastError", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                    TextButton(onClick = { prefs.lastError = ""; lastError = "" }) { Text("Clear") }
                } else {
                    Hint("No problems recorded.")
                }
                if (prefs.geminiBlocked) {
                    Text(
                        "Gemini's free limit is used up until ${Limits.localTime(prefs.geminiBlockedUntil)}.",
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error,
                    )
                }
                if (prefs.groqBlocked) {
                    Text(
                        "Whisper's free limit is used up until ${Limits.localTime(prefs.groqBlockedUntil)}.",
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error,
                    )
                }
                if (prefs.geminiBlocked || prefs.groqBlocked) {
                    Hint("Until then TalkType automatically uses whatever still works (phone speech if needed).")
                    TextButton(onClick = {
                        prefs.geminiBlockedUntil = 0; prefs.groqBlockedUntil = 0
                        keyCheck = "Limits cleared – will try the online services again."
                    }) { Text("Try online services again now") }
                }
                Button(onClick = {
                    keyCheck = "Checking…"
                    scope.launch {
                        keyCheck = checkKeys(prefs)
                        lastError = prefs.lastError
                    }
                }) { Text("Check my keys") }
                if (keyCheck.isNotEmpty()) Text(keyCheck, style = MaterialTheme.typography.bodyMedium)
            }

            Section("About") {
                Text("Version ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.bodyLarge)
                OutlinedButton(onClick = { checkForUpdates(manual = true) }, enabled = !updating) {
                    Text("Check for updates")
                }
                if (update == null && updateStatus.isNotEmpty()) Hint(updateStatus)
            }

            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun Section(title: String, initiallyExpanded: Boolean = false, content: @Composable ColumnScope.() -> Unit) {
    val ctx = LocalContext.current
    val store = remember { Prefs(ctx) }
    val key = title.substringBefore(" –").lowercase()
    var expanded by remember(key) { mutableStateOf(store.sectionOpen(key, initiallyExpanded)) }
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(title, modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                TextButton(onClick = { expanded = !expanded; store.setSectionOpen(key, expanded) }) { Text(if (expanded) "Hide" else "Open") }
            }
            if (expanded) content()
        }
    }
}

@Composable
private fun StatusRow(label: String, ok: Boolean, action: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            if (ok) "✅  $label" else "⚠️  $label",
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodyLarge,
        )
        if (!ok) Button(onClick = onClick) { Text(action) }
    }
}

@Composable
private fun SwitchRow(title: String, subtitle: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (subtitle != null) {
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun Hint(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** Tests each key with a tiny request and explains the result in plain words. */
private suspend fun checkKeys(prefs: Prefs): String = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
    val lines = mutableListOf<String>()
    if (prefs.apiKey.isBlank()) {
        lines += "Gemini: no key entered"
    } else {
        lines += try {
            GeminiClient.generate(prefs.apiKey, prefs.model, "Reply with the single word OK.", "Test")
            "Gemini: ✅ working (model ${prefs.model})"
        } catch (e: Exception) {
            "Gemini: ❌ ${e.message}"
        }
    }
    if (prefs.groqKey.isBlank()) {
        lines += "Whisper (Groq): no key entered"
    } else {
        lines += try {
            val silence = AudioRecorder({}, {}).wavOf(ByteArray(AudioRecorder.RATE * 2)) // 1 second
            GroqClient.transcribe(prefs.groqKey, Audio(silence, "audio/wav", "audio.wav", silence), "", "en")
            "Whisper (Groq): ✅ working"
        } catch (e: Exception) {
            "Whisper (Groq): ❌ ${e.message}"
        }
        lines += try {
            GroqClient.chat(prefs.groqKey, "Reply with the single word OK.", "Test")
            "Groq AI backup: ✅ working"
        } catch (e: Exception) {
            "Groq AI backup: ❌ ${e.message}"
        }
    }
    val engine = when (prefs.effectiveEngine) {
        Prefs.ENGINE_WHISPER -> "Whisper + Gemini"
        Prefs.ENGINE_GEMINI -> "Gemini"
        else -> "Phone (offline)"
    }
    lines += "Listening with: $engine"
    lines.joinToString("\n")
}

private val KNOWN_APPS = listOf(
    "WhatsApp" to "com.whatsapp",
    "WhatsApp Business" to "com.whatsapp.w4b",
    "Gmail" to "com.google.android.gm",
    "Outlook" to "com.microsoft.office.outlook",
    "Teams" to "com.microsoft.teams",
    "Telegram" to "org.telegram.messenger",
    "Messages" to "com.google.android.apps.messaging",
    "Samsung Messages" to "com.samsung.android.messaging",
    "Instagram" to "com.instagram.android",
    "Messenger" to "com.facebook.orca",
    "Slack" to "com.Slack",
    "LinkedIn" to "com.linkedin.android",
)

@Composable
private fun AppToneRow(name: String, tone: Tone?, onChange: (Tone?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(name, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        Box {
            TextButton(onClick = { open = true }) { Text(tone?.label ?: "Main tone") }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                DropdownMenuItem(text = { Text("Main tone") }, onClick = { open = false; onChange(null) })
                Tone.entries.forEach { t ->
                    DropdownMenuItem(text = { Text(t.label) }, onClick = { open = false; onChange(t) })
                }
            }
        }
    }
}

