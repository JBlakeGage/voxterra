package net.voxterra

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.google.mediapipe.tasks.genai.llminference.LlmInference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.net.URL
import java.util.Locale

// --- Constants & Data ---

object AppDimens {
    val PaddingSmall = 8.dp
    val PaddingMedium = 16.dp
    val HeaderHeight = 108.dp
    val ButtonWidth = 78.dp
    val ButtonHeight = 48.dp
    val DropdownWidth = 140.dp
    val TextFieldHeight = 103.dp
    val SelectedLanguageTextFieldHeight = 160.dp
}

object AppStrings {
    const val SELECT_LANGUAGE = "Select"
    // IMPORTANT: The direct Google Storage URL is unreliable.
    // 1. Download the model from the official source (e.g., Kaggle).
    // 2. Upload it to your own hosting (GitHub Releases, S3, etc.).
    // 3. Replace the placeholder below with your own direct download link.
    const val MODEL_DOWNLOAD_URL = "YOUR_HOSTING_URL_HERE/gemma-3n-E2B-it-int4.task"
}

private val supportedLanguages = listOf(
    "English", "Spanish", "French", "German", "Italian", "Japanese", "Chinese", "Russian"
)

private val languageToCodeMap = mapOf(
    "English" to "en",
    "Spanish" to "es",
    "French" to "fr",
    "German" to "de",
    "Italian" to "it",
    "Japanese" to "ja",
    "Chinese" to "zh",
    "Russian" to "ru"
)

// --- Helper Services ---

class GemmaTranslationService(
    private val context: Context,
    modelPath: String // Now accepts the path directly.
) {
    private var llmInference: LlmInference? = null
    private val tag = "GemmaService"
    private val mutex = Mutex()

    init {
        try {
            val options = LlmInference.LlmInferenceOptions.builder()
                .setModelPath(modelPath)
                .setMaxTokens(1000)
                .setMaxTopK(40)
                .build()
            llmInference = LlmInference.createFromOptions(context, options)
        } catch (e: Exception) {
            Log.e(tag, "Error initializing LlmInference", e)
        }
    }

    suspend fun detectLanguage(text: String): Result<String> = withContext(Dispatchers.IO) {
        if (llmInference == null) return@withContext Result.failure(IllegalStateException("Model not initialized"))
        if (text.isBlank()) return@withContext Result.success(AppStrings.SELECT_LANGUAGE)

        val languageList = supportedLanguages.joinToString(", ")
        val prompt = "From the following list of languages [$languageList], which language is this text? Return only the single language name. Text: \"$text\""
        try {
            mutex.withLock {
                val result = llmInference?.generateResponse(prompt)
                val detected = result?.trim()?.takeIf { it.isNotBlank() && it.length < 30 }
                if (detected != null) return@withContext Result.success(detected)
                else return@withContext Result.failure(Exception("Failed to detect a valid language."))
            }
        } catch (e: Exception) {
            Log.e(tag, "Error during language detection", e)
            return@withContext Result.failure(e)
        }
    }

    suspend fun translate(text: String, sourceLang: String, targetLang: String): Result<String> = withContext(Dispatchers.IO) {
        if (llmInference == null) return@withContext Result.failure(IllegalStateException("Model not initialized"))
        if (text.isBlank() || sourceLang == AppStrings.SELECT_LANGUAGE || targetLang == AppStrings.SELECT_LANGUAGE) {
            return@withContext Result.success("")
        }

        val prompt = "Translate the following text from $sourceLang to $targetLang. Return only the translated text, with no additional commentary or explanation: \"$text\""
        try {
            mutex.withLock {
                val result = llmInference?.generateResponse(prompt)
                return@withContext Result.success(result?.trim() ?: "Translation Error")
            }
        } catch (e: Exception) {
            Log.e(tag, "Error during translation", e)
            return@withContext Result.failure(e)
        }
    }

    fun isInitialized(): Boolean = llmInference != null
    fun close() { llmInference?.close() }
}

