package dev.quietube.account

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import coil3.SingletonImageLoader
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.quietube.account.actions.YouTubeActions
import dev.quietube.account.oauth.DeviceLogin
import dev.quietube.account.oauth.DevicePoll
import dev.quietube.account.oauth.TvOAuthClient
import dev.quietube.data.AppUpdates
import dev.quietube.data.CalmOption
import dev.quietube.data.CalmPreferences
import dev.quietube.data.CalmSettings
import dev.quietube.data.DefaultVideoRepository
import dev.quietube.data.Outcome
import dev.quietube.data.Profile
import dev.quietube.data.SegmentCategory
import dev.quietube.data.SegmentMode
import dev.quietube.data.ThirdPartyPreferences
import dev.quietube.data.ThirdPartySettings
import dev.quietube.data.UpdateState
import dev.quietube.data.VideoError
import dev.quietube.playback.ContinueShortcut
import dev.quietube.playback.ResumeDao
import dev.quietube.ui.AppearancePreferences
import dev.quietube.ui.SearchHistory
import dev.quietube.ui.ThemeMode
import dev.quietube.ui.ThumbnailPrefetcher
import java.io.ByteArrayOutputStream
import java.io.IOException
import javax.inject.Inject
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.stateIn

data class AccountUiState(val busy: Boolean = false, val message: String? = null,
    val deviceLogin: DeviceLogin? = null, val signingIn: Boolean = false)
