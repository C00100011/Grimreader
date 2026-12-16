package com.vdelaar.mylibby.ui.recap

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.vdelaar.mylibby.R
import com.vdelaar.mylibby.core.model.Book
import com.vdelaar.mylibby.data.ReaderType
import com.vdelaar.mylibby.data.RecapBook
import com.vdelaar.mylibby.data.YearRecap
import com.vdelaar.mylibby.data.formatShortDuration
import com.vdelaar.mylibby.di.AppContainer
import com.vdelaar.mylibby.ui.appViewModel
import com.vdelaar.mylibby.ui.components.BookCover
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.time.DayOfWeek
import java.time.Month
import java.time.format.TextStyle
import java.util.Locale

class YearRecapViewModel(private val c: AppContainer, private val year: Int) : ViewModel() {
    private val _recap = MutableStateFlow<YearRecap?>(null)
    val recap: StateFlow<YearRecap?> = _recap.asStateFlow()

    init {
        viewModelScope.launch {
            // Opening the recap in its season is what stops the weekly reminder (a look from the secret menu out of season does not use it up).
            if (com.vdelaar.mylibby.data.RecapSeason.yearFor(java.time.LocalDate.now()) == year) {
                c.settings.updateApp { if (it.recapOpenedYear < year) it.copy(recapOpenedYear = year) else it }
                com.vdelaar.mylibby.notifications.Notifications.cancelRecapNudge(c.appContext)
            }
            _recap.value = c.stats.yearRecap(year)
        }
    }
}

/** One page of the story: what it shows and the two colours it is painted with. */
private sealed interface Slide {
    val top: Color
    val bottom: Color

    data class Intro(override val top: Color = Color(0xFF1B0B3B), override val bottom: Color = Color(0xFF7B2FF7)) : Slide
    data class Time(override val top: Color = Color(0xFF0B3B2E), override val bottom: Color = Color(0xFF1DB954)) : Slide
    data class Days(override val top: Color = Color(0xFF3B1B0B), override val bottom: Color = Color(0xFFFF6B35)) : Slide
    data class Books(override val top: Color = Color(0xFF0B1F3B), override val bottom: Color = Color(0xFF2F80ED)) : Slide
    data class TopBook(override val top: Color = Color(0xFF3B0B2A), override val bottom: Color = Color(0xFFE91E8C)) : Slide
    data class TopList(override val top: Color = Color(0xFF2A2A0B), override val bottom: Color = Color(0xFFF2C94C)) : Slide
    data class Taste(override val top: Color = Color(0xFF0B3B3B), override val bottom: Color = Color(0xFF00C2B8)) : Slide
    data class Rhythm(override val top: Color = Color(0xFF1F0B3B), override val bottom: Color = Color(0xFF9B51E0)) : Slide
    data class Type(override val top: Color = Color(0xFF3B0B0B), override val bottom: Color = Color(0xFFEB5757)) : Slide
    data class Outro(override val top: Color = Color(0xFF111111), override val bottom: Color = Color(0xFF7B2FF7)) : Slide
}

private fun slidesFor(r: YearRecap): List<Slide> = buildList {
    add(Slide.Intro())
    add(Slide.Time())
    add(Slide.Days())
    add(Slide.Books())
    if (r.topBooks.isNotEmpty()) add(Slide.TopBook())
    if (r.topBooks.size > 1) add(Slide.TopList())
    if (r.topGenres.isNotEmpty() || r.topAuthor != null) add(Slide.Taste())
    if (r.busiestMonth != null || r.favouriteWeekday != null) add(Slide.Rhythm())
    if (r.readerType != null) add(Slide.Type())
    add(Slide.Outro())
}

private const val SLIDE_MILLIS = 6500

/** The Spotify-style recap: a story of full-screen slides, tap right/left or swipe to move, hold to pause. */
@Composable
fun YearRecapScreen(year: Int, onClose: () -> Unit) {
    LightSystemBarIcons()
    val vm = appViewModel(key = "recap-$year") { YearRecapViewModel(it, year) }
    val recap by vm.recap.collectAsStateWithLifecycle()
    val r = recap
    if (r == null) {
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0xFF1B0B3B), Color(0xFF7B2FF7)))), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(color = Color.White)
        }
        return
    }
    if (r.isEmpty) EmptyRecap(r.year, onClose) else Story(r, onClose)
}

