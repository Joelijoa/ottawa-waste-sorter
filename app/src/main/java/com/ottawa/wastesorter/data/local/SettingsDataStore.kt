package com.ottawa.wastesorter.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.ottawa.wastesorter.BuildConfig
import com.ottawa.wastesorter.core.common.SecretBox
import com.ottawa.wastesorter.domain.model.AppSettings
import com.ottawa.wastesorter.domain.repository.SettingsRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "settings")

/** Préférences locales (DataStore). La langue est gérée par AppCompat (sélecteur de langue par application). */
class SettingsDataStore(private val context: Context) : SettingsRepository {

    private object Keys {
        val BACKEND_URL = stringPreferencesKey("backend_url")
        val SAVE_THUMBNAILS = booleanPreferencesKey("save_thumbnails")
        val RECENT_SEARCHES = stringPreferencesKey("recent_searches")
        /** Clé Gemini chiffrée (Android Keystore) et ses 4 derniers caractères, pour l'affichage. */
        val GEMINI_KEY = stringPreferencesKey("gemini_key_enc")
        val GEMINI_KEY_HINT = stringPreferencesKey("gemini_key_hint")
    }

    override val settings: Flow<AppSettings> = context.dataStore.data.map { prefs ->
        AppSettings(
            backendUrl = prefs[Keys.BACKEND_URL] ?: BuildConfig.DEFAULT_BACKEND_URL,
            saveThumbnails = prefs[Keys.SAVE_THUMBNAILS] ?: true,
            recentSearches = prefs[Keys.RECENT_SEARCHES]?.split(SEPARATOR)?.filter { it.isNotBlank() }.orEmpty(),
            geminiKeyHint = prefs[Keys.GEMINI_KEY_HINT]?.takeIf { prefs[Keys.GEMINI_KEY] != null },
        )
    }

    override suspend fun current(): AppSettings = settings.first()

    override suspend fun setBackendUrl(url: String) {
        context.dataStore.edit { it[Keys.BACKEND_URL] = url.trim() }
    }

    override suspend fun setSaveThumbnails(enabled: Boolean) {
        context.dataStore.edit { it[Keys.SAVE_THUMBNAILS] = enabled }
    }

    override suspend fun geminiKey(): String? =
        context.dataStore.data.first()[Keys.GEMINI_KEY]?.let { SecretBox.decrypt(it) }?.takeIf { it.isNotBlank() }

    override suspend fun setGeminiKey(key: String?) {
        val clean = key?.trim().orEmpty()
        context.dataStore.edit { prefs ->
            if (clean.isEmpty()) {
                prefs.remove(Keys.GEMINI_KEY)
                prefs.remove(Keys.GEMINI_KEY_HINT)
            } else {
                prefs[Keys.GEMINI_KEY] = SecretBox.encrypt(clean)
                prefs[Keys.GEMINI_KEY_HINT] = clean.takeLast(4)
            }
        }
    }

    /** Garde les 5 dernières recherches, la plus récente en premier, sans doublon. */
    override suspend fun addRecentSearch(query: String) {
        val q = query.trim().replace(SEPARATOR, " ").take(60)
        if (q.isEmpty()) return
        context.dataStore.edit { prefs ->
            val current = prefs[Keys.RECENT_SEARCHES]?.split(SEPARATOR)?.filter { it.isNotBlank() }.orEmpty()
            val updated = (listOf(q) + current.filterNot { it.equals(q, ignoreCase = true) }).take(5)
            prefs[Keys.RECENT_SEARCHES] = updated.joinToString(SEPARATOR)
        }
    }

    private companion object {
        const val SEPARATOR = "\u001F"
    }
}
