package dev.quietube.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl

/** Always the newest release's page; fixed here so that no address from a response is ever opened. */
const val LATEST_RELEASE_PAGE = "https://github.com/Nick-Kononov/quietube/releases/latest"

enum class UpdateStatus { Idle, Checking, UpToDate, Failed }
/** [available] is a newer release's version, remembered between launches until it is installed. */
data class UpdateState(val automatic: Boolean = false, val available: String? = null, val status: UpdateStatus = UpdateStatus.Idle)

data class SavedUpdates(val automatic: Boolean = false, val checkedAt: Long = 0, val latest: String? = null, val announced: String? = null)
interface UpdateStore {
    val saved: Flow<SavedUpdates>
    suspend fun automatic(enabled: Boolean)
    suspend fun checked(at: Long, latest: String)
    suspend fun announced(version: String)
}

private val Context.updates by preferencesDataStore("updates")
private val AUTOMATIC = booleanPreferencesKey("automatic")
private val CHECKED_AT = longPreferencesKey("checked_at")
private val LATEST = stringPreferencesKey("latest")
private val ANNOUNCED = stringPreferencesKey("announced")
@Singleton
class UpdatePreferences @Inject constructor(@ApplicationContext private val context: Context) : UpdateStore {
    override val saved = context.updates.data.catch { emit(emptyPreferences()) }.map { SavedUpdates(it[AUTOMATIC] ?: false, it[CHECKED_AT] ?: 0, it[LATEST], it[ANNOUNCED]) }
    override suspend fun automatic(enabled: Boolean) { context.updates.edit { it[AUTOMATIC] = enabled } }
    override suspend fun checked(at: Long, latest: String) { context.updates.edit { it[CHECKED_AT] = at; it[LATEST] = latest } }
    override suspend fun announced(version: String) { context.updates.edit { it[ANNOUNCED] = version } }
}
@Module
@InstallIn(SingletonComponent::class)
abstract class UpdateModule { @Binds abstract fun store(preferences: UpdatePreferences): UpdateStore }

/** Asks GitHub for the newest published release: on request, or once a day when the viewer has turned that on. */
@Singleton
class AppUpdates internal constructor(private val store: UpdateStore, private val installed: String, private val base: HttpUrl, private val now: () -> Long = System::currentTimeMillis) {
    @Inject constructor(store: UpdateStore, @ApplicationContext context: Context) :
        this(store, context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty(), "https://api.github.com/".toHttpUrl())
    private val http = ThirdPartyHttp(MAX_BODY)
    private val status = MutableStateFlow(UpdateStatus.Idle)
    private val checking = AtomicBoolean()
    val state: Flow<UpdateState> = combine(store.saved, status) { saved, status -> UpdateState(saved.automatic, newer(saved.latest), status) }

    suspend fun automatic(enabled: Boolean) = store.automatic(enabled)

    suspend fun check() {
        if (!checking.compareAndSet(false, true)) return
        status.value = UpdateStatus.Checking
        var result = UpdateStatus.Idle
        try {
            val latest = withContext(Dispatchers.IO) {
                try { http.get(base.newBuilder().addPathSegments("repos/Nick-Kononov/quietube/releases/latest").build())?.let(::parseRelease) }
                catch (_: Exception) { null }
            }
            if (latest != null) store.checked(now(), latest)
            result = if (latest == null) UpdateStatus.Failed else UpdateStatus.UpToDate
        } catch (_: IOException) { result = UpdateStatus.Failed } finally { status.value = result; checking.set(false) }
    }

    /** The daily check, if it is on and due. Returns a newer version the first time it is found, to announce it once. */
    suspend fun checkDaily(): String? {
        val before = store.saved.first()
        // A clock set back must not postpone the next check.
        if (!before.automatic || now() - before.checkedAt in 0 until DAY_MS) return null
        check()
        val after = store.saved.first()
        val version = newer(after.latest)?.takeIf { after.automatic && it != after.announced } ?: return null
        return try { store.announced(version); version } catch (_: IOException) { null }
    }

    private fun newer(version: String?) = version?.takeIf { isNewer(it, installed) }

    private companion object {
        // Release notes come along with the version; GitHub caps them at 125,000 characters.
        const val MAX_BODY = 1024 * 1024L
        const val DAY_MS = 24 * 60 * 60 * 1000L
    }
}

private val releaseJson = Json { ignoreUnknownKeys = true }
@Serializable private class Release(val tag_name: String = "", val draft: Boolean = false, val prerelease: Boolean = false)
private val RELEASE_TAG = Regex("""v(\d{1,6}(?:\.\d{1,6}){1,3})""")
private val VERSION = Regex("""(\d{1,6}(?:\.\d{1,6}){1,3})(-.+)?""")

/** The version of a published, stable release, or null for anything else. */
internal fun parseRelease(json: String): String? = releaseJson.decodeFromString(Release.serializer(), json)
    .takeIf { !it.draft && !it.prerelease }?.let { RELEASE_TAG.matchEntire(it.tag_name)?.groupValues?.get(1) }

/** Compares by number, so 0.5.10 follows 0.5.9. A beta such as 0.9.0-beta.1 is older than 0.9.0 itself. */
internal fun isNewer(release: String, installed: String): Boolean {
    val new = VERSION.matchEntire(release)?.takeIf { it.groupValues[2].isEmpty() } ?: return false
    val old = VERSION.matchEntire(installed) ?: return false
    fun parts(match: MatchResult) = match.groupValues[1].split('.').map(String::toInt)
    val a = parts(new); val b = parts(old)
    for (i in 0 until maxOf(a.size, b.size)) { val order = a.getOrElse(i) { 0 }.compareTo(b.getOrElse(i) { 0 }); if (order != 0) return order > 0 }
    return old.groupValues[2].isNotEmpty()
}