/** The story is always dark and colourful, so the status and navigation bar icons turn light while it is open. */
@Composable
private fun LightSystemBarIcons() {
    val view = androidx.compose.ui.platform.LocalView.current
    androidx.compose.runtime.DisposableEffect(view) {
        val window = (view.context as? android.app.Activity)?.window
        val controller = window?.let { androidx.core.view.WindowCompat.getInsetsController(it, view) }
        val wasStatus = controller?.isAppearanceLightStatusBars
        val wasNav = controller?.isAppearanceLightNavigationBars
        controller?.isAppearanceLightStatusBars = false
        controller?.isAppearanceLightNavigationBars = false
        onDispose {
            if (wasStatus != null) controller.isAppearanceLightStatusBars = wasStatus
            if (wasNav != null) controller.isAppearanceLightNavigationBars = wasNav
        }
    }
}

@Composable
private fun EmptyRecap(year: Int, onClose: () -> Unit) {
    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0xFF1B0B3B), Color(0xFF7B2FF7)))), contentAlignment = Alignment.Center) {
        Column(Modifier.padding(32.dp).widthIn(max = 420.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("🎁", fontSize = 64.sp)
            Text(stringResource(R.string.recap_empty_title, year), color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
            Text(stringResource(R.string.recap_empty_body), color = Color.White.copy(alpha = .8f), fontSize = 16.sp, textAlign = TextAlign.Center)
        }
        CloseButton(onClose, Modifier.align(Alignment.TopEnd).statusBarsPadding().padding(8.dp))
    }
}

@Composable
private fun CloseButton(onClose: () -> Unit, modifier: Modifier = Modifier) {
    IconButton(onClick = onClose, modifier = modifier) { Icon(Icons.Rounded.Close, stringResource(R.string.recap_close), tint = Color.White) }
}

@Composable
private fun Story(r: YearRecap, onClose: () -> Unit) {
    val slides = remember(r) { slidesFor(r) }
    val pager = rememberPagerState { slides.size }
    val scope = rememberCoroutineScope()
    var held by remember { mutableStateOf(false) }
    val progress = remember { Animatable(0f) }
    val page = pager.currentPage

    // The current page fills its bar; when it is full the story moves on (or closes after the last page).
    LaunchedEffect(page, held) {
        if (held) { progress.stop(); return@LaunchedEffect }
        if (pager.isScrollInProgress) return@LaunchedEffect
        val remaining = ((1f - progress.value) * SLIDE_MILLIS).toInt()
        progress.animateTo(1f, tween(remaining.coerceAtLeast(1), easing = LinearEasing))
        if (page < slides.lastIndex) pager.animateScrollToPage(page + 1)
    }
    LaunchedEffect(page) { progress.snapTo(0f) }

    val top by animateColorAsState(slides[page].top, tween(500), label = "top")
    val bottom by animateColorAsState(slides[page].bottom, tween(500), label = "bottom")

    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(top, bottom)))) {
        BoxWithConstraints(
            Modifier.fillMaxSize().pointerInput(page, slides.size) {
                // The whole window takes taps, also beside the column on a tablet: left of 30% of the column is back, the rest forward.
                val column = minOf(size.width.toFloat(), 520.dp.toPx())
                val backEdge = (size.width - column) / 2f + column * 0.3f
                detectTapGestures(
                    onPress = { held = true; tryAwaitRelease(); held = false },
                    onTap = { o ->
                        scope.launch {
                            if (o.x < backEdge) { if (page > 0) pager.animateScrollToPage(page - 1) else progress.snapTo(0f) }
                            else if (page < slides.lastIndex) pager.animateScrollToPage(page + 1)
                        }
                    },
                )
            },
            contentAlignment = Alignment.TopCenter,
        ) {
            // The story is a phone-sized column: on a tablet or an unfolded foldable it stays that width, in the middle.
            val columnWidth = maxWidth.coerceAtMost(520.dp)
            // Short windows (a phone on its side, a folded cover screen) get smaller type and art.
            val scale = (maxHeight / 720.dp).coerceIn(0.4f, 1f)
            val compact = maxHeight < 480.dp
            Box(Modifier.storyWidth(columnWidth).fillMaxHeight()) {
                HorizontalPager(
                    pager,
                    Modifier.fillMaxSize(),
                ) { i ->
                    val current = i == page
                    Column(
                        Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(top = 84.dp, start = 24.dp, end = 24.dp, bottom = 16.dp).verticalScroll(rememberScrollState()),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        SlideContent(slides[i], r, current, scale, compact)
                    }
                }
                // Progress bars and the close button sit on top of the slides.
                Column(Modifier.statusBarsPadding().padding(horizontal = 12.dp, vertical = 8.dp)) {
                    Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        slides.indices.forEach { i ->
                            val fill = when { i < page -> 1f; i == page -> progress.value; else -> 0f }
                            Box(Modifier.weight(1f).height(3.dp).clip(CircleShape).background(Color.White.copy(alpha = .3f))) {
                                Box(Modifier.fillMaxHeight().fillMaxWidth(fill).background(Color.White))
                            }
                        }
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("Grimreader ${r.year}", color = Color.White.copy(alpha = .85f), fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 4.dp).weight(1f))
                        CloseButton(onClose)
                    }
                }
            }
        }
    }
}