class TextToSpeechHelper(
    context: Context,
    private val onDone: () -> Unit,
    private val onError: () -> Unit
) {
    private var tts: TextToSpeech? = null

    init {
        tts = TextToSpeech(context) { status ->
            if (status == TextToSpeech.SUCCESS) {
                tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {}
                    override fun onDone(utteranceId: String?) { onDone() }
                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) { onError() }
                })
            } else {
                onError()
            }
        }
    }

    fun speak(text: String, langCode: String) {
        val locale = Locale.forLanguageTag(langCode)
        tts?.language = if (tts?.isLanguageAvailable(locale) == TextToSpeech.LANG_AVAILABLE) locale else Locale.getDefault()
        tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "voxterra_tts")
    }

    fun stop() {
        tts?.stop()
        onDone()
    }

    fun shutdown() {
        tts?.stop()
        tts?.shutdown()
    }
}

class SpeechToTextHelper(
    private val context: Context,
    private val onResult: (String) -> Unit,
    private val onError: (String) -> Unit
) {
    private var speechRecognizer: SpeechRecognizer? = null

    private val recognitionListener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {}
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) {}
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onError(error: Int) { onError("Speech recognition error: $error") }
        override fun onResults(results: Bundle?) {
            results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.let(onResult)
        }
        override fun onPartialResults(partialResults: Bundle?) {}
        override fun onEvent(eventType: Int, params: Bundle?) {}
    }

    fun startListening(languageCode: String) {
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            onError("Speech recognition not available")
            return
        }
        speechRecognizer = SpeechRecognizer.createSpeechRecognizer(context).apply {
            setRecognitionListener(recognitionListener)
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, languageCode)
            }
            startListening(intent)
        }
    }

    fun stopListening() {
        speechRecognizer?.stopListening()
        speechRecognizer?.destroy()
        speechRecognizer = null
    }
}


// --- ViewModel and State ---

sealed interface ValidationError {
    object TargetLanguageNotSelected : ValidationError
}

data class TranslationUiState(
    val sourceLanguage: String = AppStrings.SELECT_LANGUAGE,
    val targetLanguage: String = AppStrings.SELECT_LANGUAGE,
    val sourceText: String = "",
    val translatedText: String = "",
    val isRecording: Boolean = false,
    val isPlayingSource: Boolean = false,
    val isPlayingTarget: Boolean = false,
    val isKeyboardActive: Boolean = false,
    val isLoading: Boolean = false,
    val error: String? = null,
    val validationErrors: Set<ValidationError> = emptySet(),
    val isModelReady: Boolean = false,
    val modelDownloadProgress: Float? = null
)

class TranslationViewModel(private val applicationContext: Context) : ViewModel() {

    private val _uiState = MutableStateFlow(TranslationUiState())
    val uiState: StateFlow<TranslationUiState> = _uiState.asStateFlow()

    private var gemmaService: GemmaTranslationService? = null
    private var ttsHelper: TextToSpeechHelper? = null
    private var sttHelper: SpeechToTextHelper? = null
    private val modelName = "gemma-3n-E2B-it-int4.task"

    init {
        initializeTranslator()
        initializeTts()
    }

    private fun initializeTts() {
        ttsHelper = TextToSpeechHelper(
            context = applicationContext,
            onDone = { _uiState.update { it.copy(isPlayingSource = false, isPlayingTarget = false) } },
            onError = { showError("Text-to-speech is not available.") }
        )
    }

    private fun initializeTranslator() {
        viewModelScope.launch {
            val modelFile = File(applicationContext.filesDir, modelName)

            if (modelFile.exists()) {
                gemmaService = GemmaTranslationService(applicationContext, modelFile.absolutePath)
                if (gemmaService?.isInitialized() == true) {
                    _uiState.update { it.copy(isModelReady = true) }
                } else {
                    showError("Translation engine failed to initialize from existing file.")
                }
            } else {
                downloadModel(modelFile)
            }
        }
    }

