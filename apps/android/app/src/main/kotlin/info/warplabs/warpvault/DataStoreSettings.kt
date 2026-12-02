package info.warplabs.warpvault

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import java.io.IOException

private val Context.dataStore by preferencesDataStore("settings")

class DataStoreSettings(private val context: Context) : Store {
    private val server = stringPreferencesKey("server")
    private val token = stringPreferencesKey("token")
    private val theme = stringPreferencesKey("theme")
    private val dynamic = booleanPreferencesKey("dynamic_color")
    private val history = stringPreferencesKey("history")

    override suspend fun load(): Pair<Settings, String> {
        val p = context.dataStore.data.catch { if (it is IOException) emit(emptyPreferences()) else throw it }.first()
        return Settings(
            server = p[server] ?: "",
            token = p[token] ?: "",
            theme = ThemeMode.entries.firstOrNull { it.name == p[theme] } ?: ThemeMode.System,
            dynamicColor = p[dynamic] ?: true,
        ) to (p[history] ?: "[]")
    }

    override suspend fun saveSettings(settings: Settings) {
        context.dataStore.edit {
            it[server] = settings.server
            it[token] = settings.token
            it[theme] = settings.theme.name
            it[dynamic] = settings.dynamicColor
        }
    }

    override suspend fun saveHistory(json: String) {
        context.dataStore.edit { it[history] = json }
    }
}
