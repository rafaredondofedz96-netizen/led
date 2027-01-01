package com.example.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.ble.ColorOrder
import com.example.ble.ProtocolProfile
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.symphonyDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "symphony_prefs"
)

enum class CoverSyncStyle(val id: String, val label: String, val description: String) {
    LATIDO(
        "latido",
        "Latido (1 Color)",
        "Sube y baja la intensidad progresivamente con el color elegido de la canción",
    ),
    FLUJO_SUAVE(
        "flujo_suave",
        "Flujo Suave",
        "Transición progresiva y fluida sin saltos entre los colores neón de la portada",
    ),
    FIJO(
        "fijo",
        "Color Fijo",
        "Mantiene el color seleccionado estable con cambio suave entre canciones",
    );

    companion object {
        fun fromId(id: String?): CoverSyncStyle = when (id) {
            "fijo", "solid" -> FIJO
            "flujo_suave", "tri_flow", "dual", "aurora", "drift", "zones", "night" -> FLUJO_SUAVE
            else -> LATIDO
        }
    }
}

enum class PulseWaveform(val id: String, val label: String, val description: String) {
    SMOOTH_WAVE("wave", "Onda Suave", "Subida y bajada progresiva continua"),
    DOUBLE_HEARTBEAT("double", "Latido Doble", "Doble pulso rítmico tipo corazón sin cortes"),
    DEEP_BREATH("breath", "Respiración", "Sube suave, sostiene arriba y baja profundo");

    companion object {
        fun fromId(id: String?): PulseWaveform =
            entries.firstOrNull { it.id == id } ?: SMOOTH_WAVE
    }
}

data class SavedBleDevice(
    val address: String,
    val name: String,
)

data class SavedAppPrefs(
    val clientId: String = "",
    val clientSecret: String = "",
    val accessToken: String = "",
    val refreshToken: String = "",
    val expiresAtMs: Long = 0L,
    val spotifyUserName: String = "",
    val savedBleDevices: List<SavedBleDevice> = emptyList(),
    val protocolId: String = "AUTO",
    val colorOrder: ColorOrder = ColorOrder.RGB,
    val deviceProfiles: Map<String, ProtocolProfile> = emptyMap(),
    val deviceColorOrders: Map<String, ColorOrder> = emptyMap(),
    val strip7bColorOrder: ColorOrder? = null,
    val footwell7eColorOrder: ColorOrder? = null,
    val pureLedCalibration: Boolean = true,
    val stripBalancePercent: Int = 0,
    val ultraStableLongStrips: Boolean = true,
    val powerOn: Boolean = true,
    val brightness: Int = 85,
    val effectSpeed: Int = 55,
    val transitionSpeed: Int = 50,
    val colorSmoothingSpeed: Int = 38,
    val pulseMinBrightness: Int = 12,
    val pulseWaveform: PulseWaveform = PulseWaveform.SMOOTH_WAVE,
    val flowThreeColors: Boolean = true,
    val flowPulseDepth: Int = 15,
    val syncBeatToMusic: Boolean = true,
    val beatHalfTime: Boolean = true,
    val trackColorSlots: Map<String, Int> = emptyMap(),
    val syncEnabled: Boolean = true,
    val coverSyncStyle: CoverSyncStyle = CoverSyncStyle.LATIDO,
    val manualColorArgb: Int = 0xFF00E1FF.toInt(),
    val manualEffectActive: Boolean = false,
    val lastLiveLedArgb: Int = 0xFF00E1FF.toInt(),
    val activeEffectIndex: Int = 0,
    val pollIntervalMs: Long = 1200L,
    val autoConnectBle: Boolean = true,
    val autoOpenOnCarStart: Boolean = true,
    val autoMinimizeAfterCarConnect: Boolean = true,
    val autoEnableBluetooth: Boolean = true,
    val syncRadioButtonColor: Boolean = true,
    val githubRepo: String = "",
) {
    val hasSpotifyCredentials: Boolean
        get() = clientId.isNotBlank() && clientSecret.isNotBlank()

    val isSpotifyLoggedIn: Boolean
        get() = hasSpotifyCredentials && refreshToken.isNotBlank()
}

