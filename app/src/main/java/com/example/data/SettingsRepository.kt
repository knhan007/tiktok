package com.example.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.model.CommentTypeFilter
import com.example.model.CookieProfile
import kotlinx.coroutines.flow.first
import org.json.JSONArray
import org.json.JSONObject

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "tt_cmt_checker_prefs")

data class PersistedSettings(
    val hoursText: String = "24",
    val scanDepth: Int = 100,
    val batchSize: Int = 10,
    val workers: Int = 2,
    val onlyTargetUser: Boolean = true,
    val autoRetry: Boolean = true,
    val kwNick: String = "",
    val kwCmt: String = "",
    val proxy: String = "",
    val activeType: CommentTypeFilter = CommentTypeFilter.ALL,
    val showCmt: Boolean = true,
    val copyPair: Boolean = true,
    val copyTime: Boolean = false,
    val copyTag: Boolean = false,
    val selectedCookieProfileIndex: Int = -1,
    val cookieInput: String = "",
    val cookieProfiles: List<CookieProfile> = emptyList()
)

class SettingsRepository(private val context: Context) {

    private object Keys {
        val HOURS_TEXT = stringPreferencesKey("hours_text")
        val SCAN_DEPTH = intPreferencesKey("scan_depth")
        val BATCH_SIZE = intPreferencesKey("batch_size")
        val WORKERS = intPreferencesKey("workers")
        val ONLY_TARGET_USER = booleanPreferencesKey("only_target_user")
        val AUTO_RETRY = booleanPreferencesKey("auto_retry")
        val KW_NICK = stringPreferencesKey("kw_nick")
        val KW_CMT = stringPreferencesKey("kw_cmt")
        val PROXY = stringPreferencesKey("proxy")
        val ACTIVE_TYPE = stringPreferencesKey("active_type")
        val SHOW_CMT = booleanPreferencesKey("show_cmt")
        val COPY_PAIR = booleanPreferencesKey("copy_pair")
        val COPY_TIME = booleanPreferencesKey("copy_time")
        val COPY_TAG = booleanPreferencesKey("copy_tag")
        val SELECTED_COOKIE_INDEX = intPreferencesKey("selected_cookie_index")
        val COOKIE_INPUT = stringPreferencesKey("cookie_input")
        val COOKIE_PROFILES_JSON = stringPreferencesKey("cookie_profiles_json")
    }

    suspend fun load(): PersistedSettings {
        val prefs = context.dataStore.data.first()
        val activeTypeStr = prefs[Keys.ACTIVE_TYPE] ?: CommentTypeFilter.ALL.name
        val activeType = runCatching { CommentTypeFilter.valueOf(activeTypeStr) }
            .getOrDefault(CommentTypeFilter.ALL)

        return PersistedSettings(
            hoursText = prefs[Keys.HOURS_TEXT] ?: "24",
            scanDepth = prefs[Keys.SCAN_DEPTH] ?: 100,
            batchSize = prefs[Keys.BATCH_SIZE] ?: 10,
            workers = prefs[Keys.WORKERS] ?: 2,
            onlyTargetUser = prefs[Keys.ONLY_TARGET_USER] ?: true,
            autoRetry = prefs[Keys.AUTO_RETRY] ?: true,
            kwNick = prefs[Keys.KW_NICK] ?: "",
            kwCmt = prefs[Keys.KW_CMT] ?: "",
            proxy = prefs[Keys.PROXY] ?: "",
            activeType = activeType,
            showCmt = prefs[Keys.SHOW_CMT] ?: true,
            copyPair = prefs[Keys.COPY_PAIR] ?: true,
            copyTime = prefs[Keys.COPY_TIME] ?: false,
            copyTag = prefs[Keys.COPY_TAG] ?: false,
            selectedCookieProfileIndex = prefs[Keys.SELECTED_COOKIE_INDEX] ?: -1,
            cookieInput = prefs[Keys.COOKIE_INPUT] ?: "",
            cookieProfiles = decodeCookieProfiles(prefs[Keys.COOKIE_PROFILES_JSON])
        )
    }

    suspend fun save(settings: PersistedSettings) {
        context.dataStore.edit { prefs ->
            prefs[Keys.HOURS_TEXT] = settings.hoursText
            prefs[Keys.SCAN_DEPTH] = settings.scanDepth
            prefs[Keys.BATCH_SIZE] = settings.batchSize
            prefs[Keys.WORKERS] = settings.workers
            prefs[Keys.ONLY_TARGET_USER] = settings.onlyTargetUser
            prefs[Keys.AUTO_RETRY] = settings.autoRetry
            prefs[Keys.KW_NICK] = settings.kwNick
            prefs[Keys.KW_CMT] = settings.kwCmt
            prefs[Keys.PROXY] = settings.proxy
            prefs[Keys.ACTIVE_TYPE] = settings.activeType.name
            prefs[Keys.SHOW_CMT] = settings.showCmt
            prefs[Keys.COPY_PAIR] = settings.copyPair
            prefs[Keys.COPY_TIME] = settings.copyTime
            prefs[Keys.COPY_TAG] = settings.copyTag
            prefs[Keys.SELECTED_COOKIE_INDEX] = settings.selectedCookieProfileIndex
            prefs[Keys.COOKIE_INPUT] = settings.cookieInput
            prefs[Keys.COOKIE_PROFILES_JSON] = encodeCookieProfiles(settings.cookieProfiles)
        }
    }

    private fun encodeCookieProfiles(profiles: List<CookieProfile>): String {
        val arr = JSONArray()
        for (p in profiles) {
            val obj = JSONObject()
            obj.put("name", p.name)
            obj.put("cookie", p.cookie)
            arr.put(obj)
        }
        return arr.toString()
    }

    private fun decodeCookieProfiles(raw: String?): List<CookieProfile> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val name = obj.optString("name", "").trim()
                    val cookie = obj.optString("cookie", "").trim()
                    if (name.isNotEmpty() && cookie.isNotEmpty()) {
                        add(CookieProfile(name = name, cookie = cookie))
                    }
                }
            }
        }.getOrDefault(emptyList())
    }
}
