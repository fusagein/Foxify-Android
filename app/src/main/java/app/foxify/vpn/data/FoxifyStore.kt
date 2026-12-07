package app.foxify.vpn.data

import android.content.Context
import android.content.SharedPreferences
import app.foxify.vpn.model.AccountSession
import app.foxify.vpn.model.ActivityLogEntry
import app.foxify.vpn.model.AppLanguage
import app.foxify.vpn.model.DnsPreset
import app.foxify.vpn.model.FoxifySettings
import app.foxify.vpn.model.GuardianEntitlement
import app.foxify.vpn.model.IpMode
import app.foxify.vpn.model.LogLevel
import app.foxify.vpn.model.ProxyPass
import app.foxify.vpn.security.AndroidKeystoreCipher
import app.foxify.vpn.security.LogSanitizer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

/**
 * Central state persistence for Foxify Android:
 * - Non-sensitive user preferences (`FoxifySettings`) stored in `foxify_prefs`.
 * - Sensitive account & Guardian tokens encrypted via `AndroidKeystoreCipher` (AES-256-GCM)
 *   before storage in `foxify_secure_prefs`.
 * - Sanitized ring buffer of `ActivityLogEntry` (zero secrets, tokens, or traffic contents).
 */
class FoxifyStore(context: Context) {

    companion object {
        private const val PREFS_NAME = "foxify_prefs"
        private const val SECURE_PREFS_NAME = "foxify_secure_prefs"
        private const val KEY_SETTINGS_JSON = "settings_v1"
        private const val KEY_SETTINGS_SCHEMA_VERSION = "settings_schema_version"
        private const val CURRENT_SETTINGS_SCHEMA_VERSION = 2
        private const val KEY_LOGS_JSON = "activity_logs_v1"
        private const val KEY_ENTITLEMENT_JSON = "entitlement_v1"
        private const val KEY_ENCRYPTED_SESSION = "enc_account_session_v1"
        private const val KEY_ENCRYPTED_PASS = "enc_proxy_pass_v1"
        private const val MAX_LOG_ENTRIES = 200
    }

    private val appContext = context.applicationContext
    private val prefs: SharedPreferences =
        appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val securePrefs: SharedPreferences =
        appContext.getSharedPreferences(SECURE_PREFS_NAME, Context.MODE_PRIVATE)
    private val keystoreCipher = AndroidKeystoreCipher()
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val logIdSeq = AtomicLong(System.currentTimeMillis())
    private val lock = Any()

    private val _settings = MutableStateFlow(loadInitialSettings())
    val settings: StateFlow<FoxifySettings> = _settings.asStateFlow()

    private val _account = MutableStateFlow(loadAccountSession())
    val account: StateFlow<AccountSession?> = _account.asStateFlow()

    private val _entitlement = MutableStateFlow(loadEntitlement())
    val entitlement: StateFlow<GuardianEntitlement?> = _entitlement.asStateFlow()

    private val _logs = MutableStateFlow(loadLogs())
    val logs: StateFlow<List<ActivityLogEntry>> = _logs.asStateFlow()

    private fun loadInitialSettings(): FoxifySettings {
        val raw = prefs.getString(KEY_SETTINGS_JSON, null)
        val storedSchema = prefs.getInt(KEY_SETTINGS_SCHEMA_VERSION, 1)
        var decoded = if (!raw.isNullOrBlank()) {
            try {
                json.decodeFromString<FoxifySettings>(raw)
            } catch (_: Exception) {
                FoxifySettings()
            }
        } else {
            FoxifySettings()
        }

        // One-time migration for pre-build7 persisted settings that still held legacy
        // (DUAL_STACK, MTU 1400, CLOUDFLARE) defaults known to cause IPv6 502s and PMTU stalls.
        if (storedSchema < CURRENT_SETTINGS_SCHEMA_VERSION) {
            if (!raw.isNullOrBlank()) {
                decoded = decoded.copy(
                    ipMode = if (decoded.ipMode == IpMode.DUAL_STACK) IpMode.IPV4_ONLY else decoded.ipMode,
                    mtu = if (decoded.mtu == 1400) 1280 else decoded.mtu.coerceIn(1280, 1500),
                    dnsPreset = if (decoded.dnsPreset == DnsPreset.CLOUDFLARE) DnsPreset.GOOGLE else decoded.dnsPreset
                )
                prefs.edit()
                    .putString(KEY_SETTINGS_JSON, json.encodeToString(decoded))
                    .putInt(KEY_SETTINGS_SCHEMA_VERSION, CURRENT_SETTINGS_SCHEMA_VERSION)
                    .apply()
            } else {
                prefs.edit()
                    .putInt(KEY_SETTINGS_SCHEMA_VERSION, CURRENT_SETTINGS_SCHEMA_VERSION)
                    .apply()
            }
        }

        if (!decoded.languageExplicitlySet) {
            val sysLang = Locale.getDefault().language.lowercase(Locale.ROOT)
            val detected = if (sysLang.startsWith("fa")) AppLanguage.FA else AppLanguage.EN
            return decoded.copy(language = detected)
        }
        return decoded
    }