private fun Modifier.storyWidth(w: androidx.compose.ui.unit.Dp) = this.widthIn(max = w).fillMaxWidth()

@Composable
private fun SlideContent(slide: Slide, r: YearRecap, current: Boolean, scale: Float, compact: Boolean) {
    when (slide) {
        is Slide.Intro -> {
            Kicker(stringResource(R.string.recap_intro_kicker))
            Spacer(Modifier.height(16.dp))
            Text("🎁", fontSize = (72 * scale).sp)
            Spacer(Modifier.height(16.dp))
            Headline(stringResource(R.string.recap_intro_title, r.year), scale)
            Spacer(Modifier.height(12.dp))
            Body(stringResource(R.string.recap_intro_sub))
            Spacer(Modifier.height(32.dp))
            Body(stringResource(R.string.recap_tap_hint), alpha = .6f)
        }
        is Slide.Time -> {
            Kicker(stringResource(R.string.recap_time_title))
            val hours = r.totalSeconds >= 3600
            val value = if (hours) (r.totalSeconds / 3600) else r.minutes
            CountUp(value, current, scale)
            Headline(
                if (hours) pluralStringResource(R.plurals.recap_hours_caption, value.toInt().coerceAtLeast(1)) else pluralStringResource(R.plurals.recap_minutes_caption, value.toInt().coerceAtLeast(1)),
                scale * .55f,
            )
            Spacer(Modifier.height(20.dp))
            Body(pluralStringResource(R.plurals.recap_time_sub, r.sessions, r.sessions, formatShortDuration(r.longestSessionSeconds)))
        }
        is Slide.Days -> {
            Kicker(stringResource(R.string.recap_days_title))
            CountUp(r.daysRead.toLong(), current, scale)
            Headline(pluralStringResource(R.plurals.recap_days_caption, r.daysRead), scale * .55f)
            Spacer(Modifier.height(20.dp))
            Body(pluralStringResource(R.plurals.recap_streak_sub, r.longestStreak, r.longestStreak))
        }
        is Slide.Books -> {
            Kicker(stringResource(R.string.recap_books_title))
            CountUp(r.booksFinished.toLong(), current, scale)
            Headline(pluralStringResource(R.plurals.recap_books_caption, r.booksFinished), scale * .55f)
            Spacer(Modifier.height(20.dp))
            Body(pluralStringResource(R.plurals.recap_books_sub, r.booksTouched, r.booksTouched))
        }
        is Slide.TopBook -> {
            val b = r.topBooks.first()
            Kicker(stringResource(R.string.recap_top_book_title))
            Spacer(Modifier.height(16.dp))
            BookCover(b.info.toBook(), Modifier.height((if (compact) 150 else 260).dp.times(if (compact) 1f else scale)), thumbnail = false, elevation = 16.dp)
            Spacer(Modifier.height(if (compact) 10.dp else 20.dp))
            Headline(b.info.title, scale * .5f, maxLines = 3, serif = true)
            if (b.info.authors.isNotEmpty()) Body(b.info.authors.joinToString(", "), alpha = .8f)
            Spacer(Modifier.height(8.dp))
            Body(stringResource(R.string.recap_top_book_sub, formatShortDuration(b.seconds)))
        }
        is Slide.TopList -> {
            Kicker(stringResource(R.string.recap_top_list_title))
            Spacer(Modifier.height(if (compact) 8.dp else 16.dp))
            Column(verticalArrangement = Arrangement.spacedBy((12 * scale).dp)) {
                r.topBooks.take(if (compact) 3 else 5).forEachIndexed { i, b -> TopRow(i + 1, b, current, scale) }
            }
        }
        is Slide.Taste -> {
            Kicker(stringResource(R.string.recap_taste_title))
            Spacer(Modifier.height(20.dp))
            r.topGenres.firstOrNull()?.let { (genre, _) ->
                Label(stringResource(R.string.recap_genre_label))
                Headline(genre, scale * .8f, maxLines = 2)
                if (r.topGenres.size > 1) Body(r.topGenres.drop(1).joinToString(" · ") { it.first }, alpha = .75f)
                Spacer(Modifier.height(28.dp))
            }
            r.topAuthor?.let { (author, seconds) ->
                Label(stringResource(R.string.recap_author_label))
                Headline(author, scale * .65f, maxLines = 2)
                Body(formatShortDuration(seconds), alpha = .75f)
            }
        }
        is Slide.Rhythm -> {
            Kicker(stringResource(R.string.recap_rhythm_title))
            Spacer(Modifier.height(20.dp))
            MonthBars(r, current, scale)
            Spacer(Modifier.height(20.dp))
            r.busiestMonth?.let {
                Body(stringResource(R.string.recap_busiest_month, Month.of(it).getDisplayName(TextStyle.FULL_STANDALONE, locale()).replaceFirstChar { c -> c.uppercase() }))
            }
            r.favouriteWeekday?.let { Body(stringResource(R.string.recap_favourite_day, weekdayName(it))) }
        }
        is Slide.Type -> {
            val t = r.readerType!!
            Kicker(stringResource(R.string.recap_type_title))
            Spacer(Modifier.height(12.dp))
            Text(typeEmoji(t), fontSize = (80 * scale).sp)
            Spacer(Modifier.height(12.dp))
            Headline(stringResource(typeName(t)), scale * .8f, maxLines = 2)
            Spacer(Modifier.height(12.dp))
            Body(if (t == ReaderType.CONSISTENT) stringResource(typeDesc(t), r.daysRead) else stringResource(typeDesc(t)))
        }
        is Slide.Outro -> {
            Text("♥", fontSize = (72 * scale).sp, color = Color.White)
            Spacer(Modifier.height(12.dp))
            Headline(stringResource(R.string.recap_outro_title), scale)
            Spacer(Modifier.height(12.dp))
            Body(stringResource(R.string.recap_outro_body, r.year + 1))
            Spacer(Modifier.height(20.dp))
            Body(stringResource(R.string.credits), alpha = .6f)
        }
    }
}