class PrefsStore(context: Context) {

    private val dataStore = context.applicationContext.symphonyDataStore

    private object Keys {
        val CLIENT_ID = stringPreferencesKey("spotify_client_id")
        val CLIENT_SECRET = stringPreferencesKey("spotify_client_secret")
        val ACCESS_TOKEN = stringPreferencesKey("spotify_access_token")
        val REFRESH_TOKEN = stringPreferencesKey("spotify_refresh_token")
        val EXPIRES_AT = longPreferencesKey("spotify_expires_at")
        val USER_NAME = stringPreferencesKey("spotify_user_name")
        val BLE_ADDRESS = stringPreferencesKey("ble_device_address")
        val BLE_NAME = stringPreferencesKey("ble_device_name")
        val BLE_DEVICES_SET = stringSetPreferencesKey("ble_devices_set")
        val PROTOCOL_ID = stringPreferencesKey("led_protocol_id")
        val COLOR_ORDER = stringPreferencesKey("led_color_order")
        val DEVICE_PROFILES_SET = stringSetPreferencesKey("device_protocols_set")
        val DEVICE_COLOR_ORDERS_SET = stringSetPreferencesKey("device_color_orders_set")
        val STRIP_7B_COLOR_ORDER = stringPreferencesKey("strip_7b_color_order")
        val FOOTWELL_7E_COLOR_ORDER = stringPreferencesKey("footwell_7e_color_order")
        val PURE_LED_CAL = booleanPreferencesKey("led_pure_calibration")
        val STRIP_BALANCE_PERCENT = intPreferencesKey("strip_balance_percent")
        val ULTRA_STABLE_LONG_STRIPS = booleanPreferencesKey("ultra_stable_long_strips")
        val POWER_ON = booleanPreferencesKey("led_power_on")
        val BRIGHTNESS = intPreferencesKey("led_brightness")
        val SPEED = intPreferencesKey("led_speed")
        val TRANSITION_SPEED = intPreferencesKey("transition_speed")
        val COLOR_SMOOTHING_SPEED = intPreferencesKey("color_smoothing_speed")
        val PULSE_MIN_BRIGHTNESS = intPreferencesKey("pulse_min_brightness")
        val PULSE_WAVEFORM = stringPreferencesKey("pulse_waveform")
        val FLOW_THREE_COLORS = booleanPreferencesKey("flow_three_colors")
        val FLOW_PULSE_DEPTH = intPreferencesKey("flow_pulse_depth")
        val SYNC_BEAT_TO_MUSIC = booleanPreferencesKey("sync_beat_to_music")
        val BEAT_HALF_TIME = booleanPreferencesKey("beat_half_time")
        val TRACK_COLOR_SLOTS_SET = stringSetPreferencesKey("track_color_slots_set")
        val SYNC_ENABLED = booleanPreferencesKey("sync_enabled")
        val COVER_SYNC_STYLE = stringPreferencesKey("cover_sync_style")
        val MANUAL_COLOR = intPreferencesKey("manual_color_rgb")
        val MANUAL_EFFECT_ACTIVE = booleanPreferencesKey("manual_effect_active")
        val LAST_LIVE_LED = intPreferencesKey("last_live_led_rgb")
        val ACTIVE_EFFECT = intPreferencesKey("active_symphony_effect")
        val POLL_INTERVAL = longPreferencesKey("poll_interval_ms")
        val AUTO_CONNECT_BLE = booleanPreferencesKey("auto_connect_ble")
        val AUTO_OPEN_ON_CAR_START = booleanPreferencesKey("auto_open_on_car_start")
        val AUTO_MINIMIZE_AFTER_CONNECT = booleanPreferencesKey("auto_minimize_after_connect")
        val AUTO_ENABLE_BLUETOOTH = booleanPreferencesKey("auto_enable_bluetooth")
        val SYNC_RADIO_BUTTON_COLOR = booleanPreferencesKey("sync_radio_button_color")
        val GITHUB_REPO = stringPreferencesKey("github_repo")
    }

