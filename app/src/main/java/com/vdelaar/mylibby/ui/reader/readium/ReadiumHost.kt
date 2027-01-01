package com.vdelaar.mylibby.ui.reader.readium

import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.background
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.view.ActionMode
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.doOnAttach
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.fragment.app.FragmentContainerView
import androidx.fragment.app.FragmentFactory
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.lifecycleScope
import com.github.barteksc.pdfviewer.PDFView
import com.github.barteksc.pdfviewer.util.FitPolicy
import com.vdelaar.mylibby.core.datastore.PageFlow
import com.vdelaar.mylibby.core.datastore.ReaderFont
import com.vdelaar.mylibby.core.datastore.ReaderSettings
import com.vdelaar.mylibby.core.datastore.ThemeColors
import com.vdelaar.mylibby.ui.reader.SelectionAction
import com.vdelaar.mylibby.ui.reader.readium.curl.PageTurner
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import org.readium.adapter.pdfium.navigator.PdfiumEngineProvider
import org.readium.adapter.pdfium.navigator.PdfiumPreferences
import org.readium.r2.navigator.DecorableNavigator
import org.readium.r2.navigator.Decoration
import org.readium.r2.navigator.OverflowableNavigator
import org.readium.r2.navigator.SelectableNavigator
import org.readium.r2.navigator.VisualNavigator
import org.readium.r2.navigator.epub.EpubNavigatorFactory
import org.readium.r2.navigator.epub.EpubNavigatorFragment
import org.readium.r2.navigator.epub.EpubPreferences
import org.readium.r2.navigator.epub.css.FontStyle
import org.readium.r2.navigator.epub.css.FontWeight
import org.readium.r2.navigator.input.InputListener
import org.readium.r2.navigator.input.TapEvent
import org.readium.r2.navigator.pdf.PdfNavigatorFactory
import org.readium.r2.navigator.pdf.PdfNavigatorFragment
import org.readium.r2.navigator.preferences.Axis
import org.readium.r2.navigator.preferences.Color
import org.readium.r2.navigator.preferences.ColumnCount
import org.readium.r2.navigator.preferences.Fit
import org.readium.r2.navigator.preferences.FontFamily
import org.readium.r2.navigator.preferences.TextAlign
import org.readium.r2.navigator.preferences.Theme
import org.readium.r2.shared.ExperimentalReadiumApi
import org.readium.r2.shared.publication.Locator
import org.readium.r2.shared.publication.services.search.search
import org.readium.r2.shared.util.AbsoluteUrl

private const val TAG = "ReadiumNavigator"

/** What Readium shows when Android restores the activity after the process died: nothing, and the reader closes. */
@OptIn(ExperimentalReadiumApi::class)
class ReadiumFragmentFactory : FragmentFactory() {
    override fun instantiate(classLoader: ClassLoader, className: String): Fragment = when (className) {
        EpubNavigatorFragment::class.java.name -> EpubNavigatorFragment.createDummyFactory().instantiate(classLoader, className)
        PdfNavigatorFragment::class.java.name -> PdfNavigatorFragment.createDummyFactory(PdfiumEngineProvider()).instantiate(classLoader, className)
        else -> super.instantiate(classLoader, className)
    }
}

/** Readium can't show a restored navigator and throws when it resumes. The reader opens the book again by itself. */
fun FragmentManager.removeRestoredReadium() {
    findFragmentByTag(TAG)?.let { beginTransaction().remove(it).commitNow() }
}

/** The selection menu entries Readium's reader offers: the ones that need no highlight storage. */
val ReadiumSelectionActions = listOf(SelectionAction.TRANSLATE, SelectionAction.LOOKUP, SelectionAction.COPY, SelectionAction.SHARE)

/** What the Readium navigator reports back to the reader (the same view model the Foliate reader uses). */
interface ReadiumEvents {
    fun onLocator(locator: Locator)
    fun onTap(x: Float, y: Float)
    fun onExternalLink(url: String)
    fun onSelection(text: String, locator: Locator, action: SelectionAction)
    fun onError(message: String)
}

