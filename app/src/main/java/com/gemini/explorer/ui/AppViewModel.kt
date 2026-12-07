package com.gemini.explorer.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.gemini.explorer.data.GeminiModel
import com.gemini.explorer.data.SecureKeyStore
import com.gemini.explorer.network.ApiException
import com.gemini.explorer.network.GeminiApiClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class ConnectionStatus { NO_KEY, CHECKING, CONNECTED, ERROR }

data class TestState(
    val running: Boolean = false,
    val response: String? = null,
    val error: String? = null
)

data class UiState(
    val hasKey: Boolean = false,
    val connection: ConnectionStatus = ConnectionStatus.NO_KEY,
    val message: String? = null,
    val models: List<GeminiModel> = emptyList(),
    val scanning: Boolean = false,
    val lastScanMs: Long? = null,
    val modelCount: Int? = null,
    val settingsBusy: Boolean = false,
    val settingsMessage: String? = null,
    val settingsOk: Boolean = false,
    val test: TestState = TestState()
)

class AppViewModel(app: Application) : AndroidViewModel(app) {

    private val store = SecureKeyStore(app)
    private val client = GeminiApiClient()

    private val _state = MutableStateFlow(
        UiState(
            hasKey = store.loadApiKey() != null,
            lastScanMs = store.lastScanMs(),
            modelCount = store.lastModelCount()
        )
    )
    val state: StateFlow<UiState> = _state.asStateFlow()

    private var scanJob: Job? = null
    private var testJob: Job? = null

    init {
        if (_state.value.hasKey) scanModels()
    }

    fun scanModels() {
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
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update {
                    it.copy(scanning = false, connection = ConnectionStatus.ERROR, message = e.toUserMessage())
                }
            }
        }
    }

    fun saveKey(raw: String) {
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
                if (!store.saveApiKey(key)) {
                    _state.update {
                        it.copy(settingsBusy = false, settingsOk = false,
                            settingsMessage = "The key is valid but could not be stored securely on this device.")
                    }
                    return@launch
                }
                _state.update {
                    it.copy(settingsBusy = false, settingsOk = true, hasKey = true,
                        settingsMessage = "Key validated with Google and stored securely.")
                }
                scanModels()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(settingsBusy = false, settingsOk = false, settingsMessage = e.toUserMessage()) }
            }
        }
    }

    fun removeKey() {
        scanJob?.cancel()
        testJob?.cancel()
        store.clearApiKey()
        _state.value = UiState()
    }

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