    val prefsFlow: Flow<SavedAppPrefs> = dataStore.data.map { p ->
        val rawSet = p[Keys.BLE_DEVICES_SET]
        val devices = if (!rawSet.isNullOrEmpty()) {
            rawSet.mapNotNull { entry ->
                val idx = entry.indexOf('|')
                if (idx <= 0) null
                else SavedBleDevice(
                    address = entry.substring(0, idx),
                    name = entry.substring(idx + 1).ifBlank { "LEDCAR" },
                )
            }.sortedBy { it.name }
        } else {
            val legacyAddr = p[Keys.BLE_ADDRESS].orEmpty()
            val legacyName = p[Keys.BLE_NAME].orEmpty()
            if (legacyAddr.isNotBlank()) {
                listOf(SavedBleDevice(legacyAddr, legacyName.ifBlank { "Symphony LED" }))
            } else {
                emptyList()
            }
        }

        val devProfiles = p[Keys.DEVICE_PROFILES_SET].orEmpty().mapNotNull { entry ->
            val idx = entry.indexOf('|')
            if (idx <= 0) null
            else entry.substring(0, idx) to ProtocolProfile.fromId(entry.substring(idx + 1))
        }.toMap()

        val devColorOrders = p[Keys.DEVICE_COLOR_ORDERS_SET].orEmpty().mapNotNull { entry ->
            val idx = entry.indexOf('|')
            if (idx <= 0) null
            else entry.substring(0, idx) to ColorOrder.fromId(entry.substring(idx + 1))
        }.toMap()

        val trackSlots = decodeTrackColorSlots(p[Keys.TRACK_COLOR_SLOTS_SET].orEmpty())

        SavedAppPrefs(
            clientId = p[Keys.CLIENT_ID] ?: "",
            clientSecret = p[Keys.CLIENT_SECRET] ?: "",
            accessToken = p[Keys.ACCESS_TOKEN] ?: "",
            refreshToken = p[Keys.REFRESH_TOKEN] ?: "",
            expiresAtMs = p[Keys.EXPIRES_AT] ?: 0L,
            spotifyUserName = p[Keys.USER_NAME] ?: "",
            savedBleDevices = devices,
            protocolId = p[Keys.PROTOCOL_ID] ?: "AUTO",
            colorOrder = ColorOrder.fromId(p[Keys.COLOR_ORDER]),
            deviceProfiles = devProfiles,
            deviceColorOrders = devColorOrders,
            strip7bColorOrder = p[Keys.STRIP_7B_COLOR_ORDER]?.takeIf { it.isNotBlank() }?.let(ColorOrder::fromId),
            footwell7eColorOrder = p[Keys.FOOTWELL_7E_COLOR_ORDER]?.takeIf { it.isNotBlank() }?.let(ColorOrder::fromId),
            pureLedCalibration = p[Keys.PURE_LED_CAL] ?: true,
            stripBalancePercent = (p[Keys.STRIP_BALANCE_PERCENT] ?: 0).coerceIn(0, 100),
            ultraStableLongStrips = p[Keys.ULTRA_STABLE_LONG_STRIPS] ?: true,
            powerOn = p[Keys.POWER_ON] ?: true,
            brightness = (p[Keys.BRIGHTNESS] ?: 85).coerceIn(10, 100),
            effectSpeed = (p[Keys.SPEED] ?: 55).coerceIn(5, 100),
            transitionSpeed = (p[Keys.TRANSITION_SPEED] ?: 50).coerceIn(5, 100),
            colorSmoothingSpeed = (p[Keys.COLOR_SMOOTHING_SPEED] ?: 38).coerceIn(5, 100),
            pulseMinBrightness = (p[Keys.PULSE_MIN_BRIGHTNESS] ?: 12).coerceIn(0, 75),
            pulseWaveform = PulseWaveform.fromId(p[Keys.PULSE_WAVEFORM]),
            flowThreeColors = p[Keys.FLOW_THREE_COLORS] ?: true,
            flowPulseDepth = (p[Keys.FLOW_PULSE_DEPTH] ?: 15).coerceIn(0, 65),
            syncBeatToMusic = p[Keys.SYNC_BEAT_TO_MUSIC] ?: true,
            beatHalfTime = p[Keys.BEAT_HALF_TIME] ?: true,
            trackColorSlots = trackSlots,
            syncEnabled = p[Keys.SYNC_ENABLED] ?: true,
            coverSyncStyle = CoverSyncStyle.fromId(p[Keys.COVER_SYNC_STYLE]),
            manualColorArgb = p[Keys.MANUAL_COLOR] ?: 0xFF00E1FF.toInt(),
            manualEffectActive = p[Keys.MANUAL_EFFECT_ACTIVE] ?: false,
            lastLiveLedArgb = p[Keys.LAST_LIVE_LED] ?: (p[Keys.MANUAL_COLOR] ?: 0xFF00E1FF.toInt()),
            activeEffectIndex = p[Keys.ACTIVE_EFFECT] ?: 0,
            pollIntervalMs = (p[Keys.POLL_INTERVAL] ?: 1200L).coerceIn(800L, 5000L),
            autoConnectBle = p[Keys.AUTO_CONNECT_BLE] ?: true,
            autoOpenOnCarStart = p[Keys.AUTO_OPEN_ON_CAR_START] ?: true,
            autoMinimizeAfterCarConnect = p[Keys.AUTO_MINIMIZE_AFTER_CONNECT] ?: true,
            autoEnableBluetooth = p[Keys.AUTO_ENABLE_BLUETOOTH] ?: true,
            syncRadioButtonColor = p[Keys.SYNC_RADIO_BUTTON_COLOR] ?: true,
            githubRepo = p[Keys.GITHUB_REPO] ?: "",
        )
    }