    /**
     * Downloads the model from the network and saves it to the app's private storage.
     */
    private suspend fun downloadModel(modelFile: File) {
        _uiState.update { it.copy(modelDownloadProgress = 0f) }
        try {
            withContext(Dispatchers.IO) {
                val connection = URL(AppStrings.MODEL_DOWNLOAD_URL).openConnection()
                connection.connect()
                val fileSize = connection.contentLength
                connection.getInputStream().use { input ->
                    FileOutputStream(modelFile).use { output ->
                        val buffer = ByteArray(4 * 1024)
                        var bytesRead: Int
                        var totalBytesRead = 0L
                        while (input.read(buffer).also { bytesRead = it } != -1) {
                            output.write(buffer, 0, bytesRead)
                            totalBytesRead += bytesRead
                            val progress = (totalBytesRead.toFloat() / fileSize.toFloat())
                            withContext(Dispatchers.Main) {
                                _uiState.update { it.copy(modelDownloadProgress = progress) }
                            }
                        }
                    }
                }
            }
            initializeTranslator()
        } catch (e: FileNotFoundException) {
            showError("Model file not found at URL. Please check the link.")
            Log.e("ViewModel", "Model download failed: File not found", e)
        } catch (e: Exception) {
            showError("Failed to download model. Please check your connection.")
            Log.e("ViewModel", "Model download failed", e)
        } finally {
            _uiState.update { it.copy(modelDownloadProgress = null) }
        }
    }

    fun setSourceLanguage(language: String) {
        if (!uiState.value.isModelReady) return
        _uiState.update { it.copy(sourceLanguage = language) }
    }

    fun onTargetLanguageChanged(language: String) {
        if (!uiState.value.isModelReady) return
        _uiState.update { it.copy(
            targetLanguage = language,
            validationErrors = it.validationErrors - ValidationError.TargetLanguageNotSelected
        ) }
    }

    fun onSourceTextChanged(text: String) {
        if (!uiState.value.isModelReady) return
        _uiState.update { it.copy(sourceText = text) }
        if (text.isBlank()) {
            sttHelper?.stopListening()
            ttsHelper?.stop()
            _uiState.update {
                it.copy(
                    sourceLanguage = AppStrings.SELECT_LANGUAGE,
                    targetLanguage = AppStrings.SELECT_LANGUAGE,
                    translatedText = "",
                    isRecording = false,
                    isPlayingSource = false,
                    isPlayingTarget = false,
                    isKeyboardActive = false
                )
            }
        }
    }

    fun showError(message: String) {
        _uiState.update { it.copy(error = message, isLoading = false) }
    }

    fun clearError() {
        _uiState.update { it.copy(error = null) }
    }

