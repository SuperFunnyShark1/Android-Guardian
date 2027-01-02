import java.util.Properties

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.compose) apply false
}

// Permanent signing key shared by :app and :wear, debug and release. The values come from the gitignored
// android/keystore.properties. There is no fallback to the per-PC debug.keystore: an APK signed with that
// key cannot update the installed app, and the watch app would stop talking to the phone app.
val keystorePropertiesFile = file("keystore.properties")
val keystoreProperties = Properties().apply {
    if (keystorePropertiesFile.isFile) keystorePropertiesFile.inputStream().use { load(it) }
}

fun resolveKeystorePath(raw: String): File {
    val home = System.getProperty("user.home")
    val expanded = raw.trim()
        .replace("%USERPROFILE%", home, ignoreCase = true)
        .replace(Regex("^~(?=[/\\\\]|$)"), Regex.escapeReplacement(home))
    return file(expanded) // a relative path is resolved from android/
}

val signingKeys = listOf("storeFile", "storePassword", "keyAlias", "keyPassword")
val missingSigningKeys = signingKeys.filter { key ->
    keystoreProperties.getProperty(key).let { it.isNullOrBlank() || it == "CHANGE_ME" }
}
val signingProblem: String? = when {
    !keystorePropertiesFile.isFile -> "$keystorePropertiesFile is missing."
    missingSigningKeys.isNotEmpty() -> "$keystorePropertiesFile has no value for: ${missingSigningKeys.joinToString()}."
    else -> resolveKeystorePath(keystoreProperties.getProperty("storeFile"))
        .takeUnless { it.isFile }
        ?.let { "The signing keystore $it is missing." }
}

// Read by :app and :wear; null when signing is not set up
extra["guardianSigning"] = if (signingProblem != null) null else signingKeys.associateWith { key ->
    val value = keystoreProperties.getProperty(key)
    if (key == "storeFile") resolveKeystorePath(value).path else value
}

// Fail before compiling, and only when an APK or bundle will be signed, so JVM unit tests run without the key
val signedOutputTask = Regex("(package|validateSigning)(Debug|Release)(AndroidTest)?|sign(Debug|Release)Bundle")
gradle.taskGraph.whenReady {
    if (signingProblem != null && allTasks.any { signedOutputTask.matches(it.name) }) {
        throw GradleException(
            "$signingProblem\n" +
                "Android Guardian APKs are only signed with the permanent key, never with debug.keystore.\n" +
                "Restore it with: powershell -ExecutionPolicy Bypass -File .\\scripts\\restore_keystore.ps1"
        )
    }
}