    suspend fun getSnapshot(): SavedAppPrefs = prefsFlow.first()

    suspend fun saveSpotifyCredentials(clientId: String, clientSecret: String) {
        dataStore.edit { p ->
            p[Keys.CLIENT_ID] = clientId.trim()
            p[Keys.CLIENT_SECRET] = clientSecret.trim()
        }
    }

    suspend fun saveSpotifyTokens(
        accessToken: String,
        refreshToken: String?,
        expiresAtMs: Long,
        userName: String? = null,
    ) {
        dataStore.edit { p ->
            p[Keys.ACCESS_TOKEN] = accessToken
            if (!refreshToken.isNullOrBlank()) {
                p[Keys.REFRESH_TOKEN] = refreshToken
            }
            p[Keys.EXPIRES_AT] = expiresAtMs
            if (!userName.isNullOrBlank()) {
                p[Keys.USER_NAME] = userName
            }
        }
    }

    suspend fun clearSpotifySession() {
        dataStore.edit { p ->
            p.remove(Keys.ACCESS_TOKEN)
            p.remove(Keys.REFRESH_TOKEN)
            p.remove(Keys.EXPIRES_AT)
            p.remove(Keys.USER_NAME)
        }
    }

    suspend fun clearAllSpotifyAccount() {
        dataStore.edit { p ->
            p.remove(Keys.CLIENT_ID)
            p.remove(Keys.CLIENT_SECRET)
            p.remove(Keys.ACCESS_TOKEN)
            p.remove(Keys.REFRESH_TOKEN)
            p.remove(Keys.EXPIRES_AT)
            p.remove(Keys.USER_NAME)
        }
    }

