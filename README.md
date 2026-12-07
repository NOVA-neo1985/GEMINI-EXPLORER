# GEMINI EXPLORER

Native Android (Kotlin + Jetpack Compose) app that connects to the official Gemini API with your own
API key, lists every model the key can access (`GET /v1beta/models`, paginated) and shows the metadata
Google actually returns. Optional test prompts use `POST /v1beta/{model}:generateContent`.

- Package: `com.gemini.explorer` · minSdk 26 · target/compile SDK 35 · JVM 17
- Key storage: AES-256-GCM key in the Android Keystore; ciphertext only in app-private storage
- Key is sent only in the `x-goog-api-key` header to `generativelanguage.googleapis.com`, never logged

## Build
GitHub: push to `main` -> Actions -> "Build GEMINI EXPLORER APK" -> download artifact `GEMINI-EXPLORER-debug-apk`.
Local: `gradle assembleDebug` (Gradle 8.9, JDK 17) -> `app/build/outputs/apk/debug/app-debug.apk`.