@HiltViewModel
class AccountViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val sessions: EncryptedSessionStore,
    private val tv: TvOAuthClient,
    private val client: InnerTubeClient,
    private val source: InnerTubeAccountSource,
    private val repository: DefaultVideoRepository,
    private val positions: ResumeDao,
    private val searchHistory: SearchHistory,
    private val thumbnails: ThumbnailPrefetcher,
    private val originalTitles: dev.quietube.data.OriginalTitles,
    private val artwork: dev.quietube.data.ChannelArtwork,
    private val appearancePreferences: AppearancePreferences,
    private val actions: YouTubeActions,
    private val thirdPartyPreferences: ThirdPartyPreferences,
    private val calmPreferences: CalmPreferences,
    private val continueShortcut: ContinueShortcut,
    private val appUpdates: AppUpdates,
) : ViewModel() {
    val appearance = appearancePreferences.settings.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    fun themeMode(mode: ThemeMode) { viewModelScope.launch { appearancePreferences.mode(mode) } }
    fun wallpaper(enabled: Boolean) { viewModelScope.launch { appearancePreferences.wallpaper(enabled) } }
    fun ambient(enabled: Boolean) { viewModelScope.launch { appearancePreferences.ambient(enabled) } }
    fun videoColours(enabled: Boolean) { viewModelScope.launch { appearancePreferences.videoColours(enabled) } }
    val thirdParty = thirdPartyPreferences.settings.stateIn(viewModelScope, SharingStarted.Eagerly, ThirdPartySettings())
    fun sponsorBlock(enabled: Boolean) { viewModelScope.launch { thirdPartyPreferences.sponsorBlock(enabled) } }
    fun segmentMode(category: SegmentCategory, mode: SegmentMode) { viewModelScope.launch { thirdPartyPreferences.mode(category, mode) } }
    fun deArrow(enabled: Boolean) { viewModelScope.launch { thirdPartyPreferences.deArrow(enabled) } }
    val calm = calmPreferences.settings.stateIn(viewModelScope, SharingStarted.Eagerly, CalmSettings())
    fun calm(option: CalmOption, enabled: Boolean) { viewModelScope.launch { calmPreferences.set(option, enabled) } }
    val updates = appUpdates.state.stateIn(viewModelScope, SharingStarted.Eagerly, UpdateState())
    private val updateNoticeState = MutableStateFlow<String?>(null)
    val updateNotice = updateNoticeState.asStateFlow()
    fun consumeUpdateNotice() { updateNoticeState.value = null }
    fun automaticUpdates(enabled: Boolean) { viewModelScope.launch { appUpdates.automatic(enabled); if (enabled) announceUpdate() } }
    fun checkForUpdates() { viewModelScope.launch { appUpdates.check() } }
    fun dailyUpdateCheck() { viewModelScope.launch { announceUpdate() } }
    private suspend fun announceUpdate() { appUpdates.checkDaily()?.let { updateNoticeState.value = "YouPoop $it is available." } }
    val session = sessions.status
    private val mutable = MutableStateFlow(AccountUiState())
    val ui = mutable.asStateFlow()
    private val profileState = MutableStateFlow<Profile?>(null)
    /** Name and avatar of the signed-in account; null while signed out or not yet loaded. */
    val profile = profileState.asStateFlow()
    fun consumeMessage(message: String) { mutable.update { if (it.message == message) it.copy(message = null) else it } }
    private var operation: Job? = null
    private var deviceJob: Job? = null
    init {
        viewModelScope.launch { sessions.initialize() }
        viewModelScope.launch {
            sessions.status.filter { it.ready }.distinctUntilChanged { a, b -> a.revision == b.revision && a.signedIn == b.signedIn }.collectLatest {
                profileState.value = null
                if (it.signedIn) (actions.profile() as? Outcome.Success)?.let { result -> profileState.value = result.value }
            }
        }
    }
    fun beginDeviceLogin() {
        if (mutable.value.busy) return
        operation?.cancel()
        operation = viewModelScope.launch {
            mutable.value = AccountUiState(true, "Requesting a device code…", signingIn = true)
            var stage = "requesting a device code"
            try {
                sessions.initialize()
                val expectedRevision = sessions.status.value.revision
                val login = tv.start()
                mutable.value = AccountUiState(true, "Approve the code in Chrome, then return here. Google may call this YouTube on TV.", login, signingIn = true)
                stage = "waiting for approval"
                var interval = login.intervalSeconds
                var failures = 0
                while (isActive && System.currentTimeMillis() < login.expiresAt) {
                    delay(interval*1000)
                    val response = try { tv.poll(login) } catch (e: IOException) {
                        if (e is AccountFailure && e.error != VideoError.Network) throw e
                        failures++
                        if (failures >= 3) throw e
                        delay(15_000); continue
                    }
                    failures = 0
                    when (response) {
                        DevicePoll.Pending -> Unit
                        DevicePoll.SlowDown -> interval += 5
                        DevicePoll.Denied -> { mutable.value = AccountUiState(message = "Authorization was declined. No account session was saved."); return@launch }
                        DevicePoll.Expired -> { mutable.value = AccountUiState(message = "The device code expired. Request a new code."); return@launch }
                        is DevicePoll.Granted -> {
                            mutable.value = AccountUiState(true, "Google approved. Testing authenticated Home…", signingIn = true)
                            stage = "checking authenticated Home"
                            val probe = tv.probe(response.session)
                            val home = withContext(Dispatchers.Default) { AccountPageParser.parse(probe) }
                            if (home.videos.isEmpty()) {
                                mutable.value = AccountUiState(message = "Google approved sign-in, but YouPoop could not read a nonempty Home feed. No replacement session was saved.")
                                return@launch
                            }
                            stage = "checking token refresh"
                            mutable.value = AccountUiState(true, "Home is readable. Checking automatic token refresh…", signingIn = true)
                            delay(1000)
                            val refreshed = tv.refreshCandidate(response.session)
                            delay(1000)
                            val refreshedProbe = tv.probe(refreshed)
                            if (withContext(Dispatchers.Default) { AccountPageParser.parse(refreshedProbe) }.videos.isEmpty()) {
                                mutable.value = AccountUiState(message = "The refreshed token could not read Home. No replacement session was saved.")
                                return@launch
                            }
                            currentCoroutineContext().ensureActive()
                            if (sessions.status.value.revision == expectedRevision) { client.clear(); source.clear() }
                            val saved = sessions.saveDeviceIfRevision(refreshed, expectedRevision)
                            mutable.value = AccountUiState(message = if (saved) "Device sign-in, Home and token-refresh checks succeeded. Open Home to check your recommendations."
                                else "The session changed during sign-in. Please try again.")
                            return@launch
                        }
                    }
                }
                mutable.value = AccountUiState(message = "The device code expired. Request a new code.")
            } catch (e: CancellationException) { throw e }
            catch (e: AccountFailure) { mutable.value = AccountUiState(message = "Device sign-in failed while $stage (${e.error}). Cookie import remains available.") }
            catch (_: Exception) { mutable.value = AccountUiState(message = "Device sign-in did not complete. YouTube may have changed or rejected the TV client flow. Cookie import remains available.") }
        }
        deviceJob = operation
    }
    fun cancelDeviceLogin() {
        // Only device sign-in is cancellable: stopping sign-out halfway would leave caches and progress behind.
        val job = deviceJob?.takeIf { it.isActive } ?: return
        job.cancel(); tv.cancelNetwork()
        mutable.value = AccountUiState(message = "Device sign-in cancelled. No replacement session was saved.")
    }
    fun importFile(uri: Uri) {
        if (mutable.value.busy) return
        operation = viewModelScope.launch {
            mutable.value = AccountUiState(true)
            try {
                val expectedRevision = sessions.status.value.revision
                val cookies = withContext(Dispatchers.IO) {
                    val text = context.contentResolver.openInputStream(uri)?.use { input ->
                        val output = ByteArrayOutputStream()
                        val buffer = ByteArray(8192)
                        while (output.size() <= 512_000) {
                            val count = input.read(buffer, 0, minOf(buffer.size, 512_001 - output.size()))
                            if (count < 0) break
                            output.write(buffer, 0, count)
                        }
                        buffer.fill(0)
                        val bytes = output.toByteArray()
                        require(bytes.size <= 512_000) { "Cookie file is too large." }
                        try { bytes.toString(Charsets.UTF_8) } finally { bytes.fill(0) }
                    } ?: throw IllegalArgumentException("Could not open the selected file.")
                    SessionCookies.fromNetscape(text)
                }
                when (val validation = client.validate(cookies)) {
                    is Outcome.Success -> {
                        if (sessions.status.value.revision == expectedRevision) { client.clear(); source.clear() }
                        mutable.value = if (sessions.saveIfRevision(validation.value, expectedRevision))
                            AccountUiState(message = "Signed in. Your feeds are ready.")
                        else AccountUiState(message = "Session changed during import. Please try again.")
                    }
                    is Outcome.Failure -> mutable.value = AccountUiState(message = when(validation.error) {
                        VideoError.AuthExpired -> "This session is expired or not signed in. Export fresh cookies from youtube.com."
                        VideoError.Network -> "Could not reach YouTube. Check your connection and try again."
                        else -> "YouTube could not verify this session. Try a fresh cookies.txt export."
                    })
                }
            } catch (e: CancellationException) { throw e }
            catch (e: IllegalArgumentException) { mutable.value = AccountUiState(message = e.message ?: "Invalid cookie file.") }
            catch (_: Exception) { mutable.value = AccountUiState(message = "Could not securely import this session. Please try again.") }
        }
    }
    fun loginResult(success: Boolean) {
        mutable.value = AccountUiState(message = if (success) "Signed in. Your feeds are ready." else "Sign-in was cancelled. If Google blocks the browser, import cookies.txt instead.")
    }
    fun signOut() {
        operation?.cancel()
        operation = viewModelScope.launch {
            mutable.value = AccountUiState(true)
            // Cleanup must not stop halfway, even if the screen goes away mid sign-out.
            try { withContext(NonCancellable) {
                tv.cancelNetwork()
                thumbnails.submit(emptyList())
                sessions.clear()
                client.clear(); source.clear(); repository.clearLocalFeed()
                positions.clear()
                originalTitles.clear()
                artwork.clear()
                continueShortcut.remove()
                withContext(Dispatchers.IO) {
                    SingletonImageLoader.get(context).memoryCache?.clear()
                    SingletonImageLoader.get(context).diskCache?.clear()
                }
                clearLoginData(context)
                searchHistory.clear()
                mutable.value = AccountUiState(message = "Signed out. Session, personal feeds and saved progress cleared.")
            } } catch (_: Exception) { mutable.value = AccountUiState(message = "Sign-out cleanup could not finish. Try again.") }
        }
    }
}