    private fun translate() {
        if (gemmaService?.isInitialized() != true) return
        val state = _uiState.value
        if (state.targetLanguage == AppStrings.SELECT_LANGUAGE) {
            _uiState.update { it.copy(validationErrors = it.validationErrors + ValidationError.TargetLanguageNotSelected) }
            return
        }
        if (state.sourceText.isBlank() || state.sourceLanguage == AppStrings.SELECT_LANGUAGE) {
            _uiState.update { it.copy(translatedText = "") }
            return
        }

        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true) }
            gemmaService?.translate(state.sourceText, state.sourceLanguage, state.targetLanguage)
                ?.onSuccess { translation -> _uiState.update { it.copy(translatedText = translation) } }
                ?.onFailure { error -> showError(error.message ?: "Translation failed.") }
            _uiState.update { it.copy(isLoading = false) }
        }
    }

    fun onTranslateClicked() {
        if (!uiState.value.isModelReady) return
        val text = _uiState.value.sourceText
        if (text.isBlank()) return

        if (_uiState.value.targetLanguage == AppStrings.SELECT_LANGUAGE) {
            _uiState.update { it.copy(validationErrors = it.validationErrors + ValidationError.TargetLanguageNotSelected) }
            return
        }

        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, translatedText = "") }
            gemmaService?.detectLanguage(text)
                ?.onSuccess { detectedLang ->
                    val finalSourceLang = if (supportedLanguages.contains(detectedLang)) detectedLang else AppStrings.SELECT_LANGUAGE
                    _uiState.update { it.copy(sourceLanguage = finalSourceLang) }
                    translate()
                }
                ?.onFailure { error -> showError(error.message ?: "Language detection failed.") }
        }
    }

    private fun detectLanguageFromSpeech(text: String) {
        if (!uiState.value.isModelReady) return
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true) }
            gemmaService?.detectLanguage(text)
                ?.onSuccess { detectedLang ->
                    val finalSourceLang = if (supportedLanguages.contains(detectedLang)) detectedLang else AppStrings.SELECT_LANGUAGE
                    val currentState = _uiState.value
                    val newTargetLang = if (finalSourceLang != "English" && currentState.targetLanguage == AppStrings.SELECT_LANGUAGE) {
                        "English"
                    } else {
                        currentState.targetLanguage
                    }
                    _uiState.update {
                        it.copy(
                            sourceLanguage = finalSourceLang,
                            targetLanguage = newTargetLang
                        )
                    }
                }
                ?.onFailure { error -> showError(error.message ?: "Language detection failed.") }
            _uiState.update { it.copy(isLoading = false) }
        }
    }

    fun toggleVoiceRecording() {
        if (!uiState.value.isModelReady) return
        if (_uiState.value.isRecording) {
            _uiState.update { it.copy(isRecording = false) }
            sttHelper?.stopListening()
        } else {
            sttHelper = SpeechToTextHelper(
                context = applicationContext,
                onResult = { text ->
                    _uiState.update { it.copy(sourceText = text) }
                    detectLanguageFromSpeech(text)
                },
                onError = { errorMsg -> showError(errorMsg) }
            )
            val currentSourceLangCode = languageToCodeMap[_uiState.value.sourceLanguage] ?: Locale.getDefault().toLanguageTag()
            sttHelper?.startListening(currentSourceLangCode)
            _uiState.update { it.copy(isRecording = true, isKeyboardActive = false) }
        }
    }

    fun toggleKeyboardActive() {
        if (!uiState.value.isModelReady) return
        _uiState.update { it.copy(isKeyboardActive = !it.isKeyboardActive, isRecording = false) }
    }

    fun playAudio(isSource: Boolean) {
        val state = _uiState.value
        val textToPlay = if (isSource) state.sourceText else state.translatedText
        val langName = if (isSource) state.sourceLanguage else state.targetLanguage

        if (textToPlay.isBlank()) return

        val langCode = languageToCodeMap[langName] ?: Locale.getDefault().toLanguageTag()

        if (state.isPlayingSource || state.isPlayingTarget) {
            ttsHelper?.stop()
        } else {
            _uiState.update {
                if (isSource) it.copy(isPlayingSource = true, isPlayingTarget = false)
                else it.copy(isPlayingTarget = true, isPlayingSource = false)
            }
            ttsHelper?.speak(textToPlay, langCode)
        }
    }

    override fun onCleared() {
        super.onCleared()
        gemmaService?.close()
        ttsHelper?.shutdown()
        sttHelper?.stopListening()
    }

    class Factory(private val context: Context) : ViewModelProvider.Factory {
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            if (modelClass.isAssignableFrom(TranslationViewModel::class.java)) {
                @Suppress("UNCHECKED_CAST")
                return TranslationViewModel(context) as T
            }
            throw IllegalArgumentException("Unknown ViewModel class")
        }
    }
}

// --- Activity ---

class MainActivity : ComponentActivity() {
    private lateinit var viewModel: TranslationViewModel

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val factory = TranslationViewModel.Factory(applicationContext)
        viewModel = ViewModelProvider(this, factory)[TranslationViewModel::class.java]