/** Commands from the shared reader controls to whichever Readium navigator is on screen. */
@OptIn(ExperimentalReadiumApi::class)
class ReadiumController(val book: ReadiumBook) {
    internal var navigator: VisualNavigator? = null
    internal var turner: PageTurner? = null // EPUB only
    internal var scope: kotlinx.coroutines.CoroutineScope? = null
    private var searchJob: kotlinx.coroutines.Job? = null

    fun next() { turner?.turn(forward = true) ?: (navigator as? OverflowableNavigator)?.goForward(animated = false) }
    fun prev() { turner?.turn(forward = false) ?: (navigator as? OverflowableNavigator)?.goBackward(animated = false) }

    fun goTo(target: String) {
        val nav = navigator ?: return
        turner?.overlay?.abort()
        scope?.launch {
            book.locatorFor(target)?.let { nav.go(it, animated = false) }
        }
    }

    fun goToFraction(fraction: Double) {
        val nav = navigator ?: return
        turner?.overlay?.abort()
        scope?.launch { book.atFraction(fraction)?.let { nav.go(it, animated = false) } }
    }

    /** A point inside the chapter being read. */
    fun goToChapterFraction(fraction: Double) {
        val nav = navigator ?: return
        turner?.overlay?.abort()
        val here = nav.currentLocator.value
        nav.go(here.copy(locations = here.locations.copy(progression = fraction.coerceIn(0.0, 1.0), position = null, totalProgression = null)), animated = false)
    }

    fun currentLocator(): Locator? = navigator?.currentLocator?.value

    /** Where the text on screen starts, to read aloud from. */
    suspend fun firstVisible(): Locator? = navigator?.let { it.firstVisibleElementLocator() ?: it.currentLocator.value }

    /** The sentence being read aloud, which the page shows highlighted. */
    internal val spoken = MutableStateFlow<Locator?>(null)

    /** Highlights the sentence at [locator] and turns to its page; null removes the highlight. */
    fun showSpoken(locator: Locator?) {
        spoken.value = locator
        if (locator != null) navigator?.go(locator, animated = false)
    }

    fun cancelSearch() { searchJob?.cancel() }

    fun search(query: String, onResults: (label: String, items: List<SearchHit>) -> Unit, onDone: () -> Unit) {
        searchJob?.cancel()
        val s = scope ?: return onDone()
        searchJob = s.launch {
            try {
                val iterator = book.publication.search(query) ?: return@launch
                try {
                    var total = 0
                    while (total < 300) {
                        val page = iterator.next().getOrNull() ?: break
                        val hits = page.locators.map { SearchHit(it) }
                        if (hits.isNotEmpty()) {
                            total += hits.size
                            onResults(hits.first().locator.title.orEmpty(), hits)
                        }
                    }
                } finally {
                    iterator.close()
                }
            } finally {
                onDone()
            }
        }
    }
}

class SearchHit(val locator: Locator)