    suspend fun addSavedBleDevice(address: String, name: String) {
        dataStore.edit { p ->
            val current = p[Keys.BLE_DEVICES_SET]?.toMutableSet() ?: mutableSetOf()
            val legacyAddr = p[Keys.BLE_ADDRESS]
            val legacyName = p[Keys.BLE_NAME]
            if (!legacyAddr.isNullOrBlank() && current.none { it.startsWith("$legacyAddr|") }) {
                current.add("$legacyAddr|${legacyName.orEmpty()}")
            }
            current.removeAll { it.startsWith("$address|") }
            current.add("$address|${name.ifBlank { "LEDCAR" }}")
            p[Keys.BLE_DEVICES_SET] = current
            p[Keys.BLE_ADDRESS] = address
            p[Keys.BLE_NAME] = name
        }
    }

    suspend fun removeSavedBleDevice(address: String) {
        dataStore.edit { p ->
            val current = p[Keys.BLE_DEVICES_SET]?.toMutableSet() ?: mutableSetOf()
            current.removeAll { it.startsWith("$address|") }
            p[Keys.BLE_DEVICES_SET] = current
            if (p[Keys.BLE_ADDRESS] == address) {
                p.remove(Keys.BLE_ADDRESS)
                p.remove(Keys.BLE_NAME)
            }
        }
    }

    suspend fun setProtocolId(protocolId: String) {
        dataStore.edit { it[Keys.PROTOCOL_ID] = protocolId }
    }

    suspend fun setColorOrder(order: ColorOrder) {
        dataStore.edit { it[Keys.COLOR_ORDER] = order.id }
    }

    suspend fun setDeviceProtocol(address: String, profile: ProtocolProfile) {
        dataStore.edit { p ->
            val current = p[Keys.DEVICE_PROFILES_SET]?.toMutableSet() ?: mutableSetOf()
            current.removeAll { it.startsWith("$address|") }
            if (profile != ProtocolProfile.AUTO) {
                current.add("$address|${profile.id}")
            }
            p[Keys.DEVICE_PROFILES_SET] = current
        }
    }

    suspend fun setDeviceColorOrder(address: String, order: ColorOrder?) {
        dataStore.edit { p ->
            val current = p[Keys.DEVICE_COLOR_ORDERS_SET]?.toMutableSet() ?: mutableSetOf()
            current.removeAll { it.startsWith("$address|") }
            if (order != null) {
                current.add("$address|${order.id}")
            }
            p[Keys.DEVICE_COLOR_ORDERS_SET] = current
        }
    }

    suspend fun setStrip7bColorOrder(order: ColorOrder?) {
        dataStore.edit { p ->
            if (order == null) p.remove(Keys.STRIP_7B_COLOR_ORDER)
            else p[Keys.STRIP_7B_COLOR_ORDER] = order.id
        }
    }

    suspend fun setFootwell7eColorOrder(order: ColorOrder?) {
        dataStore.edit { p ->
            if (order == null) p.remove(Keys.FOOTWELL_7E_COLOR_ORDER)
            else p[Keys.FOOTWELL_7E_COLOR_ORDER] = order.id
        }
    }

    suspend fun setPureLedCalibration(enabled: Boolean) {
        dataStore.edit { it[Keys.PURE_LED_CAL] = enabled }
    }

    suspend fun setStripBalancePercent(percent: Int) {
        dataStore.edit { it[Keys.STRIP_BALANCE_PERCENT] = percent.coerceIn(0, 100) }
    }

    suspend fun setUltraStableLongStrips(enabled: Boolean) {
        dataStore.edit { it[Keys.ULTRA_STABLE_LONG_STRIPS] = enabled }
    }

    suspend fun setPowerOn(on: Boolean) {
        dataStore.edit { it[Keys.POWER_ON] = on }
    }