        setContent {
            VoxterraTheme {
                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    val uiState by viewModel.uiState.collectAsState()
                    val context = LocalContext.current

                    val permissionLauncher = rememberLauncherForActivityResult(
                        contract = ActivityResultContracts.RequestPermission()
                    ) { isGranted ->
                        if (isGranted) viewModel.toggleVoiceRecording()
                        else viewModel.showError("Microphone permission is required for voice input.")
                    }

                    if (!uiState.isModelReady) {
                        ModelLoadingScreen(progress = uiState.modelDownloadProgress)
                    } else {
                        VoxterraApp(
                            uiState = uiState,
                            onSourceTextChange = viewModel::onSourceTextChanged,
                            onSourceLangChange = viewModel::setSourceLanguage,
                            onTargetLangChange = viewModel::onTargetLanguageChanged,
                            onMicClick = {
                                if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                                    viewModel.toggleVoiceRecording()
                                } else {
                                    permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                }
                            },
                            onPlaySource = { viewModel.playAudio(isSource = true) },
                            onPlayTarget = { viewModel.playAudio(isSource = false) },
                            onClearError = viewModel::clearError,
                            onToggleKeyboard = viewModel::toggleKeyboardActive,
                            onTranslateClick = viewModel::onTranslateClicked
                        )
                    }
                }
            }
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_ASSIST) {
            viewModel.toggleVoiceRecording()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }
}


// --- Main App UI ---