private tailrec fun Context.findActivity(): FragmentActivity? = when (this) {
    is FragmentActivity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

@OptIn(ExperimentalReadiumApi::class)
private fun fonts(config: EpubNavigatorFragment.Configuration) {
    // The same fonts Foliate reads from the app, so both engines set a book in the same typeface.
    fun family(name: String, file: String, hasBold: Boolean = true) = config.addFontFamilyDeclaration(FontFamily(name)) {
        addFontFace {
            addSource("reader/fonts/$file-400-normal.woff2")
            setFontStyle(FontStyle.NORMAL)
            setFontWeight(FontWeight.NORMAL)
        }
        addFontFace {
            addSource("reader/fonts/$file-400-italic.woff2")
            setFontStyle(FontStyle.ITALIC)
            setFontWeight(FontWeight.NORMAL)
        }
        if (hasBold) addFontFace {
            addSource("reader/fonts/$file-700-normal.woff2")
            setFontStyle(FontStyle.NORMAL)
            setFontWeight(FontWeight.BOLD)
        }
    }
    family("Literata", "Literata")
    family("Merriweather", "Merriweather")
    family("Lora", "Lora")
    family("Atkinson Hyperlegible", "AtkinsonHyperlegible")
    family("OpenDyslexic", "OpenDyslexic")
}

/** Maps the reader's settings onto Readium's EPUB preferences, so the page looks the way the Foliate reader draws it. */
@OptIn(ExperimentalReadiumApi::class)
fun epubPreferences(s: ReaderSettings, c: ThemeColors, columns: Int): EpubPreferences = EpubPreferences(
    backgroundColor = Color(c.bg.toInt()),
    textColor = Color(c.fg.toInt()),
    theme = if (c.dark) Theme.DARK else Theme.LIGHT,
    fontFamily = if (s.font == ReaderFont.PUBLISHER) null else FontFamily(s.font.css),
    fontSize = s.fontSizePx / 16.0,
    lineHeight = s.lineHeight.toDouble(),
    paragraphSpacing = s.paragraphSpacing.toDouble(),
    // 6 % is the Foliate default margin, which is Readium's 1.0.
    pageMargins = (s.marginPercent / 6.0).coerceIn(0.0, 4.0),
    textAlign = if (s.justify) TextAlign.JUSTIFY else TextAlign.START,
    hyphens = s.hyphenate,
    scroll = s.flow == PageFlow.SCROLLED,
    columnCount = if (columns > 1) ColumnCount.TWO else ColumnCount.ONE,
    publisherStyles = false,
)

@OptIn(ExperimentalReadiumApi::class)
fun pdfPreferences(s: ReaderSettings): PdfiumPreferences {
    val scrolled = s.flow == PageFlow.SCROLLED
    return PdfiumPreferences(
        fit = if (scrolled) Fit.WIDTH else Fit.CONTAIN,
        scroll = scrolled,
        scrollAxis = if (scrolled) Axis.VERTICAL else Axis.HORIZONTAL,
    )
}

/**
 * Readium's PDF adapter never tells the viewer how to fit a page, so it always fills the width and cuts off the bottom of a
 * page on a landscape screen. When turning pages, show the whole page, one per screen; when scrolling, fill the width.
 */
@OptIn(ExperimentalReadiumApi::class)
private fun fitPages(scrolled: () -> Boolean) = object : PdfiumEngineProvider.Listener {
    override fun onConfigurePdfView(configurator: PDFView.Configurator) {
        val scroll = scrolled()
        configurator.pageFitPolicy(if (scroll) FitPolicy.WIDTH else FitPolicy.BOTH)
            .autoSpacing(!scroll)
            .pageSnap(!scroll)
            .pageFling(!scroll)
    }
}

/** Paints black-on-white PDF pages as the theme's text colour on its page colour. */
private fun tintFilter(c: ThemeColors): ColorMatrixColorFilter {
    fun ch(argb: Long, shift: Int) = ((argb ushr shift) and 0xFF).toFloat()
    val m = FloatArray(20)
    for ((row, shift) in listOf(0 to 16, 1 to 8, 2 to 0)) {
        val fg = ch(c.fg, shift)
        val bg = ch(c.bg, shift)
        val k = (bg - fg) / 255f
        m[row * 5 + 0] = k * 0.299f
        m[row * 5 + 1] = k * 0.587f
        m[row * 5 + 2] = k * 0.114f
        m[row * 5 + 4] = fg
    }
    m[18] = 1f
    return ColorMatrixColorFilter(ColorMatrix(m))
}

/**
 * Hosts a Readium navigator (EPUB or PDF) inside Compose. The navigator is a Fragment, so it is added to the activity's
 * fragment manager, and removed again when the reader closes.
 */
@OptIn(ExperimentalReadiumApi::class)
@Composable
fun ReadiumNavigatorHost(
    controller: ReadiumController,
    initial: Locator?,
    settings: ReaderSettings,
    colors: ThemeColors,
    columns: Int,
    events: ReadiumEvents,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    val scope = rememberCoroutineScope()
    val book = controller.book
    val latestEvents by rememberUpdatedState(events)
    val latestScrolled by rememberUpdatedState(settings.flow == PageFlow.SCROLLED)
    val guide = remember(settings, colors) { guideCss(settings, colors) }
    val latestGuide by rememberUpdatedState(guide)
    var container by remember { mutableStateOf<FragmentContainerView?>(null) }
    var navigator by remember { mutableStateOf<VisualNavigator?>(null) }
    var turner by remember { mutableStateOf<PageTurner?>(null) }
    val landscapeColumns = columns
    // Settings the navigator starts with; later changes arrive through the effects below.
    val startEpub = remember(book) { epubPreferences(settings, colors, landscapeColumns) }
    val startPdf = remember(book) { pdfPreferences(settings) }

    // The same room above and below the page as Foliate leaves, so the header and footer never sit on the text.
    val strip = with(LocalDensity.current) { PAGE_MARGIN.toPx() }

    // Readium reports taps on an EPUB page only (which keeps taps on links working), so the strips above and below it are
    // watched here. A PDF page does not report taps in the margin around it either, so for PDF the whole area is watched.
    // Nothing is consumed: paging by swipe and zooming still reach the page.
    val tapWatcher = Modifier.pointerInput(book) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            val up = waitForUpOrCancellation(PointerEventPass.Initial)
            if (up != null && (up.position - down.position).getDistance() < viewConfiguration.touchSlop && up.uptimeMillis - down.uptimeMillis < 400) {
                val inStrip = up.position.y < strip || up.position.y > size.height - strip
                if (book.isPdf || inStrip) latestEvents.onTap(up.position.x / size.width, up.position.y / size.height)
            }
        }
    }
    Box(modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color(colors.bg)).then(tapWatcher)) {
        AndroidView(
            modifier = Modifier.fillMaxSize().padding(vertical = PAGE_MARGIN),
            factory = { ctx ->
                val host = FragmentContainerView(ctx).apply { id = View.generateViewId() }.also { container = it }
                if (book.isPdf) host else {
                    // Before Readium makes its WebViews: lets the page curl draw any page of a chapter, not only the visible one.
                    WebView.enableSlowWholeDocumentDraw()
                    PageTurner(ctx, host, scope) { latestEvents.onLocator(it) }.also { turner = it }.overlay
                }
            },
        )
    }

    DisposableEffect(container, book) {
        val host = container
        val fm = activity?.supportFragmentManager
        if (host == null || fm == null) return@DisposableEffect onDispose { }
        var added: Fragment? = null
        val attach = {
            fm.findFragmentByTag(TAG)?.let { stale -> fm.beginTransaction().remove(stale).commitNowAllowingStateLoss() }
            val loader = activity.classLoader
            val fragment: Fragment = if (book.isPdf) {
                val factory = PdfNavigatorFactory(book.publication, PdfiumEngineProvider(listener = fitPages { latestScrolled }))
                factory.createFragmentFactory(initial, startPdf, object : PdfNavigatorFragment.Listener {})
                    .instantiate(loader, PdfNavigatorFragment::class.java.name)
            } else {
                val callback = object : ActionMode.Callback {
                    override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
                        menu.clear()
                        turner?.selecting = true
                        ReadiumSelectionActions.forEachIndexed { i, a -> menu.add(Menu.NONE, a.id, i, ctx(host).getString(a.label)) }
                        return true
                    }
                    override fun onPrepareActionMode(mode: ActionMode, menu: Menu) = true
                    override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean {
                        val action = ReadiumSelectionActions.firstOrNull { it.id == item.itemId } ?: return false
                        val nav = controller.navigator as? SelectableNavigator
                        scope.launch {
                            nav?.currentSelection()?.let { sel -> sel.locator.text.highlight?.let { text -> latestEvents.onSelection(text, sel.locator, action) } }
                            nav?.clearSelection()
                        }
                        mode.finish()
                        return true
                    }
                    override fun onDestroyActionMode(mode: ActionMode) { turner?.selecting = false }
                }
                val config = EpubNavigatorFragment.Configuration(selectionActionModeCallback = callback, servedAssets = listOf("reader/fonts/.*")).also(::fonts)
                config.shouldApplyInsetsPadding = false // the reader already keeps clear of the cutout
                val factory = EpubNavigatorFactory(book.publication)
                factory.createFragmentFactory(
                    initialLocator = initial,
                    initialPreferences = startEpub,
                    listener = object : EpubNavigatorFragment.Listener {
                        override fun onExternalLinkActivated(url: AbsoluteUrl) { latestEvents.onExternalLink(url.toString()) }
                    },
                    paginationListener = object : EpubNavigatorFragment.PaginationListener {
                        override fun onPageLoaded() { // a chapter, or its neighbour, can now be drawn
                            host.applyGuide(latestGuide)
                            turner?.repicture()
                        }
                    },
                    configuration = config,
                ).instantiate(loader, EpubNavigatorFragment::class.java.name)
            }
            fm.beginTransaction().replace(host.id, fragment, TAG).commitNowAllowingStateLoss()
            added = fragment
            val nav = fragment as VisualNavigator
            controller.navigator = nav
            controller.scope = scope
            navigator = nav
            if (nav is EpubNavigatorFragment) {
                turner?.attach(nav, fragment.lifecycleScope)
                controller.turner = turner
            } else nav.currentLocator.onEach {
                latestEvents.onLocator(it)
                // The viewer jumps to a page's left edge and only centres it when it snaps, which shows on wide screens.
                if (book.isPdf && !latestScrolled) listOf(150L, 700L).forEach { wait -> host.postDelayed({ host.findPdfView()?.performPageSnap() }, wait) }
            }.launchIn(fragment.lifecycleScope)
            if (!book.isPdf) nav.addInputListener(object : InputListener {
                // Where the page was tapped; the reader decides what that zone does (it is configurable).
                override fun onTap(event: TapEvent): Boolean {
                    val w = host.width.toFloat().takeIf { it > 0 } ?: return false
                    val h = host.height.toFloat().takeIf { it > 0 } ?: return false
                    // Zones cover the whole page area, so the strip above the navigator counts too.
                    latestEvents.onTap(event.point.x / w, (event.point.y + strip) / (h + 2 * strip))
                    return true
                }
            })
        }
        host.doOnAttach { attach() }
        onDispose {
            turner?.detach()
            controller.turner = null
            controller.navigator = null
            navigator = null
            added?.let { f -> if (!fm.isStateSaved) fm.beginTransaction().remove(f).commitNowAllowingStateLoss() }
        }
    }

    // Settings changes reach the open navigator.
    val nav = navigator
    LaunchedEffect(nav, settings, colors, columns) {
        when (nav) {
            is EpubNavigatorFragment -> nav.submitPreferences(epubPreferences(settings, colors, columns))
            is PdfNavigatorFragment<*, *> -> @Suppress("UNCHECKED_CAST") (nav as PdfNavigatorFragment<*, PdfiumPreferences>).submitPreferences(pdfPreferences(settings))
        }
    }

    // The curl shows pictures of the pages, so it needs new ones when the page looks different.
    val configuration = LocalConfiguration.current
    LaunchedEffect(turner, settings.pageTurn, colors, configuration) {
        container?.setBackgroundColor(colors.bg.toInt())
        turner?.mode = settings.pageTurn
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(turner, lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> turner?.overlay?.onPause()
                Lifecycle.Event.ON_RESUME -> turner?.overlay?.onResume()
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }

    val spoken by controller.spoken.collectAsState()
    LaunchedEffect(nav, spoken, colors.selection) {
        val style = Decoration.Style.Highlight(tint = colors.selection.toInt())
        (nav as? DecorableNavigator)?.applyDecorations(listOfNotNull(spoken?.let { Decoration("spoken", it, style) }), "tts")
        turner?.repicture()
    }

    LaunchedEffect(container, turner, guide) {
        if (book.isPdf) return@LaunchedEffect
        container?.applyGuide(guide)
        turner?.repicture()
    }

    // A PDF page is an image; this paints it in the theme's colours.
    LaunchedEffect(container, book.isPdf, settings.pdfTint, colors) {
        val v = container ?: return@LaunchedEffect
        if (book.isPdf && settings.pdfTint) v.setLayerType(View.LAYER_TYPE_HARDWARE, Paint().apply { colorFilter = tintFilter(colors) })
        else v.setLayerType(View.LAYER_TYPE_NONE, null)
    }
}

private fun ctx(v: View): Context = v.context

private val PAGE_MARGIN = 44.dp

private fun View.findPdfView(): PDFView? = when (this) {
    is PDFView -> this
    is ViewGroup -> (0 until childCount).firstNotNullOfOrNull { getChildAt(it).findPdfView() }
    else -> null
}

/** Number of text columns the page may use, from the app's own device-based layout rules. */
@Composable
fun readiumColumns(readerColumns: Int, portraitColumns: Int): Int {
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    return if (landscape) readerColumns else portraitColumns
}
