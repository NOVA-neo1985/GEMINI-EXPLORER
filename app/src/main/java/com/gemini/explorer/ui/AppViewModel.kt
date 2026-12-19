package com.gemini.explorer.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.gemini.explorer.data.GeminiModel
import com.gemini.explorer.data.LabInputException
import com.gemini.explorer.data.LabOutcome
import com.gemini.explorer.data.LabState
import com.gemini.explorer.data.LabStep
import com.gemini.explorer.data.LabTest
import com.gemini.explorer.data.ProbeResult
import com.gemini.explorer.data.SecureKeyStore
import com.gemini.explorer.network.ApiException
import com.gemini.explorer.network.GeminiApiClient
import com.gemini.explorer.network.LabTester
import com.gemini.explorer.network.LiveTester
import com.gemini.explorer.network.ModelScout
import com.gemini.explorer.util.PcmPlayer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

enum class ConnectionStatus { NO_KEY, CHECKING, CONNECTED, ERROR }

data class TestState(
    val running: Boolean = false,
    val response: String? = null,
    val error: String? = null
)

/** What the UI may know about a saved key without holding the full secret in state. */
data class SavedKeyInfo(
    val id: String,
    val label: String,
    val preview: String,
    val active: Boolean
)

data class ScoutState(
    val running: Boolean = false,
    val finished: Boolean = false,
    val total: Int = 0,
    val done: Int = 0,
    val current: String? = null,
    val results: List<ProbeResult> = emptyList(),
    val note: String? = null
)

data class UiState(
    val hasKey: Boolean = false,
    val savedKeys: List<SavedKeyInfo> = emptyList(),
    val connection: ConnectionStatus = ConnectionStatus.NO_KEY,
    val message: String? = null,
    val models: List<GeminiModel> = emptyList(),
    val scanning: Boolean = false,
    val lastScanMs: Long? = null,
    val modelCount: Int? = null,
    val settingsBusy: Boolean = false,
    val settingsMessage: String? = null,
    val settingsOk: Boolean = false,
    val test: TestState = TestState(),
    val scout: ScoutState = ScoutState(),
    val lab: LabState = LabState()
)

class AppViewModel(app: Application) : AndroidViewModel(app) {

    private val store = SecureKeyStore(app)
    private val client = GeminiApiClient()
    private val scout = ModelScout()
    private val labTester = LabTester()
    private val liveTester = LiveTester()
    private val player = PcmPlayer()