@Composable
fun ModelLoadingScreen(progress: Float?) {
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text("Downloading Gemma 3n model...", style = MaterialTheme.typography.titleMedium)
            Spacer(modifier = Modifier.height(16.dp))
            if (progress != null) {
                LinearProgressIndicator(progress = { progress })
            } else {
                CircularProgressIndicator()
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VoxterraApp(
    uiState: TranslationUiState,
    onSourceTextChange: (String) -> Unit,
    onSourceLangChange: (String) -> Unit,
    onTargetLangChange: (String) -> Unit,
    onMicClick: () -> Unit,
    onPlaySource: () -> Unit,
    onPlayTarget: () -> Unit,
    onClearError: () -> Unit,
    onToggleKeyboard: () -> Unit,
    onTranslateClick: () -> Unit
) {
    var sourceLanguageExpanded by remember { mutableStateOf(false) }
    var targetLanguageExpanded by remember { mutableStateOf(false) }
    val focusManager = LocalFocusManager.current
    val focusRequester = remember { FocusRequester() }

    val snackbarHostState = remember { SnackbarHostState() }
    LaunchedEffect(uiState.error) {
        if (uiState.error != null) {
            snackbarHostState.showSnackbar(message = uiState.error, duration = SnackbarDuration.Short)
            onClearError()
        }
    }

    Scaffold(snackbarHost = { SnackbarHost(snackbarHostState) }) { padding ->
        Column(
            modifier = Modifier.fillMaxSize().background(Color(0xFFF3F4F6)).padding(padding).padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Image(
                painter = painterResource(id = R.drawable.voxterra_logo),
                contentDescription = "Voxterra Logo",
                modifier = Modifier.fillMaxWidth().height(AppDimens.HeaderHeight).padding(vertical = 16.dp),
                contentScale = ContentScale.Fit
            )

            Box(modifier = Modifier.fillMaxWidth().weight(1f)) {
                Card(
                    modifier = Modifier.fillMaxSize(),
                    colors = CardDefaults.cardColors(containerColor = Color.White),
                    elevation = CardDefaults.cardElevation(defaultElevation = 4.dp)
                ) {
                    Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
                        // --- Source Section ---
                        LanguageRow(
                            label = "Source Language:",
                            selectedLanguage = uiState.sourceLanguage,
                            expanded = sourceLanguageExpanded,
                            onExpandedChange = { sourceLanguageExpanded = it },
                            onLanguageSelected = {
                                onSourceLangChange(it)
                                sourceLanguageExpanded = false
                            },
                            isError = false
                        )

                        Spacer(modifier = Modifier.height(16.dp))

                        OutlinedTextField(
                            value = uiState.sourceText,
                            onValueChange = onSourceTextChange,
                            modifier = Modifier.fillMaxWidth().height(AppDimens.TextFieldHeight).focusRequester(focusRequester),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = MaterialTheme.colorScheme.outline,
                                unfocusedBorderColor = MaterialTheme.colorScheme.outline
                            ),
                            placeholder = { Text("Enter text to translate...") },
                            trailingIcon = {
                                if (uiState.sourceText.isNotEmpty()) {
                                    IconButton(onClick = { onSourceTextChange("") }) {
                                        Icon(Icons.Default.Clear, contentDescription = "Clear text")
                                    }
                                }
                            }
                        )

                        Spacer(modifier = Modifier.height(16.dp))

                        ActionButtonsRow(
                            onTypeClick = {
                                if (!uiState.isKeyboardActive) focusRequester.requestFocus() else focusManager.clearFocus()
                                onToggleKeyboard()
                            },
                            onSpeakClick = onMicClick,
                            onPlayClick = onPlaySource,
                            isTypeActive = uiState.isKeyboardActive,
                            isSpeakActive = uiState.isRecording,
                            isPlayActive = uiState.isPlayingSource
                        )

                        Spacer(modifier = Modifier.height(16.dp))

                        Button(
                            onClick = onTranslateClick,
                            modifier = Modifier.fillMaxWidth().height(AppDimens.ButtonHeight),
                            enabled = !uiState.isLoading && uiState.sourceText.isNotBlank()
                        ) {
                            Icon(
                                painter = painterResource(id = R.drawable.ic_translate),
                                contentDescription = "Translate Icon",
                                modifier = Modifier.size(24.dp)
                            )
                            Spacer(modifier = Modifier.width(AppDimens.PaddingSmall))
                            Text("Translate", fontSize = 16.sp)
                        }

                        Spacer(modifier = Modifier.height(16.dp))

                        // --- Target Section ---
                        LanguageRow(
                            label = "Translate to:",
                            selectedLanguage = uiState.targetLanguage,
                            expanded = targetLanguageExpanded,
                            onExpandedChange = { targetLanguageExpanded = it },
                            onLanguageSelected = {
                                onTargetLangChange(it)
                                targetLanguageExpanded = false
                            },
                            isError = uiState.validationErrors.contains(ValidationError.TargetLanguageNotSelected)
                        )

                        Spacer(modifier = Modifier.height(16.dp))

                        OutlinedTextField(
                            value = uiState.translatedText,
                            onValueChange = { /* Read Only */ },
                            readOnly = true,
                            modifier = Modifier.fillMaxWidth().height(AppDimens.SelectedLanguageTextFieldHeight),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = MaterialTheme.colorScheme.outline,
                                unfocusedBorderColor = MaterialTheme.colorScheme.outline
                            ),
                            placeholder = { Text("Translation will appear here...") }
                        )

                        Spacer(modifier = Modifier.height(16.dp))

                        Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                            ActionButton(
                                text = "Play",
                                icon = Icons.Default.PlayArrow,
                                onClick = onPlayTarget,
                                isActive = uiState.isPlayingTarget,
                            )
                        }
                    }
                }

                // Loading overlay
                if (uiState.isLoading) {
                    Surface(
                        modifier = Modifier.fillMaxSize(),
                        color = Color.Black.copy(alpha = 0.5f)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            CircularProgressIndicator()
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LanguageRow(
    label: String,
    selectedLanguage: String,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    onLanguageSelected: (String) -> Unit,
    isError: Boolean
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(text = label, fontSize = 14.sp, color = Color(0xFF333333))

        ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = onExpandedChange) {
            OutlinedTextField(
                value = selectedLanguage,
                onValueChange = {},
                readOnly = true,
                trailingIcon = { Icon(Icons.Default.ArrowDropDown, "Dropdown") },
                modifier = Modifier.width(AppDimens.DropdownWidth).menuAnchor(),
                isError = isError,
                supportingText = if (isError) { { Text("Required") } } else null,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = MaterialTheme.colorScheme.outline,
                    unfocusedBorderColor = MaterialTheme.colorScheme.outline,
                )
            )

            ExposedDropdownMenu(expanded = expanded, onDismissRequest = { onExpandedChange(false) }) {
                supportedLanguages.forEach { language ->
                    DropdownMenuItem(
                        text = { Text(language) },
                        onClick = { onLanguageSelected(language) }
                    )
                }
            }
        }
    }
}

@Composable
fun ActionButtonsRow(
    onTypeClick: () -> Unit,
    onSpeakClick: () -> Unit,
    onPlayClick: () -> Unit,
    isTypeActive: Boolean,
    isSpeakActive: Boolean,
    isPlayActive: Boolean,
    typeEnabled: Boolean = true,
    speakEnabled: Boolean = true
) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
        ActionButton(
            text = "Type",
            icon = painterResource(id = R.drawable.ic_keyboard),
            onClick = onTypeClick,
            isActive = isTypeActive,
            enabled = typeEnabled
        )
        ActionButton(
            text = "Speak",
            icon = if (isSpeakActive) painterResource(id = R.drawable.ic_mic) else painterResource(id = R.drawable.ic_mic_off),
            onClick = onSpeakClick,
            isActive = isSpeakActive,
            enabled = speakEnabled
        )
        ActionButton(
            text = "Play",
            icon = Icons.Default.PlayArrow,
            onClick = onPlayClick,
            isActive = isPlayActive,
            enabled = true
        )
    }
}