    suspend fun setBrightness(brightness: Int) {
        dataStore.edit { it[Keys.BRIGHTNESS] = brightness.coerceIn(10, 100) }
    }

    suspend fun setEffectSpeed(speed: Int) {
        dataStore.edit { it[Keys.SPEED] = speed.coerceIn(5, 100) }
    }

    suspend fun setTransitionSpeed(speed: Int) {
        dataStore.edit { it[Keys.TRANSITION_SPEED] = speed.coerceIn(5, 100) }
    }

    suspend fun setColorSmoothingSpeed(speed: Int) {
        dataStore.edit { it[Keys.COLOR_SMOOTHING_SPEED] = speed.coerceIn(5, 100) }
    }

    suspend fun setPulseMinBrightness(minPercent: Int) {
        dataStore.edit { it[Keys.PULSE_MIN_BRIGHTNESS] = minPercent.coerceIn(0, 75) }
    }

    suspend fun setPulseWaveform(waveform: PulseWaveform) {
        dataStore.edit { it[Keys.PULSE_WAVEFORM] = waveform.id }
    }

    suspend fun setFlowThreeColors(threeColors: Boolean) {
        dataStore.edit { it[Keys.FLOW_THREE_COLORS] = threeColors }
    }

    suspend fun setFlowPulseDepth(depthPercent: Int) {
        dataStore.edit { it[Keys.FLOW_PULSE_DEPTH] = depthPercent.coerceIn(0, 65) }
    }

    suspend fun setSyncBeatToMusic(enabled: Boolean) {
        dataStore.edit { it[Keys.SYNC_BEAT_TO_MUSIC] = enabled }
    }

    suspend fun setBeatHalfTime(halfTime: Boolean) {
        dataStore.edit { it[Keys.BEAT_HALF_TIME] = halfTime }
    }

    suspend fun setTrackColorSlot(trackKey: String, slot: Int) {
        val cleanKey = trackKey.trim()
        if (cleanKey.isBlank()) return
        val clampedSlot = slot.coerceIn(0, 2)
        dataStore.edit { p ->
            val currentMap = decodeTrackColorSlots(p[Keys.TRACK_COLOR_SLOTS_SET].orEmpty()).toMutableMap()
            currentMap.remove(cleanKey)
            currentMap[cleanKey] = clampedSlot
            p[Keys.TRACK_COLOR_SLOTS_SET] = encodeTrackColorSlots(currentMap)
        }
    }

    suspend fun setSyncEnabled(enabled: Boolean) {
        dataStore.edit { it[Keys.SYNC_ENABLED] = enabled }
    }

    suspend fun setCoverSyncStyle(style: CoverSyncStyle) {
        dataStore.edit { it[Keys.COVER_SYNC_STYLE] = style.id }
    }

    suspend fun setManualColorArgb(argb: Int) {
        dataStore.edit { it[Keys.MANUAL_COLOR] = argb }
    }

    suspend fun setManualEffectActive(active: Boolean) {
        dataStore.edit { it[Keys.MANUAL_EFFECT_ACTIVE] = active }
    }

    suspend fun setLastLiveLedArgb(argb: Int) {
        dataStore.edit { it[Keys.LAST_LIVE_LED] = argb }
    }

    suspend fun setActiveEffectIndex(index: Int) {
        dataStore.edit { it[Keys.ACTIVE_EFFECT] = index }
    }

    suspend fun setPollIntervalMs(intervalMs: Long) {
        dataStore.edit { it[Keys.POLL_INTERVAL] = intervalMs.coerceIn(800L, 5000L) }
    }

    suspend fun setAutoConnectBle(enabled: Boolean) {
        dataStore.edit { it[Keys.AUTO_CONNECT_BLE] = enabled }
    }

    suspend fun setAutoOpenOnCarStart(enabled: Boolean) {
        dataStore.edit { it[Keys.AUTO_OPEN_ON_CAR_START] = enabled }
    }

