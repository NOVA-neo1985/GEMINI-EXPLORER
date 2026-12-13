package com.gemini.explorer.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.gemini.explorer.data.GeminiModel
import com.gemini.explorer.data.ProbeResult
import com.gemini.explorer.data.SecureKeyStore
import com.gemini.explorer.network.ApiException
import com.gemini.explorer.network.GeminiApiClient
import com.gemini.explorer.network.ModelScout
import kotlinx.coroutines.CancellationException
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
    val scout: ScoutState = ScoutState()
)

class AppViewModel(app: Application) : AndroidViewModel(app) {

    private val store = SecureKeyStore(app)
    private val client = GeminiApiClient()
    private val scout = ModelScout()

    private val _state = MutableStateFlow(initialState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    private var scanJob: Job? = null
    private var testJob: Job? = null
    private var scoutJob: Job? = null

    init {
        if (_state.value.hasKey) scanModels()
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
        _state.update { it.copy(scanning = false, scout = ScoutState()) }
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
}