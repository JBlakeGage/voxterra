# VoxTerra Android Translation App

## 1. Overview

VoxTerra is a modern, on-device translation application for Android, built entirely with Kotlin and Jetpack Compose. It leverages the power of Google's Gemma 3N large language model, running locally on the device via the MediaPipe framework, to provide real-time language detection and translation without needing an internet connection.

This codebase serves as an example of a production-ready, ML-powered mobile application, incorporating best practices for state management, user interface design, and interaction with native Android services.

---

## 2. Core Technologies

- **Language:** Kotlin
- **UI Toolkit:** Jetpack Compose (Material 3)
- **Architecture:** MVVM (Model-View-ViewModel) with a single `Activity` structure.
- **State Management:** Kotlin Flows and `StateFlow` for reactive UI updates.
- **On-Device AI:**
   - **Model:** Gemma 3N (`gemma-3n-E2B-it-int4.task`)
   - **Inference Engine:** Google MediaPipe (`LlmInference` task)
- **Native Services:**
   - Android `TextToSpeech` for audio playback.
   - Android `SpeechRecognizer` for voice input.

---

## 3. Codebase Structure

The application logic is contained within a single file, `MainActivity.kt`, which is organized into several key components:

### Key Classes & Objects

- **`GemmaTranslationService`**: The core of the AI functionality. This class is responsible for:
   - Loading the Gemma `.task` model from the app's assets into a private cache.
   - Initializing the MediaPipe `LlmInference` engine.
   - Constructing specific prompts for language detection and translation.
   - Executing inference on the model in a thread-safe manner using a `Mutex`.

- **`TextToSpeechHelper` & `SpeechToTextHelper`**: These classes act as wrappers around the native Android TTS and STT engines, simplifying their use and providing clean callback-based interfaces for the ViewModel.

- **`TranslationViewModel`**: The brain of the application. It follows the MVVM pattern and is responsible for:
   - Holding the UI state in a `StateFlow<TranslationUiState>`.
   - Handling all user events (button clicks, text changes).
   - Coordinating the actions of the `GemmaTranslationService`, `TextToSpeechHelper`, and `SpeechToTextHelper`.
   - Managing the application's business logic (e.g., when to trigger a translation, how to handle errors).

- **`MainActivity`**: The app's single entry point. Its primary role is to create the `TranslationViewModel` and set up the Jetpack Compose UI.

- **`VoxterraApp` (Composable)**: The root composable function that builds the entire user interface. It is **stateless**, meaning it only displays the data provided by the `TranslationUiState` and sends all user events up to the ViewModel to be handled.

---

## 4. Functional Flow Charts

### Text Translation Flow

This diagram illustrates the process when a user types text and manually presses the "Translate" button.

```mermaid
graph TD
    A[User types text in Source Field] --> B{onSourceTextChanged};
    B --> C[ViewModel updates sourceText in UiState];
    C --> D[UI recomposes to show new text];
    E[User presses "Translate" button] --> F{onTranslateClicked};
    F --> G[ViewModel shows loading spinner];
    G --> H[GemmaTranslationService: detectLanguage];
    H --> I[ViewModel updates sourceLanguage in UiState];
    I --> J[GemmaTranslationService: translate];
    J --> K[ViewModel updates translatedText in UiState];
    K --> L[ViewModel hides loading spinner];
    L --> M[UI recomposes to show translation];
```

### Speech Input Flow
This diagram illustrates the process when a user presses the "Speak" button.


```mermaid
graph TD
    A[User presses "Speak" button] --> B{toggleVoiceRecording};
    B --> C[SpeechToTextHelper: startListening];
    C --> D[User speaks a phrase];
    D --> E[STT engine transcribes audio to text];
    E --> F{onResult callback};
    F --> G[ViewModel updates sourceText with transcription];
    G --> H[ViewModel calls detectLanguageFromSpeech];
    H --> I[GemmaTranslationService: detectLanguage];
    I --> J[ViewModel updates sourceLanguage dropdown];
    J --> K[If non-English, ViewModel defaults target to English];
```

## 5. Setup and Build
To build and run this project, follow these steps:

Get the Model: Download the `gemma-3n-E2B-it-int4.task` file from an official source (e.g., Kaggle).

Place the Model: Place the downloaded .task file inside the `app/src/main/assets/` directory.

Configure Build: Ensure your app-level build.gradle.kts file has the following block to prevent the model from being compressed:


```
androidResources {
    noCompress += "task"
}
```
Update AndroidManifest: Add the `<queries>` block to your AndroidManifest.xml to allow the app to find the speech recognition service:


```
<queries>
    <intent>
        <action android:name="android.speech.RecognitionService" />
    </intent>
</queries>
```
Build and Run: The application should now build and run correctly. The first time it launches, it will copy the model from the assets to its private cache, which may take a moment.