    private val _state = MutableStateFlow(initialState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    private var scanJob: Job? = null
    private var testJob: Job? = null
    private var scoutJob: Job? = null
    private var labJob: Job? = null
    private var lastSpeech: Pair<ByteArray, Int>? = null

    init {
        if (_state.value.hasKey) scanModels()
    }

    override fun onCleared() {
        player.stop()
        super.onCleared()
    }

    private fun initialState(): UiState {
        val infos = keyInfos()
        return UiState(
            hasKey = infos.isNotEmpty(),
            savedKeys = infos,
            lastScanMs = store.lastScanMs(),
            modelCount = store.lastModelCount()
        )
    }

    private fun keyInfos(): List<SavedKeyInfo> {
        val keys = store.loadKeys()
        val activeId = (keys.firstOrNull { it.id == store.activeId() } ?: keys.firstOrNull())?.id
        return keys.map { SavedKeyInfo(it.id, it.label, preview(it.key), it.id == activeId) }
    }

    private fun preview(key: String): String =
        if (key.length <= 8) "••••••••" else key.take(4) + "••••••••" + key.takeLast(4)

    /** Used by the settings screen for SHOW and COPY. */
    fun revealKey(id: String): String? = store.loadKeys().firstOrNull { it.id == id }?.key

    // ---------------------------------------------------------------- scanning

    fun scanModels(thenScout: Boolean = false) {
        val key = store.loadApiKey()
        if (key == null) {
            _state.update {
                it.copy(hasKey = false, connection = ConnectionStatus.NO_KEY, message = "Add your Gemini API key in API SETTINGS first.")
            }
            return
        }
        if (_state.value.scanning) return
        scanJob = viewModelScope.launch {
            _state.update { it.copy(hasKey = true, scanning = true, connection = ConnectionStatus.CHECKING, message = null) }
            try {
                val models = client.listAllModels(key)
                val now = System.currentTimeMillis()
                store.saveScan(now, models.size)
                _state.update {
                    it.copy(
                        scanning = false,
                        connection = ConnectionStatus.CONNECTED,
                        models = models,
                        lastScanMs = now,
                        modelCount = models.size,
                        message = if (models.isEmpty()) "The API returned an empty model list for this key." else null
                    )
                }
                if (thenScout && models.isNotEmpty()) startScout()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update {
                    it.copy(scanning = false, connection = ConnectionStatus.ERROR, message = e.toUserMessage())
                }
            }
        }
    }

    private fun rescan(thenScout: Boolean = false) {
        scanJob?.cancel()
        scoutJob?.cancel()
        labJob?.cancel()
        player.stop()
        _state.update { it.copy(scanning = false, scout = ScoutState(), lab = LabState()) }
        scanModels(thenScout)
    }

    // ---------------------------------------------------------------- scout

    fun startScout() {
        val key = store.loadApiKey()
        val models = _state.value.models
        if (key == null || models.isEmpty()) {
            _state.update { it.copy(scout = it.scout.copy(note = "Scan your models first.")) }
            return
        }
        if (_state.value.scout.running) return
        scoutJob = viewModelScope.launch { runScout(key, models) }
    }

    fun stopScout() {
        scoutJob?.cancel()
        _state.update {
            it.copy(scout = it.scout.copy(running = false, current = null, note = "Scout stopped."))
        }
    }

    private suspend fun runScout(key: String, models: List<GeminiModel>) {
        _state.update { it.copy(scout = ScoutState(running = true, total = models.size)) }
        val gate = Semaphore(3)
        coroutineScope {
            models.map { model ->
                async {
                    gate.withPermit {
                        ensureActive()
                        _state.update { s -> s.copy(scout = s.scout.copy(current = model.title)) }
                        val result = scout.probe(key, model)
                        ensureActive()
                        _state.update { s ->
                            s.copy(scout = s.scout.copy(done = s.scout.done + 1, results = s.scout.results + result))
                        }
                    }
                }
            }.awaitAll()
        }
        _state.update { s -> s.copy(scout = s.scout.copy(running = false, finished = true, current = null)) }
    }

    // ---------------------------------------------------------------- lab

    fun runLab(test: LabTest, modelName: String, videoUri: Uri?) {
        val key = store.loadApiKey()
        val model = _state.value.models.firstOrNull { it.name == modelName }
        if (key == null || model == null) {
            _state.update {
                it.copy(lab = LabState(test = test, outcome = LabOutcome(false, "No API key or model is selected.")))
            }
            return
        }
        labJob?.cancel()
        player.stop()
        lastSpeech = null
        labJob = viewModelScope.launch {
            _state.update { it.copy(lab = LabState(running = true, test = test, modelTitle = model.title)) }
            val report: (LabStep) -> Unit = { step ->
                _state.update { s -> s.copy(lab = s.lab.copy(steps = s.lab.steps + step)) }
            }
            try {
                val outcome = when (test) {
                    LabTest.LIVE -> liveTester.run(key, model, false, report)
                    LabTest.DUPLEX -> liveTester.run(key, model, true, report)
                    LabTest.EMBEDDING -> labTester.embedding(key, model, report)
                    LabTest.TOOLS -> labTester.tools(key, model, report)
                    LabTest.AUDIO -> labTester.audio(key, model, _state.value.models, report) { pcm, rate ->
                        lastSpeech = pcm to rate
                        player.play(pcm, rate)
                        _state.update { s -> s.copy(lab = s.lab.copy(canReplay = true)) }
                    }
                    LabTest.VIDEO -> runVideo(key, model, videoUri, report)
                }
                _state.update { it.copy(lab = it.lab.copy(running = false, outcome = outcome)) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: LabInputException) {
                _state.update {
                    it.copy(lab = it.lab.copy(running = false, outcome = LabOutcome(false, e.message ?: "Invalid input.")))
                }
            } catch (e: Exception) {
                _state.update {
                    it.copy(lab = it.lab.copy(running = false, outcome = LabOutcome(false, "Unexpected error while testing.")))
                }
            }
        }
    }

    fun stopLab() {
        labJob?.cancel()
        player.stop()
        _state.update {
            it.copy(lab = it.lab.copy(running = false, outcome = LabOutcome(false, "Stopped.")))
        }
    }

    fun replayAudio() {
        lastSpeech?.let { player.play(it.first, it.second) }
    }

    private suspend fun runVideo(key: String, model: GeminiModel, uri: Uri?, report: (LabStep) -> Unit): LabOutcome {
        val isVeo = model.id.contains("veo", ignoreCase = true) && "predictLongRunning" in model.supportedMethods
        if (isVeo) return labTester.videoGenerate(key, model, report)
        if (uri == null) throw LabInputException("Pick a video first (tap PICK VIDEO).")
        report(LabStep("Reading the video from your phone…"))
        val (mime, bytes) = withContext(Dispatchers.IO) { readVideo(uri) }
        report(LabStep("Video loaded (${bytes.size / 1024} KB, $mime)."))
        return labTester.videoUnderstand(key, model, mime, bytes, report)
    }

    private fun readVideo(uri: Uri): Pair<String, ByteArray> {
        val resolver = getApplication<Application>().contentResolver
        val mime = resolver.getType(uri)?.takeIf { it.startsWith("video/") } ?: "video/mp4"
        val input = resolver.openInputStream(uri) ?: throw LabInputException("Could not open that video.")
        val out = ByteArrayOutputStream()
        input.use { stream ->
            val chunk = ByteArray(64 * 1024)
            var total = 0
            while (true) {
                val n = stream.read(chunk)
                if (n < 0) break
                total += n
                if (total > MAX_VIDEO_BYTES) {
                    throw LabInputException("That video is bigger than 8 MB. Pick a shorter clip (about 10 seconds).")
                }
                out.write(chunk, 0, n)
            }
        }
        return mime to out.toByteArray()
    }

    // ---------------------------------------------------------------- keys

    fun saveKey(raw: String, label: String) {
        val key = raw.trim()
        if (key.isEmpty()) {
            _state.update { it.copy(settingsMessage = "Enter an API key first.", settingsOk = false) }
            return
        }
        if (_state.value.settingsBusy) return
        viewModelScope.launch {
            _state.update { it.copy(settingsBusy = true, settingsMessage = null, settingsOk = false) }
            try {
                client.validateKey(key)
                val added = store.addKey(label, key)
                if (added == null) {
                    _state.update {
                        it.copy(settingsBusy = false, settingsOk = false,
                            settingsMessage = "The key is valid but could not be stored securely on this device.")
                    }
                    return@launch
                }
                val infos = keyInfos()
                _state.update {
                    it.copy(settingsBusy = false, settingsOk = true, hasKey = true, savedKeys = infos,
                        settingsMessage = "Key validated with Google and saved. Scout is testing your models.")
                }
                rescan(thenScout = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(settingsBusy = false, settingsOk = false, settingsMessage = e.toUserMessage()) }
            }
        }
    }

    fun selectKey(id: String) {
        store.setActive(id)
        val infos = keyInfos()
        _state.update { it.copy(savedKeys = infos, settingsMessage = null, settingsOk = false) }
        rescan()
    }

    fun deleteKey(id: String) {
        val wasActive = keyInfos().firstOrNull { it.id == id }?.active == true
        store.deleteKey(id)
        val infos = keyInfos()
        if (infos.isEmpty()) {
            scanJob?.cancel()
            testJob?.cancel()
            scoutJob?.cancel()
            labJob?.cancel()
            player.stop()
            _state.value = UiState()
            return
        }
        _state.update { it.copy(savedKeys = infos, settingsMessage = null, settingsOk = false) }
        if (wasActive) rescan()
    }

    // ---------------------------------------------------------------- single-model test

    fun resetTest() {
        testJob?.cancel()
        _state.update { it.copy(test = TestState()) }
    }

    fun runTest(modelName: String, prompt: String) {
        val key = store.loadApiKey()
        val model = _state.value.models.firstOrNull { it.name == modelName }
        val error = when {
            key == null -> "No API key is stored."
            model == null -> "This model is not in the current model list. Refresh and try again."
            !model.supportsGenerateContent ->
                "This model's metadata does not list generateContent, so it cannot be tested here."
            prompt.isBlank() -> "Enter a prompt first."
            else -> null
        }
        if (error != null || key == null) {
            _state.update { it.copy(test = TestState(error = error)) }
            return
        }
        testJob?.cancel()
        testJob = viewModelScope.launch {
            _state.update { it.copy(test = TestState(running = true)) }
            try {
                val text = client.generateText(key, modelName, prompt.trim())
                _state.update { it.copy(test = TestState(response = text)) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(test = TestState(error = e.toUserMessage())) }
            }
        }
    }

    private fun Throwable.toUserMessage(): String =
        if (this is ApiException) message ?: "Google API error." else "Unexpected error. Please try again."

    private companion object {
        const val MAX_VIDEO_BYTES = 8 * 1024 * 1024
    }
}