    suspend fun setAutoMinimizeAfterCarConnect(enabled: Boolean) {
        dataStore.edit { it[Keys.AUTO_MINIMIZE_AFTER_CONNECT] = enabled }
    }

    suspend fun setAutoEnableBluetooth(enabled: Boolean) {
        dataStore.edit { it[Keys.AUTO_ENABLE_BLUETOOTH] = enabled }
    }

    suspend fun setSyncRadioButtonColor(enabled: Boolean) {
        dataStore.edit { it[Keys.SYNC_RADIO_BUTTON_COLOR] = enabled }
    }

    suspend fun saveGithubRepo(repo: String) {
        dataStore.edit { it[Keys.GITHUB_REPO] = repo.trim() }
    }

    suspend fun resetLightingAndControllersToDefaults() {
        dataStore.edit { p ->
            p.remove(Keys.BLE_DEVICES_SET)
            p.remove(Keys.BLE_ADDRESS)
            p.remove(Keys.BLE_NAME)
            p.remove(Keys.DEVICE_PROFILES_SET)
            p.remove(Keys.DEVICE_COLOR_ORDERS_SET)
            p.remove(Keys.STRIP_7B_COLOR_ORDER)
            p.remove(Keys.FOOTWELL_7E_COLOR_ORDER)
            p.remove(Keys.TRACK_COLOR_SLOTS_SET)
            p[Keys.PROTOCOL_ID] = ProtocolProfile.AUTO.id
            p[Keys.COLOR_ORDER] = ColorOrder.RGB.id
            p[Keys.PURE_LED_CAL] = false
            p[Keys.STRIP_BALANCE_PERCENT] = 0
            p[Keys.ULTRA_STABLE_LONG_STRIPS] = true
            p[Keys.POWER_ON] = true
            p[Keys.BRIGHTNESS] = 100
            p[Keys.SPEED] = 40
            p[Keys.TRANSITION_SPEED] = 40
            p[Keys.COLOR_SMOOTHING_SPEED] = 35
            p[Keys.PULSE_MIN_BRIGHTNESS] = 30
            p[Keys.PULSE_WAVEFORM] = PulseWaveform.SMOOTH_WAVE.id
            p[Keys.FLOW_THREE_COLORS] = true
            p[Keys.FLOW_PULSE_DEPTH] = 15
            p[Keys.SYNC_BEAT_TO_MUSIC] = true
            p[Keys.BEAT_HALF_TIME] = true
            p[Keys.COVER_SYNC_STYLE] = CoverSyncStyle.FIJO.id
            p[Keys.SYNC_ENABLED] = true
            p[Keys.MANUAL_COLOR] = 0xFF00E1FF.toInt()
            p[Keys.MANUAL_EFFECT_ACTIVE] = false
            p[Keys.LAST_LIVE_LED] = 0xFF00E1FF.toInt()
            p[Keys.ACTIVE_EFFECT] = 0
        }
    }

    companion object {
        private const val MAX_TRACK_SLOTS = 250

        fun decodeTrackColorSlots(raw: Set<String>): Map<String, Int> {
            val map = LinkedHashMap<String, Int>()
            raw.forEach { entry ->
                val sep = entry.lastIndexOf('|')
                if (sep > 0) {
                    val key = entry.substring(0, sep)
                    val slot = entry.substring(sep + 1).toIntOrNull()
                    if (slot != null && slot in 0..2) {
                        map[key] = slot
                    }
                }
            }
            return map
        }

        fun encodeTrackColorSlots(map: Map<String, Int>): Set<String> {
            val trimmedEntries = if (map.size > MAX_TRACK_SLOTS) {
                map.entries.toList().takeLast(MAX_TRACK_SLOTS)
            } else {
                map.entries.toList()
            }
            return trimmedEntries.map { "${it.key}|${it.value.coerceIn(0, 2)}" }.toSet()
        }
    }
}