@Composable
private fun locale(): Locale = LocalConfiguration.current.locales[0]

@Composable
private fun weekdayName(d: DayOfWeek): String = d.getDisplayName(TextStyle.FULL_STANDALONE, locale())

private fun typeEmoji(t: ReaderType) = when (t) {
    ReaderType.CONSISTENT -> "📅"
    ReaderType.MARATHONER -> "🏃"
    ReaderType.EARLY_BIRD -> "🐦"
    ReaderType.DAYTIME -> "☀️"
    ReaderType.EVENING -> "🛋️"
    ReaderType.NIGHT_OWL -> "🦉"
}

private fun typeName(t: ReaderType) = when (t) {
    ReaderType.CONSISTENT -> R.string.recap_type_consistent
    ReaderType.MARATHONER -> R.string.recap_type_marathoner
    ReaderType.EARLY_BIRD -> R.string.recap_type_early_bird
    ReaderType.DAYTIME -> R.string.recap_type_daytime
    ReaderType.EVENING -> R.string.recap_type_evening
    ReaderType.NIGHT_OWL -> R.string.recap_type_night_owl
}

private fun typeDesc(t: ReaderType) = when (t) {
    ReaderType.CONSISTENT -> R.string.recap_type_consistent_d
    ReaderType.MARATHONER -> R.string.recap_type_marathoner_d
    ReaderType.EARLY_BIRD -> R.string.recap_type_early_bird_d
    ReaderType.DAYTIME -> R.string.recap_type_daytime_d
    ReaderType.EVENING -> R.string.recap_type_evening_d
    ReaderType.NIGHT_OWL -> R.string.recap_type_night_owl_d
}

