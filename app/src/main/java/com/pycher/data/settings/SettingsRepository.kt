package com.pycher.data.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.pycher.data.network.AppDns
import com.pycher.data.network.DnsProvider
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

enum class ThemeMode { SYSTEM, LIGHT, DARK }

data class Settings(
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val dnsProvider: DnsProvider = DnsProvider.SYSTEM,
)

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "pycher_settings")

class SettingsRepository(private val context: Context) {

    private object Keys {
        val THEME = stringPreferencesKey("theme_mode")
        val DNS_PROVIDER = stringPreferencesKey("dns_provider")
    }

    val settings: Flow<Settings> = context.dataStore.data.map { prefs ->
        Settings(
            themeMode = prefs[Keys.THEME]?.let { runCatching { ThemeMode.valueOf(it) }.getOrNull() }
                ?: ThemeMode.SYSTEM,
            dnsProvider = prefs[Keys.DNS_PROVIDER]?.let { DnsProvider.fromName(it) } ?: DnsProvider.SYSTEM,
        )
    }

    suspend fun setThemeMode(mode: ThemeMode) {
        context.dataStore.edit { it[Keys.THEME] = mode.name }
    }

    suspend fun setDnsProvider(provider: DnsProvider) {
        context.dataStore.edit { it[Keys.DNS_PROVIDER] = provider.name }
        // Apply immediately; existing OkHttp clients consult AppDns on their next hostname lookup.
        AppDns.select(provider)
    }
}