@Composable
fun ActionButton(
    text: String,
    icon: Any,
    onClick: () -> Unit,
    isActive: Boolean,
    enabled: Boolean = true
) {
    val containerColor = if (isActive) MaterialTheme.colorScheme.primary else Color.White
    val contentColor = if (isActive) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface

    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.height(AppDimens.ButtonHeight).widthIn(min = AppDimens.ButtonWidth),
        colors = ButtonDefaults.buttonColors(
            containerColor = containerColor,
            contentColor = contentColor,
            disabledContainerColor = Color.White.copy(alpha = 0.6f),
            disabledContentColor = Color.Gray.copy(alpha = 0.7f)
        ),
        border = BorderStroke(1.dp, if (enabled) MaterialTheme.colorScheme.outline else MaterialTheme.colorScheme.surfaceVariant),
        contentPadding = PaddingValues(horizontal = 8.dp)
    ) {
        when (icon) {
            is androidx.compose.ui.graphics.vector.ImageVector -> Icon(imageVector = icon, contentDescription = text, tint = contentColor, modifier = Modifier.size(16.dp))
            is androidx.compose.ui.graphics.painter.Painter -> Icon(painter = icon, contentDescription = text, tint = contentColor, modifier = Modifier.size(16.dp))
        }
        Spacer(modifier = Modifier.width(4.dp))
        Text(text = text, color = contentColor, fontSize = 12.sp)
    }
}

@Composable
fun VoxterraTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = lightColorScheme(
            primary = Color(0xFF6B21A8),
            onPrimary = Color.White,
            secondary = Color(0xFFA855F7),
            onSecondary = Color.White,
            background = Color(0xFFF3F4F6),
            surface = Color.White,
            onSurface = Color(0xFF1F2937),
            surfaceVariant = Color(0xFFE5E7EB),
            onSurfaceVariant = Color(0xFF4B5563),
            tertiary = Color(0xFF6B21A8),
            onTertiary = Color.White,
            outline = Color(0xFFD1D5DB)
        ),
        typography = MaterialTheme.typography,
        content = content
    )
}

@Preview(showBackground = true)
@Composable
fun VoxterraAppPreview() {
    VoxterraTheme {
        VoxterraApp(
            uiState = TranslationUiState(
                isRecording = true,
                validationErrors = setOf(ValidationError.TargetLanguageNotSelected)
            ),
            onSourceTextChange = {}, onSourceLangChange = {}, onTargetLangChange = {}, onMicClick = {},
            onPlaySource = {}, onPlayTarget = {}, onClearError = {}, onToggleKeyboard = {}, onTranslateClick = {}
        )
    }
}