    fun updateSettings(transform: (FoxifySettings) -> FoxifySettings) {
        synchronized(lock) {
            val updated = transform(_settings.value).let { s ->
                s.copy(mtu = s.mtu.coerceIn(1280, 1500))
            }
            _settings.value = updated
            prefs.edit().putString(KEY_SETTINGS_JSON, json.encodeToString(updated)).apply()
        }
    }

    private fun loadAccountSession(): AccountSession? {
        val enc = securePrefs.getString(KEY_ENCRYPTED_SESSION, null) ?: return null
        val plain = keystoreCipher.decryptFromBase64(enc) ?: return null
        return try {
            json.decodeFromString<AccountSession>(plain)
        } catch (_: Exception) {
            null
        }
    }

    fun saveAccountSession(session: AccountSession) {
        synchronized(lock) {
            val serialized = json.encodeToString(session)
            val encrypted = keystoreCipher.encryptToBase64(serialized)
            securePrefs.edit().putString(KEY_ENCRYPTED_SESSION, encrypted).commit()
            _account.value = session
        }
    }

    fun saveProxyPass(pass: ProxyPass) {
        synchronized(lock) {
            val serialized = json.encodeToString(pass)
            val encrypted = keystoreCipher.encryptToBase64(serialized)
            securePrefs.edit().putString(KEY_ENCRYPTED_PASS, encrypted).commit()
        }
    }

    fun loadCachedProxyPass(): ProxyPass? {
        val enc = securePrefs.getString(KEY_ENCRYPTED_PASS, null) ?: return null
        val plain = keystoreCipher.decryptFromBase64(enc) ?: return null
        return try {
            json.decodeFromString<ProxyPass>(plain)
        } catch (_: Exception) {
            null
        }
    }

    fun saveEntitlement(entitlement: GuardianEntitlement?) {
        synchronized(lock) {
            _entitlement.value = entitlement
            if (entitlement == null) {
                prefs.edit().remove(KEY_ENTITLEMENT_JSON).apply()
            } else {
                prefs.edit().putString(KEY_ENTITLEMENT_JSON, json.encodeToString(entitlement)).apply()
            }
        }
    }

    private fun loadEntitlement(): GuardianEntitlement? {
        val raw = prefs.getString(KEY_ENTITLEMENT_JSON, null) ?: return null
        return try {
            json.decodeFromString<GuardianEntitlement>(raw)
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Securely wipes all encrypted session tokens, cached proxy passes, entitlement metadata,
     * and rotates/deletes the Android Keystore master key alias.
     */
    fun wipeCredentials() {
        synchronized(lock) {
            securePrefs.edit()
                .remove(KEY_ENCRYPTED_SESSION)
                .remove(KEY_ENCRYPTED_PASS)
                .clear()
                .commit()
            keystoreCipher.deleteMasterKey()
            prefs.edit().remove(KEY_ENTITLEMENT_JSON).commit()
            _account.value = null
            _entitlement.value = null
        }
    }

    fun appendLog(level: LogLevel, category: String, rawMessage: String) {
        val cleanMessage = LogSanitizer.sanitize(rawMessage.trim())
        if (cleanMessage.isEmpty()) return
        synchronized(lock) {
            val entry = ActivityLogEntry(
                id = logIdSeq.incrementAndGet(),
                timestampEpochMs = System.currentTimeMillis(),
                level = level,
                category = category.take(24),
                message = cleanMessage.take(500)
            )
            val updated = (listOf(entry) + _logs.value).take(MAX_LOG_ENTRIES)
            _logs.value = updated
            try {
                prefs.edit().putString(KEY_LOGS_JSON, json.encodeToString(updated)).apply()
            } catch (_: Exception) {
                // Ignore non-critical log persistence failure
            }
        }
    }

    fun clearLogs() {
        synchronized(lock) {
            _logs.value = emptyList()
            prefs.edit().remove(KEY_LOGS_JSON).apply()
        }
    }

    private fun loadLogs(): List<ActivityLogEntry> {
        val raw = prefs.getString(KEY_LOGS_JSON, null) ?: return emptyList()
        return try {
            json.decodeFromString<List<ActivityLogEntry>>(raw)
        } catch (_: Exception) {
            emptyList()
        }
    }
}
