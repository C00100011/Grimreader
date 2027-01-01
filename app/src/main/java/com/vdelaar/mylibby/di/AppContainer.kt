package com.vdelaar.mylibby.di

import android.content.Context
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import com.vdelaar.mylibby.core.database.AppDatabase
import com.vdelaar.mylibby.core.datastore.SettingsRepository
import com.vdelaar.mylibby.core.network.ApiProvider
import com.vdelaar.mylibby.core.security.TokenStore
import com.vdelaar.mylibby.data.AuthRepository
import com.vdelaar.mylibby.data.DownloadRepository
import com.vdelaar.mylibby.data.LibraryRepository
import com.vdelaar.mylibby.data.ReadingRepository
import com.vdelaar.mylibby.data.ShelfmarkRepository
import com.vdelaar.mylibby.data.StatsRepository
import com.vdelaar.mylibby.data.SyncScheduler
import com.vdelaar.mylibby.tts.TtsController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/** Manual dependency graph: one instance of each service for the whole app. */
class AppContainer(context: Context) {
    val appContext: Context = context.applicationContext
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val settings = SettingsRepository(context, appScope)
    val tokens = TokenStore(context)
    val db = AppDatabase.build(context)
    /** Extra headers / a client certificate for a proxy or tunnel in front of the server (off unless configured). */
    val gateway = com.vdelaar.mylibby.core.network.GatewayAuth(tokens)
    val api = ApiProvider(
        context.applicationContext, settings, tokens, gateway,
        isOpen = { ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) },
    )
    val sync = SyncScheduler(context)
    val auth = AuthRepository(api, tokens, settings, db)
    val library = LibraryRepository(api, db, settings, sync)
    /** The reader's own shelves: on the device, and kept in step with Grimmory's when connected. */
    val shelves = com.vdelaar.mylibby.data.ShelfRepository(
        db, com.vdelaar.mylibby.data.GrimmoryShelfRemote(api), appScope,
        connected = { !settings.app.value.noServer && tokens.accessToken != null },
        favouritesShelfId = { settings.app.value.favouritesShelfId },
        cacheBooks = { library.cache(it) },
        requestSync = { sync.requestSync() },
    )
    val reading = ReadingRepository(api, db, sync, settings)
    /** The full Grimmory synchronisation: changes out, book list and covers kept on the device. */
    val librarySync = com.vdelaar.mylibby.data.SyncRepository(
        context.applicationContext, api, settings, tokens, library, shelves, reading, appScope,
        push = { com.vdelaar.mylibby.data.pushPendingChanges(this@AppContainer) },
    )
    val downloads = DownloadRepository(context, api, db, settings)
    val stats = StatsRepository(api, db, settings, sync)
    val koboImport = com.vdelaar.mylibby.data.KoboImportRepository(context.applicationContext, db, pullBook = { id, title -> stats.pullBookSessions(id, title) }, pushSessions = { stats.pushSessions() })
    val shelfmark = ShelfmarkRepository(api, settings, tokens)
    val tts = TtsController(context, settings, appScope)
    val localBooks = com.vdelaar.mylibby.data.LocalBooksRepository(context, db)
    val demo = com.vdelaar.mylibby.data.DemoRepository(context, settings, localBooks)
    val opds = com.vdelaar.mylibby.data.OpdsRepository(settings, tokens, localBooks, java.io.File(context.cacheDir, "opds"), gatewayClient = { b -> api.withGateway(b) }).also { o ->
        api.opdsImageClient = o.client // covers of a protected catalog need its login
    }
    val hardcover = com.vdelaar.mylibby.data.HardcoverRepository(
        tokens,
        com.vdelaar.mylibby.core.network.HardcoverClient(tokens),
        library,
        com.vdelaar.mylibby.data.HardcoverCache(java.io.File(context.cacheDir, "hardcover")),
    )
    /** FreeDict dictionaries downloaded to the device: lookups in them need no network. */
    val dictionaryPacks = com.vdelaar.mylibby.data.dict.DictionaryPacks(
        java.io.File(context.filesDir, "dictionaries"), com.vdelaar.mylibby.data.OkDictionaryHttp(),
        com.vdelaar.mylibby.data.dict.OkPackDownloader(), com.vdelaar.mylibby.data.dict.SqlitePackIndexStore(),
    )
    /** Wiktionary (via Kaikki.org) downloaded per language: definitions, examples and synonyms with no network. */
    val wiktionary = com.vdelaar.mylibby.data.dict.WiktionaryPacks(
        java.io.File(context.filesDir, "wiktionary"), com.vdelaar.mylibby.data.dict.OkPackDownloader(gzip = true), com.vdelaar.mylibby.data.dict.SqliteWiktStore(),
    )
    val discover = com.vdelaar.mylibby.data.DiscoverRepository(db, settings, library, com.vdelaar.mylibby.data.HardcoverCache(java.io.File(context.cacheDir, "openlibrary")))
    val swipe = com.vdelaar.mylibby.data.SwipeRepository(db, discover, library)
    /** The on-device model (Gemini Nano) and the book chat built on it; the chat is hidden on phones without the model. */
    val localAi: com.vdelaar.mylibby.ai.LocalAi = com.vdelaar.mylibby.ai.GeminiNanoAi()
    val bookChat = com.vdelaar.mylibby.ai.BookChatEngine(db.bookChunks(), localAi)
    val personalData = com.vdelaar.mylibby.data.PersonalDataRepository(db, settings, sync)
}
