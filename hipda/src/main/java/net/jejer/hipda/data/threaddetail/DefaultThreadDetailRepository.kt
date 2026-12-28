package net.jejer.hipda.data.threaddetail

import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import net.jejer.hipda.data.auth.AuthRepository
import net.jejer.hipda.data.auth.AuthRequiredReason
import net.jejer.hipda.data.auth.ForumHtmlResponse
import net.jejer.hipda.data.auth.ForumHttpClient
import net.jejer.hipda.data.local.BrowseHistoryDao
import net.jejer.hipda.data.local.BrowseHistoryEntity
import net.jejer.hipda.data.local.ReadingFilterMode
import net.jejer.hipda.data.local.ReadingPositionDao
import net.jejer.hipda.data.local.ReadingPositionEntity
import net.jejer.hipda.data.message.NotifyRepository
import net.jejer.hipda.data.network.access.AccessPriority
import net.jejer.hipda.data.settings.SettingsRepository
import net.jejer.hipda.data.user.BlacklistRepository
import net.jejer.hipda.parser.common.DiscuzCommonParser
import net.jejer.hipda.parser.common.DiscuzPageMeta
import net.jejer.hipda.parser.common.DiscuzTextDecoder
import net.jejer.hipda.parser.common.DiscuzUrlHelper
import net.jejer.hipda.parser.common.firstMatch
import net.jejer.hipda.parser.threaddetail.PostFloor
import net.jejer.hipda.parser.threaddetail.ThreadDetailPage
import net.jejer.hipda.parser.threaddetail.ThreadDetailParser
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser

@Singleton
class DefaultThreadDetailRepository internal constructor(
    private val forumHttpClient: ForumHttpClient,
    private val authRepository: AuthRepository,
    private val settingsRepository: SettingsRepository,
    private val blacklistRepository: BlacklistRepository,
    private val browseHistoryDao: BrowseHistoryDao,
    private val readingPositionDao: ReadingPositionDao,
    private val notifyRepository: NotifyRepository,
    private val clock: () -> Long,
    private val maxBrowseHistory: Int,
    private val pageHtmlCache: ThreadPageHtmlCache? = null,
) : ThreadDetailRepository {

    private val readingPositionMutex = Mutex()
    private val backgroundScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val backgroundRefreshJobs = ConcurrentHashMap<String, Job>()
    private val pendingRefreshSignals = ConcurrentHashMap<String, MutableSet<CompletableDeferred<Unit>>>()
    private val lastBackgroundCheckAtMs = ConcurrentHashMap<String, Long>()
    private val backgroundUpdates = MutableSharedFlow<ThreadBackgroundUpdate>(extraBufferCapacity = 32)
    private val prefetchJobs = ConcurrentHashMap<String, Job>()
    private val freshLoadTids = ConcurrentHashMap.newKeySet<String>()

    init {
        require(maxBrowseHistory >= 1) { "maxBrowseHistory must be >= 1" }
    }

    @Inject
    constructor(
        forumHttpClient: ForumHttpClient,
        authRepository: AuthRepository,
        settingsRepository: SettingsRepository,
        blacklistRepository: BlacklistRepository,
        browseHistoryDao: BrowseHistoryDao,
        readingPositionDao: ReadingPositionDao,
        notifyRepository: NotifyRepository,
        pageHtmlCache: ThreadPageHtmlCache? = null,
    ) : this(
        forumHttpClient = forumHttpClient,
        authRepository = authRepository,
        settingsRepository = settingsRepository,
        blacklistRepository = blacklistRepository,
        browseHistoryDao = browseHistoryDao,
        readingPositionDao = readingPositionDao,
        notifyRepository = notifyRepository,
        clock = System::currentTimeMillis,
        maxBrowseHistory = DEFAULT_MAX_BROWSE_HISTORY,
        pageHtmlCache = pageHtmlCache,
    )

    override suspend fun loadPage(
        tid: String,
        page: Int,
        filter: ThreadDetailFilter,
        recordHistory: Boolean,
        forumName: String?,
        priority: AccessPriority,
    ): ThreadDetailLoadResult {
        val normalizedTid = validatePositiveId(tid)
            ?: return ThreadDetailError.InvalidInput("主题 ID 无效")
        if (page < 1) {
            return ThreadDetailError.InvalidInput("页码必须大于等于 1")
        }

        val requireAuth = isSignedIn()
        var discoveredOpAuthor: String? = null
        val resolvedFilter: ThreadDetailFilter
        val authorIdParam: String?

        when (filter) {
            ThreadDetailFilter.All -> {
                resolvedFilter = ThreadDetailFilter.All
                authorIdParam = null
            }

            is ThreadDetailFilter.UserOnly -> {
                val normalizedUid = validatePositiveId(filter.uid)
                    ?: return ThreadDetailError.InvalidInput("作者用户 ID 无效")
                resolvedFilter = ThreadDetailFilter.UserOnly(uid = normalizedUid)
                authorIdParam = normalizedUid
            }

            is ThreadDetailFilter.AuthorOnly -> {
                val providedAuthorId = filter.authorId
                if (providedAuthorId != null) {
                    val normalizedAuthorId = validatePositiveId(providedAuthorId)
                        ?: return ThreadDetailError.InvalidInput("楼主用户 ID 无效")
                    resolvedFilter = ThreadDetailFilter.AuthorOnly(authorId = normalizedAuthorId)
                    authorIdParam = normalizedAuthorId
                } else {
                    when (val discovery = resolveThreadAuthorFromPage1(normalizedTid, requireAuth, priority)) {
                        is AuthorDiscoveryResult.Found -> {
                            resolvedFilter = ThreadDetailFilter.AuthorOnly(authorId = discovery.uid)
                            authorIdParam = discovery.uid
                            discoveredOpAuthor = discovery.authorName
                        }

                        is AuthorDiscoveryResult.Failed -> return discovery.error
                    }
                }
            }
        }

        return fetchAndParseThreadPage(
            relativePath = buildViewThreadPath(
                tid = normalizedTid,
                page = page,
                authorId = authorIdParam,
            ),
            tidHint = normalizedTid,
            filter = resolvedFilter,
            knownThreadAuthorId = (resolvedFilter as? ThreadDetailFilter.AuthorOnly)?.authorId,
            fallbackOpAuthor = discoveredOpAuthor,
            targetPostId = null,
            recordHistory = recordHistory,
            forumName = forumName,
            requireAuth = requireAuth,
            priority = priority,
        )
    }

    override suspend fun loadCachedPage(
        tid: String,
        page: Int,
        filter: ThreadDetailFilter,
        forumName: String?,
        authorIdParam: String?,
    ): ThreadDetailLoadResult? {
        val normalizedTid = validatePositiveId(tid) ?: return null
        if (page < 1) return null
        val cache = pageHtmlCache ?: return null
        val forumServer = settingsRepository.settings.first().forumServer
        val relativePath = buildViewThreadPath(normalizedTid, page, authorIdParam)
        val cachedTid = extractCacheableTid(relativePath) ?: return null
        val cacheKey = cache.key(authRepository.currentAccount.value?.uid, forumServer, relativePath)
        val entry = cache.get(cachedTid, cacheKey) ?: return null
        val result = buildSuccessFromHtml(
            html = entry.html,
            finalUrl = entry.finalUrl,
            forumServer = forumServer,
            tidHint = cachedTid,
            filter = filter,
            knownThreadAuthorId = (filter as? ThreadDetailFilter.AuthorOnly)?.authorId,
            fallbackOpAuthor = null,
            targetPostId = null,
            recordHistory = false,
            forumName = forumName,
            requireAuth = isSignedIn(),
            fromCache = true,
        )
        return result as? ThreadDetailLoadResult.Success
    }

    override suspend fun loadLastPage(
        tid: String,
        recordHistory: Boolean,
        forumName: String?,
        priority: AccessPriority,
    ): ThreadDetailLoadResult {
        val normalizedTid = validatePositiveId(tid)
            ?: return ThreadDetailError.InvalidInput("主题 ID 无效")

        return fetchAndParseThreadPage(
            relativePath = "$LAST_POST_PATH_PREFIX$normalizedTid",
            tidHint = normalizedTid,
            filter = ThreadDetailFilter.All,
            knownThreadAuthorId = null,
            fallbackOpAuthor = null,
            targetPostId = null,
            recordHistory = recordHistory,
            forumName = forumName,
            requireAuth = isSignedIn(),
            priority = priority,
        )
    }

    override suspend fun loadByPostId(
        pid: String,
        tid: String?,
        recordHistory: Boolean,
        forumName: String?,
        priority: AccessPriority,
    ): ThreadDetailLoadResult {
        val normalizedPid = validatePositiveId(pid)
            ?: return ThreadDetailError.InvalidInput("楼层 ID 无效")
        val normalizedTid = if (tid.isNullOrBlank()) {
            null
        } else {
            validatePositiveId(tid)
                ?: return ThreadDetailError.InvalidInput("主题 ID 无效")
        }

        val relativePath = if (normalizedTid != null) {
            "redirect.php?goto=findpost&pid=$normalizedPid&ptid=$normalizedTid"
        } else {
            "gotopost.php?pid=$normalizedPid"
        }

        return fetchAndParseThreadPage(
            relativePath = relativePath,
            tidHint = normalizedTid,
            filter = ThreadDetailFilter.All,
            knownThreadAuthorId = null,
            fallbackOpAuthor = null,
            targetPostId = normalizedPid,
            recordHistory = recordHistory,
            forumName = forumName,
            requireAuth = isSignedIn(),
            priority = priority,
        )
    }

    override fun invalidatePageCache(tid: String) {
        val normalized = validatePositiveId(tid) ?: return
        pageHtmlCache?.invalidateThread(normalized)
    }

    override fun requestFreshPageLoad(tid: String) {
        val normalized = validatePositiveId(tid) ?: return
        freshLoadTids.add(normalized)
    }

    override suspend fun hasCachedFirstPage(tid: String): Boolean {
        val cache = pageHtmlCache ?: return false
        val normalized = validatePositiveId(tid) ?: return false
        val relativePath = buildViewThreadPath(tid = normalized, page = 1, authorId = null)
        val forumServer = settingsRepository.settings.first().forumServer
        val key = cache.key(authRepository.currentAccount.value?.uid, forumServer, relativePath)
        return cache.get(normalized, key) != null
    }

    override suspend fun warmFirstPage(tid: String): Boolean {
        val normalized = validatePositiveId(tid) ?: return false
        if (hasCachedFirstPage(normalized)) return true
        val result = loadPage(
            tid = normalized,
            page = 1,
            filter = ThreadDetailFilter.All,
            recordHistory = false,
            priority = AccessPriority.BackgroundSilent,
        )
        return result is ThreadDetailLoadResult.Success
    }

    private fun extractCacheableTid(relativePath: String): String? =
        CACHEABLE_VIEW_THREAD_REGEX.matchEntire(relativePath)?.groupValues?.get(1)?.let(::validatePositiveId)

    override suspend fun getReadingPosition(tid: String): ReadingPositionEntity? {
        val normalizedTid = validatePositiveId(tid) ?: return null
        return readingPositionMutex.withLock {
            readingPositionDao.get(normalizedTid)
        }
    }

    override suspend fun saveReadingPosition(
        tid: String,
        page: Int,
        pid: String,
        offsetPx: Int,
        filterMode: ReadingFilterMode,
        filterUid: String?,
        filterUserName: String?,
    ) {
        val normalizedTid = validatePositiveId(tid) ?: return
        val normalizedFilterUid = if (filterMode == ReadingFilterMode.NONE) {
            null
        } else {
            filterUid?.trim()?.takeIf { it.isNotEmpty() }
        }
        val normalizedFilterUserName = if (filterMode == ReadingFilterMode.NONE) {
            null
        } else {
            filterUserName?.trim()?.takeIf { it.isNotEmpty() }
        }
        withContext(NonCancellable) {
            readingPositionMutex.withLock {
                readingPositionDao.upsert(
                    ReadingPositionEntity(
                        tid = normalizedTid,
                        page = page.coerceAtLeast(1),
                        pid = pid.trim(),
                        offsetPx = offsetPx.coerceAtLeast(0),
                        filterMode = filterMode,
                        filterUid = normalizedFilterUid,
                        filterUserName = normalizedFilterUserName,
                        updatedAt = clock(),
                    ),
                )
            }
        }
    }

    override fun observeFloors(
        floorsFlow: Flow<List<PostFloor>>,
    ): Flow<List<ThreadDetailFloorItem>> = combine(
        floorsFlow,
        blacklistRepository.blockedUsernames,
    ) { floors, blocked ->
        mapFloorsInternal(floors, blocked)
    }.distinctUntilChanged()

    override fun observeVisibleFloors(
        floorsFlow: Flow<List<PostFloor>>,
    ): Flow<List<ThreadDetailFloorItem>> = observeFloors(floorsFlow)
        .map { items -> items.filterNot { it.isAuthorBlocked } }
        .distinctUntilChanged()

    override fun mapFloorsWithBlacklist(
        floors: List<PostFloor>,
        blockedUsernames: Set<String>?,
    ): List<ThreadDetailFloorItem> = mapFloorsInternal(
        floors = floors,
        blockedUsernames = blockedUsernames ?: blacklistRepository.blockedUsernames.value,
    )

    override fun filterBlockedFloors(
        floors: List<PostFloor>,
        blockedUsernames: Set<String>?,
    ): List<PostFloor> {
        val effectiveBlocked = blockedUsernames ?: blacklistRepository.blockedUsernames.value
        if (effectiveBlocked.isEmpty()) return floors
        return floors.filterNot { floor -> isAuthorBlocked(floor.author, effectiveBlocked) }
    }

    override suspend fun submitPollVote(
        fid: Int,
        tid: String,
        formhash: String,
        optionIds: List<String>,
        maxChoices: Int?,
        priority: AccessPriority,
    ): PollVoteResult {
        if (fid <= 0) {
            return ThreadDetailError.InvalidInput("版块 ID 无效")
        }
        val normalizedTid = validatePositiveId(tid)
            ?: return ThreadDetailError.InvalidInput("主题 ID 无效")
        val normalizedFormhash = formhash.trim()
        if (normalizedFormhash.isEmpty()) {
            return ThreadDetailError.InvalidInput("缺少投票令牌 formhash")
        }
        if (maxChoices != null && maxChoices < 1) {
            return ThreadDetailError.InvalidInput("最大可选数必须大于等于 1")
        }
        if (optionIds.isEmpty()) {
            return ThreadDetailError.InvalidInput("请至少选择一个投票选项")
        }
        val trimmedOptions = optionIds.map { it.trim() }
        if (trimmedOptions.any { it.isEmpty() }) {
            return ThreadDetailError.InvalidInput("投票选项 ID 无效")
        }
        val sortedOptionIds = trimmedOptions.distinct().sorted()
        if (maxChoices != null && sortedOptionIds.size > maxChoices) {
            return ThreadDetailError.InvalidInput("最多可选 $maxChoices 项")
        }
        if (!isSignedIn()) {
            return ThreadDetailError.AuthRequired(
                reason = AuthRequiredReason.NOT_LOGGED_IN,
                message = "请先登录后再投票",
            )
        }

        val fields = buildList(sortedOptionIds.size + 1) {
            add(FIELD_FORMHASH to normalizedFormhash)
            sortedOptionIds.forEach { optionId ->
                add(FIELD_POLL_ANSWERS to optionId)
            }
        }
        val forumServer = settingsRepository.settings.first().forumServer
        val accountUidAtStart = authRepository.currentAccount.value?.uid
        val response = try {
            forumHttpClient.postGbkForm(
                relativePath = buildVotePollPath(fid = fid, tid = normalizedTid),
                fields = fields,
                priority = priority,
                requireAuth = false,
            )
        } catch (e: IOException) {
            return mapThreadDetailIoException(e)
        }

        return when (val outcome = classifyPollVoteResponse(response)) {
            is PollVotePostOutcome.Failed -> outcome.error

            is PollVotePostOutcome.Succeeded -> {
                invalidatePageCache(normalizedTid)
                val landedDoc = outcome.landedPageDoc
                if (landedDoc != null) {
                    val forumBaseUrl = deriveForumBaseUrl(forumServer)
                    val avatarBaseUrl = deriveAvatarBaseUrl(forumBaseUrl)
                    val landedPage = ThreadDetailParser.parse(
                        doc = landedDoc,
                        tid = normalizedTid,
                        avatarBaseUrl = avatarBaseUrl,
                        forumBaseUrl = forumBaseUrl,
                    )
                    if (landedPage.hasPostList &&
                        landedPage.page == 1 &&
                        landedPage.meta.session.isLoggedIn &&
                        landedPage.meta.errorMessage == null
                    ) {
                        syncUnreadFromPageMeta(accountUidAtStart, landedPage.meta)
                        return PollVoteResult.Success(
                            refreshedPage = landedPage,
                            poll = landedPage.firstFloorPoll(),
                            message = outcome.message,
                        )
                    }
                }

                when (
                    val refreshed = loadPage(
                        tid = normalizedTid,
                        page = 1,
                        filter = ThreadDetailFilter.All,
                        recordHistory = false,
                        priority = priority,
                    )
                ) {
                    is ThreadDetailLoadResult.Success -> PollVoteResult.Success(
                        refreshedPage = refreshed.page,
                        poll = refreshed.poll,
                        message = outcome.message,
                    )

                    is ThreadDetailError -> refreshed
                }
            }
        }
    }

    private suspend fun resolveThreadAuthorFromPage1(
        tid: String,
        requireAuth: Boolean,
        priority: AccessPriority,
    ): AuthorDiscoveryResult {
        val response = try {
            forumHttpClient.getHtml(
                relativePath = buildViewThreadPath(tid = tid, page = 1, authorId = null),
                priority = priority,
                requireAuth = requireAuth,
            )
        } catch (e: IOException) {
            return AuthorDiscoveryResult.Failed(mapThreadDetailIoException(e))
        }

        val doc = Jsoup.parse(response.html)
        val failure = inspectPageFailure(
            doc = doc,
            meta = response.meta,
            hasPostList = doc.select(POST_LIST_SELECTOR).size == 1,
            requireAuth = requireAuth,
        )
        if (failure != null) {
            return AuthorDiscoveryResult.Failed(failure)
        }

        val authorId = ThreadDetailParser.parseThreadAuthorId(doc)?.let(::validatePositiveId)
            ?: return AuthorDiscoveryResult.Failed(ThreadDetailError.InvalidPage("无法识别楼主用户 ID"))
        val authorName = extractFirstAuthorName(doc)
        return AuthorDiscoveryResult.Found(uid = authorId, authorName = authorName)
    }

    private suspend fun fetchAndParseThreadPage(
        relativePath: String,
        tidHint: String?,
        filter: ThreadDetailFilter,
        knownThreadAuthorId: String?,
        fallbackOpAuthor: String?,
        targetPostId: String?,
        recordHistory: Boolean,
        forumName: String?,
        requireAuth: Boolean,
        priority: AccessPriority,
    ): ThreadDetailLoadResult {
        val forumServer = settingsRepository.settings.first().forumServer
        val accountUidAtStart = authRepository.currentAccount.value?.uid
        val cache = pageHtmlCache
        val forceFresh = tidHint?.let { freshLoadTids.remove(it) } == true
        val cachedTid = if (cache != null) extractCacheableTid(relativePath) else null
        val cacheKey = if (cachedTid != null && cache != null) {
            cache.key(accountUidAtStart, forumServer, relativePath)
        } else {
            null
        }
        val cachedEntry = if (!forceFresh && cachedTid != null && cacheKey != null) cache!!.get(cachedTid, cacheKey) else null
        val cacheAgeMs = if (cachedEntry != null) (clock() - cachedEntry.savedAtMs).coerceAtLeast(0L) else Long.MAX_VALUE

        if (cachedEntry != null && cachedTid != null && cacheKey != null &&
            cacheAgeMs <= ThreadPageHtmlCacheStore.STALE_TTL_MS
        ) {
            val cachedResult = buildSuccessFromHtml(
                html = cachedEntry.html,
                finalUrl = cachedEntry.finalUrl,
                forumServer = forumServer,
                tidHint = tidHint,
                filter = filter,
                knownThreadAuthorId = knownThreadAuthorId,
                fallbackOpAuthor = fallbackOpAuthor,
                targetPostId = targetPostId,
                recordHistory = recordHistory,
                forumName = forumName,
                requireAuth = requireAuth,
                fromCache = true,
            )
            if (cachedResult is ThreadDetailLoadResult.Success) {
                // Always check for updates in the background while showing the cached page first.
                // The refresh itself is single-flight and rate-limited by a short cooldown.
                scheduleBackgroundRefresh(
                    tid = cachedTid,
                    key = cacheKey,
                    page = cachedResult.page.page,
                    relativePath = relativePath,
                    forumServer = forumServer,
                    tidHint = tidHint,
                    filter = filter,
                    requireAuth = requireAuth,
                )
                return cachedResult
            }
        }

        val response = try {
            forumHttpClient.getHtml(
                relativePath = relativePath,
                priority = priority,
                requireAuth = requireAuth,
            )
        } catch (e: IOException) {
            if (cachedEntry != null && cachedTid != null &&
                cacheAgeMs <= ThreadPageHtmlCacheStore.FALLBACK_TTL_MS
            ) {
                val fallback = buildSuccessFromHtml(
                    html = cachedEntry.html,
                    finalUrl = cachedEntry.finalUrl,
                    forumServer = forumServer,
                    tidHint = tidHint,
                    filter = filter,
                    knownThreadAuthorId = knownThreadAuthorId,
                    fallbackOpAuthor = fallbackOpAuthor,
                    targetPostId = targetPostId,
                    recordHistory = recordHistory,
                    forumName = forumName,
                    requireAuth = requireAuth,
                    fromCache = true,
                    offlineFallback = true,
                )
                if (fallback is ThreadDetailLoadResult.Success) return fallback
            }
            return mapThreadDetailIoException(e)
        }

        val result = buildSuccessFromHtml(
            html = response.html,
            finalUrl = response.url,
            forumServer = forumServer,
            tidHint = tidHint,
            filter = filter,
            knownThreadAuthorId = knownThreadAuthorId,
            fallbackOpAuthor = fallbackOpAuthor,
            targetPostId = targetPostId,
            recordHistory = recordHistory,
            forumName = forumName,
            requireAuth = requireAuth,
        )
        if (result is ThreadDetailLoadResult.Success && cachedTid != null && cacheKey != null &&
            result.page.hasPostList && result.page.meta.errorMessage == null
        ) {
            cache!!.put(cachedTid, cacheKey, response.html, response.url, clock())
            schedulePrefetchNextPage(cachedTid, result, filter, priority)
        }
        return result
    }

    private suspend fun buildSuccessFromHtml(
        html: String,
        finalUrl: String,
        forumServer: String,
        tidHint: String?,
        filter: ThreadDetailFilter,
        knownThreadAuthorId: String?,
        fallbackOpAuthor: String?,
        targetPostId: String?,
        recordHistory: Boolean,
        forumName: String?,
        requireAuth: Boolean,
        fromCache: Boolean = false,
        offlineFallback: Boolean = false,
    ): ThreadDetailLoadResult {
        val accountUidAtStart = authRepository.currentAccount.value?.uid
        val doc = Jsoup.parse(html)
        val forumBaseUrl = deriveForumBaseUrl(forumServer)
        val avatarBaseUrl = deriveAvatarBaseUrl(forumBaseUrl)
        val effectiveTidHint = tidHint
            ?: extractTidFromUrl(finalUrl)
            ?: extractTidFromHeadScript(doc)
        val parsed = ThreadDetailParser.parse(
            doc = doc,
            tid = effectiveTidHint,
            avatarBaseUrl = avatarBaseUrl,
            forumBaseUrl = forumBaseUrl,
        )

        val failure = inspectPageFailure(
            doc = doc,
            meta = parsed.meta,
            hasPostList = parsed.hasPostList,
            requireAuth = requireAuth,
        )
        if (failure != null) {
            return failure
        }
        syncUnreadFromPageMeta(accountUidAtStart, parsed.meta)

        val resolvedForumName = forumName?.trim()?.takeIf { it.isNotEmpty() }
            ?: extractForumNameFromNav(doc)
        val resolvedThreadAuthorId = knownThreadAuthorId
            ?: parsed.floors.firstOrNull { it.floor == 1 }?.uid?.let(::validatePositiveId)

        if (recordHistory) {
            recordBrowseHistoryIfValid(
                parsed = parsed,
                filter = filter,
                forumName = resolvedForumName.orEmpty(),
                fallbackOpAuthor = fallbackOpAuthor,
            )
        }

        return ThreadDetailLoadResult.Success(
            page = parsed,
            filter = filter,
            threadAuthorId = resolvedThreadAuthorId,
            forumName = resolvedForumName,
            targetPostId = targetPostId,
            fromCache = fromCache,
            offlineFallback = offlineFallback,
        )
    }

    override fun observeBackgroundUpdates(): Flow<ThreadBackgroundUpdate> = backgroundUpdates.asSharedFlow()

    override suspend fun awaitBackgroundRefresh(tid: String) {
        val signals = synchronized(pendingRefreshSignals) {
            pendingRefreshSignals[tid]?.toList().orEmpty()
        }
        signals.forEach { it.await() }
    }

    private fun registerRefreshSignal(tid: String): CompletableDeferred<Unit> {
        val signal = CompletableDeferred<Unit>()
        synchronized(pendingRefreshSignals) {
            pendingRefreshSignals.getOrPut(tid) { HashSet() }.add(signal)
        }
        return signal
    }

    private fun completeRefreshSignal(tid: String, signal: CompletableDeferred<Unit>) {
        synchronized(pendingRefreshSignals) {
            pendingRefreshSignals[tid]?.let { signals ->
                signals.remove(signal)
                if (signals.isEmpty()) pendingRefreshSignals.remove(tid)
            }
        }
        signal.complete(Unit)
    }

    /**
     * Checks a cached page in the background without touching the visible UI.
     * A 64-bit FNV-1a fingerprint skips Jsoup parsing completely when the HTML is unchanged;
     * otherwise floors are diffed by `postId` so the open page can merge only what changed.
     */
    private fun scheduleBackgroundRefresh(
        tid: String,
        key: String,
        page: Int,
        relativePath: String,
        forumServer: String,
        tidHint: String?,
        filter: ThreadDetailFilter,
        requireAuth: Boolean,
    ) {
        val cache = pageHtmlCache ?: return
        if (backgroundRefreshJobs.containsKey(key)) return
        val signal = registerRefreshSignal(tid)
        val job = backgroundScope.launch(start = CoroutineStart.LAZY) {
            try {
                val cachedEntry = cache.get(tid, key) ?: return@launch
                val lastCheck = lastBackgroundCheckAtMs[key] ?: 0L
                val now = clock()
                if (now - lastCheck < BACKGROUND_CHECK_COOLDOWN_MS) return@launch
                lastBackgroundCheckAtMs[key] = now
                val response = forumHttpClient.getHtml(
                    relativePath = relativePath,
                    priority = AccessPriority.BackgroundSilent,
                    requireAuth = requireAuth,
                )
                if (ThreadPageDiff.htmlFingerprint(response.html) ==
                    ThreadPageDiff.htmlFingerprint(cachedEntry.html)
                ) {
                    backgroundUpdates.tryEmit(
                        ThreadBackgroundUpdate(tid = tid, page = page, filter = filter, hasChanges = false),
                    )
                    return@launch
                }
                val forumBaseUrl = deriveForumBaseUrl(forumServer)
                val avatarBaseUrl = deriveAvatarBaseUrl(forumBaseUrl)
                val resolvedTid = tidHint ?: extractTidFromUrl(response.url) ?: tid
                val doc = Jsoup.parse(response.html)
                val parsed = ThreadDetailParser.parse(
                    doc = doc,
                    tid = resolvedTid,
                    avatarBaseUrl = avatarBaseUrl,
                    forumBaseUrl = forumBaseUrl,
                )
                if (parsed.hasPostList && parsed.meta.errorMessage == null) {
                    val previous = ThreadDetailParser.parse(
                        doc = Jsoup.parse(cachedEntry.html),
                        tid = resolvedTid,
                        avatarBaseUrl = avatarBaseUrl,
                        forumBaseUrl = forumBaseUrl,
                    )
                    val diff = ThreadPageDiff.diffFloors(previous.floors, parsed.floors)
                    cache.put(tid, key, response.html, response.url, clock())
                    backgroundUpdates.tryEmit(
                        ThreadBackgroundUpdate(
                            tid = tid,
                            page = parsed.page,
                            filter = filter,
                            addedFloors = diff.added,
                            updatedFloors = diff.updated,
                            newLastPage = parsed.lastPage,
                            hasChanges = diff.hasChanges,
                        ),
                    )
                }
            } catch (_: Exception) {
                // Best-effort refresh: cached content remains usable.
            } finally {
                backgroundRefreshJobs.remove(key, coroutineContext[Job])
                completeRefreshSignal(tid, signal)
            }
        }
        if (backgroundRefreshJobs.putIfAbsent(key, job) == null) job.start()
        else completeRefreshSignal(tid, signal)
    }

    private fun schedulePrefetchNextPage(
        tid: String,
        loaded: ThreadDetailLoadResult.Success,
        filter: ThreadDetailFilter,
        priority: AccessPriority,
    ) {
        if (pageHtmlCache == null) return
        if (priority == AccessPriority.BackgroundSilent) return
        if (filter is ThreadDetailFilter.AuthorOnly && filter.authorId == null) return
        val nextPage = loaded.page.page + 1
        if (nextPage > loaded.page.lastPage) return
        val jobKey = "$tid:$nextPage:${filter.hashCode()}"
        if (prefetchJobs.containsKey(jobKey)) return
        val job = backgroundScope.launch(start = CoroutineStart.LAZY) {
            try {
                loadPage(
                    tid = tid,
                    page = nextPage,
                    filter = filter,
                    recordHistory = false,
                    priority = AccessPriority.BackgroundSilent,
                )
            } catch (_: Exception) {
                // Prefetch is best-effort.
            } finally {
                prefetchJobs.remove(jobKey, coroutineContext[Job])
            }
        }
        if (prefetchJobs.putIfAbsent(jobKey, job) == null) job.start() else job.cancel()
    }

    private suspend fun recordBrowseHistoryIfValid(
        parsed: ThreadDetailPage,
        filter: ThreadDetailFilter,
        forumName: String,
        fallbackOpAuthor: String?,
    ) {
        val validTid = parsed.tid?.let(::validatePositiveId) ?: return
        val normalizedTitle = parsed.title.trim()
        if (normalizedTitle.isEmpty()) return

        val verifiedOpAuthor = parsed.floors
            .firstOrNull { it.floor == 1 }
            ?.author
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: if (filter is ThreadDetailFilter.AuthorOnly) {
                fallbackOpAuthor?.trim()?.takeIf { it.isNotEmpty() }
                    ?: parsed.floors.firstOrNull()?.author?.trim()?.takeIf { it.isNotEmpty() }
            } else {
                null
            }

        val existing = if (verifiedOpAuthor == null || forumName.isEmpty()) {
            browseHistoryDao.observeRecent(Int.MAX_VALUE)
                .first()
                .firstOrNull { it.tid == validTid }
        } else {
            null
        }

        val author = verifiedOpAuthor ?: existing?.author?.trim().orEmpty()
        val effectiveForumName = forumName.ifEmpty { existing?.forumName.orEmpty() }
        val fidString = if (parsed.fid > 0) parsed.fid.toString() else existing?.fid.orEmpty()

        browseHistoryDao.upsert(
            BrowseHistoryEntity(
                tid = validTid,
                title = normalizedTitle,
                fid = fidString,
                forumName = effectiveForumName,
                author = author,
                lastVisitedAt = clock(),
            ),
        )
        browseHistoryDao.trimTo(maxBrowseHistory)
    }

    private fun inspectPageFailure(
        doc: Document,
        meta: DiscuzPageMeta,
        hasPostList: Boolean,
        requireAuth: Boolean,
    ): ThreadDetailError? {
        val alertError = meta.errorMessage?.trim()?.takeIf { it.isNotEmpty() }
        if (alertError != null) {
            return classifyPageMessageError(
                message = alertError,
                doc = doc,
                isLoggedIn = meta.session.isLoggedIn,
                requireAuth = requireAuth,
            )
        }

        if (!hasPostList) {
            val alertInfo = extractAlertInfo(doc)
            if (alertInfo != null) {
                return classifyPageMessageError(
                    message = alertInfo,
                    doc = doc,
                    isLoggedIn = meta.session.isLoggedIn,
                    requireAuth = requireAuth,
                )
            }
            if (!requireAuth && !meta.session.isLoggedIn && hasLoginForm(doc)) {
                return ThreadDetailError.AuthRequired(
                    reason = AuthRequiredReason.NOT_LOGGED_IN,
                    message = "请先登录后查看该主题",
                )
            }
            return ThreadDetailError.InvalidPage("帖子详情页面解析失败")
        }

        return null
    }

    private fun classifyPageMessageError(
        message: String,
        doc: Element,
        isLoggedIn: Boolean,
        requireAuth: Boolean,
    ): ThreadDetailError {
        if (!requireAuth && !isLoggedIn && (hasLoginForm(doc) || isAuthRequiredMessage(message))) {
            return ThreadDetailError.AuthRequired(
                reason = AuthRequiredReason.NOT_LOGGED_IN,
                message = message,
            )
        }
        return ThreadDetailError.SiteError(message)
    }

    private fun classifyPollVoteResponse(response: ForumHtmlResponse): PollVotePostOutcome {
        val rawBody = response.html
        if (rawBody.isBlank()) {
            return PollVotePostOutcome.Failed(ThreadDetailError.InvalidPage("投票响应为空"))
        }

        if (rawBody.contains("<root", ignoreCase = true)) {
            val xmlDoc = Jsoup.parse(rawBody, "", Parser.xmlParser())
            val rootEl = xmlDoc.select("root").lastOrNull()
            if (rootEl != null) {
                return classifyPollVoteXmlRoot(rootEl.text())
            }
        }

        val doc = Jsoup.parse(rawBody)
        val checkLoginForm = !response.meta.session.isLoggedIn
        val alertError = DiscuzCommonParser.parseErrorMessage(doc)?.trim()?.takeIf { it.isNotEmpty() }
        if (alertError != null) {
            return classifyPollErrorMessage(alertError, doc, checkLoginForm)
        }

        val alertInfo = extractAlertInfo(doc)
        if (alertInfo != null) {
            return if (isPollVoteSuccessMessage(alertInfo)) {
                PollVotePostOutcome.Succeeded(message = alertInfo)
            } else {
                classifyPollErrorMessage(alertInfo, doc, checkLoginForm)
            }
        }

        if (doc.select(POST_LIST_SELECTOR).size == 1) {
            return if (response.meta.session.isLoggedIn) {
                PollVotePostOutcome.Succeeded(
                    message = "",
                    landedPageDoc = doc,
                )
            } else {
                PollVotePostOutcome.Failed(
                    ThreadDetailError.AuthRequired(
                        reason = AuthRequiredReason.SESSION_STILL_UNAUTHENTICATED,
                        message = "登录已失效，请重新登录后再投票",
                    ),
                )
            }
        }

        if (checkLoginForm && hasLoginForm(doc)) {
            return PollVotePostOutcome.Failed(
                ThreadDetailError.AuthRequired(
                    reason = AuthRequiredReason.SESSION_STILL_UNAUTHENTICATED,
                    message = "请先登录后再投票",
                ),
            )
        }

        return PollVotePostOutcome.Failed(ThreadDetailError.InvalidPage("投票响应页面无法识别"))
    }

    private fun classifyPollVoteXmlRoot(rawInner: String): PollVotePostOutcome {
        val fragment = Jsoup.parseBodyFragment(rawInner)

        val alertError = fragment.firstMatch("div.alert_error")?.let(::cleanElementText)
        if (alertError != null) {
            return classifyPollErrorMessage(alertError, fragment, checkLoginForm = true)
        }

        val alertInfo = extractAlertInfo(fragment)
        if (alertInfo != null) {
            return if (isPollVoteSuccessMessage(alertInfo)) {
                PollVotePostOutcome.Succeeded(message = alertInfo)
            } else {
                classifyPollErrorMessage(alertInfo, fragment, checkLoginForm = true)
            }
        }

        val visibleText = cleanElementText(fragment.body()).orEmpty()
        if (isPollVoteSuccessMessage(visibleText)) {
            return PollVotePostOutcome.Succeeded(message = visibleText)
        }
        if (visibleText.isNotEmpty()) {
            return classifyPollErrorMessage(visibleText, fragment, checkLoginForm = true)
        }

        val hasQuickForwardRedirect =
            (rawInner.contains("viewthread.php", ignoreCase = true) && rawInner.contains("location", ignoreCase = true)) ||
                rawInner.contains("succeedhandle_", ignoreCase = true)
        return if (hasQuickForwardRedirect) {
            PollVotePostOutcome.Succeeded(message = "")
        } else {
            PollVotePostOutcome.Failed(ThreadDetailError.InvalidPage("投票响应内容为空"))
        }
    }

    private fun classifyPollErrorMessage(
        message: String,
        container: Element,
        checkLoginForm: Boolean,
    ): PollVotePostOutcome.Failed = if (isAuthRequiredMessage(message) || (checkLoginForm && hasLoginForm(container))) {
        PollVotePostOutcome.Failed(
            ThreadDetailError.AuthRequired(
                reason = AuthRequiredReason.SESSION_STILL_UNAUTHENTICATED,
                message = message,
            ),
        )
    } else {
        PollVotePostOutcome.Failed(ThreadDetailError.SiteError(message))
    }

    private fun syncUnreadFromPageMeta(accountUidAtStart: String?, meta: DiscuzPageMeta) {
        if (accountUidAtStart != null && authRepository.currentAccount.value?.uid == accountUidAtStart &&
            meta.session.isLoggedIn && (meta.session.uid == null || meta.session.uid == accountUidAtStart)
        ) notifyRepository.updateFromPageMeta(meta.promptCounts)
    }

    private fun isSignedIn(): Boolean = authRepository.currentAccount.value != null

    private fun mapFloorsInternal(
        floors: List<PostFloor>,
        blockedUsernames: Set<String>,
    ): List<ThreadDetailFloorItem> = floors.map { floor ->
        ThreadDetailFloorItem(
            floor = floor,
            isAuthorBlocked = isAuthorBlocked(floor.author, blockedUsernames),
        )
    }

    private fun isAuthorBlocked(
        author: String,
        blockedUsernames: Set<String>,
    ): Boolean {
        if (blockedUsernames.isEmpty()) return false
        val normalized = author.trim()
        return normalized.isNotEmpty() && normalized in blockedUsernames
    }

    private fun ThreadDetailPage.firstFloorPoll() =
        floors.firstOrNull { it.floor == 1 }?.poll

    private sealed interface AuthorDiscoveryResult {
        data class Found(val uid: String, val authorName: String?) : AuthorDiscoveryResult
        data class Failed(val error: ThreadDetailError) : AuthorDiscoveryResult
    }

    private sealed interface PollVotePostOutcome {
        data class Succeeded(
            val message: String,
            val landedPageDoc: Document? = null,
        ) : PollVotePostOutcome

        data class Failed(val error: ThreadDetailError) : PollVotePostOutcome
    }

    companion object {
        const val DEFAULT_MAX_BROWSE_HISTORY: Int = 500
        /** Minimum gap between two silent background checks of the same cached page. */
        const val BACKGROUND_CHECK_COOLDOWN_MS: Long = 30_000L

        private const val POST_LIST_SELECTOR = "div#wrap div#postlist"
        private const val LAST_POST_PATH_PREFIX = "redirect.php?goto=lastpost&from=fastpost&tid="
        private const val AVATAR_PATH = "uc_server/data/avatar/"
        private const val FIELD_FORMHASH = "formhash"
        private const val FIELD_POLL_ANSWERS = "pollanswers[]"

        private val AUTH_REQUIRED_MARKERS = listOf(
            "尚未登录",
            "未登录",
            "请先登录",
            "请登录",
            "没有登录",
            "登录后",
            "用户组(游客)",
            "游客无法",
        )

        private val POLL_SUCCESS_MARKERS = listOf(
            "投票已经提交",
            "投票已提交",
            "投票成功",
        )

        private val POLL_ERROR_MARKERS = listOf(
            "对不起",
            "抱歉",
            "失败",
            "错误",
            "无效",
            "不能",
            "无法",
            "无权",
            "已经投过",
            "已投过",
            "已参与过",
            "重复投票",
            "过期",
            "已结束",
            "已经关闭",
            "已关闭",
            "最多只能选择",
            "请选择",
        )

        private val HEAD_SCRIPT_TID_REGEX = Regex("""\btid\s*=\s*parseInt\(\s*['"](\d+)['"]\s*\)""")
        private val CACHEABLE_VIEW_THREAD_REGEX =
            Regex("""^viewthread\.php\?tid=(\d+)&page=(\d+)(?:&authorid=(\d+))?$""")

        internal fun validatePositiveId(raw: String?): String? {
            val trimmed = raw?.trim() ?: return null
            if (trimmed.isEmpty() || !trimmed.all { it in '0'..'9' }) return null
            val numeric = trimmed.toLongOrNull() ?: return null
            return if (numeric > 0L) trimmed else null
        }

        internal fun buildViewThreadPath(
            tid: String,
            page: Int,
            authorId: String?,
        ): String = if (authorId != null) {
            "viewthread.php?tid=$tid&page=$page&authorid=$authorId"
        } else {
            "viewthread.php?tid=$tid&page=$page"
        }

        internal fun buildVotePollPath(fid: Int, tid: String): String =
            "misc.php?action=votepoll&fid=$fid&tid=$tid&pollsubmit=yes&quickforward=yes&inajax=1"

        internal fun deriveForumBaseUrl(forumServer: String): String? {
            val trimmed = forumServer.trim().trimEnd('/')
            if (trimmed.isEmpty()) return null
            return if (trimmed.endsWith("/forum", ignoreCase = true)) {
                "$trimmed/"
            } else {
                "$trimmed/forum/"
            }
        }

        internal fun deriveAvatarBaseUrl(forumBaseUrl: String?): String? =
            forumBaseUrl?.let { "$it$AVATAR_PATH" }

        internal fun extractTidFromUrl(url: String?): String? {
            if (url.isNullOrBlank()) return null
            val candidate = DiscuzUrlHelper.extractQueryParam(url, "tid")
                ?: DiscuzUrlHelper.extractQueryParam(url, "ptid")
            return validatePositiveId(candidate)
        }

        internal fun extractTidFromHeadScript(doc: Document): String? {
            for (script in doc.head().select("script")) {
                val data = script.data()
                if (data.isEmpty()) continue
                val match = HEAD_SCRIPT_TID_REGEX.find(data) ?: continue
                val candidate = validatePositiveId(match.groupValues[1])
                if (candidate != null) return candidate
            }
            return null
        }

        private fun extractForumNameFromNav(doc: Document): String? {
            val navEl = doc.firstMatch("div#nav") ?: return null
            for (link in navEl.select("a")) {
                val href = link.attr("href")
                if (href.indexOf("fid=") > 0) {
                    val text = DiscuzTextDecoder.decodeDoubleEscapedEntities(link.text()).trim()
                    if (text.isNotEmpty()) return text
                }
            }
            return null
        }

        private fun extractFirstAuthorName(doc: Document): String? {
            val anchor = doc.firstMatch("td.postauthor div.postinfo a") ?: return null
            return DiscuzTextDecoder.decodeDoubleEscapedEntities(anchor.text()).trim().ifEmpty { null }
        }

        private fun extractAlertInfo(container: Element): String? {
            val infoEl = container.firstMatch("div.alert_info") ?: return null
            return cleanElementText(infoEl)
        }

        private fun cleanElementText(element: Element): String? {
            val cloned = element.clone()
            cloned.select("script, style, a").remove()
            val decoded = DiscuzTextDecoder.decodeDoubleEscapedEntities(cloned.text()).trim()
            return decoded.ifEmpty { null }
        }

        private fun hasLoginForm(container: Element): Boolean =
            container.select("form[name=login], form#loginform, input[name=loginsubmit]").isNotEmpty()

        private fun isAuthRequiredMessage(message: String): Boolean =
            message.isNotEmpty() && AUTH_REQUIRED_MARKERS.any { marker -> message.contains(marker) }

        private fun isPollVoteSuccessMessage(message: String): Boolean {
            if (message.isEmpty()) return false
            if (isAuthRequiredMessage(message)) return false
            if (POLL_ERROR_MARKERS.any { marker -> message.contains(marker) }) return false
            return POLL_SUCCESS_MARKERS.any { marker -> message.contains(marker) }
        }
    }
}