@Composable
private fun Kicker(text: String) =
    Text(text.uppercase(), color = Color.White.copy(alpha = .85f), fontSize = 14.sp, fontWeight = FontWeight.Bold, letterSpacing = 2.sp, textAlign = TextAlign.Center)

@Composable
private fun Label(text: String) =
    Text(text, color = Color.White.copy(alpha = .7f), fontSize = 13.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)

@Composable
private fun Headline(text: String, scale: Float, maxLines: Int = 3, serif: Boolean = false) =
    Text(
        text, color = Color.White, fontSize = (40 * scale).coerceAtLeast(18f).sp, lineHeight = (44 * scale).coerceAtLeast(22f).sp,
        fontWeight = FontWeight.ExtraBold, textAlign = TextAlign.Center, maxLines = maxLines, overflow = TextOverflow.Ellipsis,
        fontFamily = if (serif) FontFamily.Serif else FontFamily.Default,
    )

@Composable
private fun Body(text: String, alpha: Float = .95f) =
    Text(text, color = Color.White.copy(alpha = alpha), fontSize = 17.sp, lineHeight = 24.sp, textAlign = TextAlign.Center)

/** A big number that counts up from zero when its page comes into view. */
@Composable
private fun CountUp(target: Long, current: Boolean, scale: Float) {
    val shown = remember { Animatable(0f) }
    LaunchedEffect(current, target) {
        if (current) { shown.snapTo(0f); shown.animateTo(target.toFloat(), tween(1400, easing = FastOutSlowInEasing)) }
        else shown.snapTo(target.toFloat())
    }
    Text(
        "%d".format(shown.value.toLong()), color = Color.White, fontSize = (120 * scale).sp, lineHeight = (124 * scale).sp,
        fontWeight = FontWeight.Black, textAlign = TextAlign.Center, maxLines = 1,
    )
}

@Composable
private fun TopRow(rank: Int, b: RecapBook, current: Boolean, scale: Float) {
    val appear = remember { Animatable(0f) }
    LaunchedEffect(current) { if (current) { appear.snapTo(0f); appear.animateTo(1f, tween(350 + rank * 120)) } else appear.snapTo(1f) }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text("$rank", color = Color.White.copy(alpha = .6f * appear.value + .4f), fontSize = (32 * scale).sp, fontWeight = FontWeight.Black, modifier = Modifier.width((32 * scale).dp), textAlign = TextAlign.Center, maxLines = 1)
        BookCover(b.info.toBook(), Modifier.height((58 * scale).dp), elevation = 4.dp)
        Column(Modifier.weight(1f)) {
            Text(b.info.title, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(
                listOfNotNull(b.info.authors.firstOrNull(), formatShortDuration(b.seconds)).joinToString(" · "),
                color = Color.White.copy(alpha = .75f), fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** Twelve bars, one per month; they grow when the page comes into view and the busiest month is the brightest. */
@Composable
private fun MonthBars(r: YearRecap, current: Boolean, scale: Float) {
    val grow = remember { Animatable(0f) }
    LaunchedEffect(current) { if (current) { grow.snapTo(0f); grow.animateTo(1f, tween(900, easing = FastOutSlowInEasing)) } else grow.snapTo(1f) }
    val max = (r.monthSeconds.maxOrNull() ?: 0L).coerceAtLeast(1L)
    val height = (150 * scale).dp
    Row(Modifier.fillMaxWidth().height(height + 22.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.Bottom) {
        r.monthSeconds.forEachIndexed { i, s ->
            val busiest = r.busiestMonth == i + 1
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Box(
                    Modifier.fillMaxWidth().height((height * (s.toFloat() / max) * grow.value).coerceAtLeast(3.dp))
                        .clip(RoundedCornerShape(topStart = 4.dp, topEnd = 4.dp))
                        .background(Color.White.copy(alpha = if (busiest) 1f else .45f)),
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    Month.of(i + 1).getDisplayName(TextStyle.NARROW_STANDALONE, locale()).uppercase(),
                    color = Color.White.copy(alpha = if (busiest) 1f else .7f), fontSize = 11.sp, fontWeight = if (busiest) FontWeight.Bold else FontWeight.Normal,
                )
            }
        }
    }
}

private fun com.vdelaar.mylibby.data.RecapBookInfo.toBook() = Book(
    id = id, title = title, authors = authors, categories = categories, coverVersion = coverVersion, localCover = localCover,
)
