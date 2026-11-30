package com.rearman.orgpalm

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ToggleButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.rearman.orgpalm.org.OrgFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters
import kotlin.math.roundToInt

// The four zoom levels, from the closest to the widest.
enum class Level(val label: String) {
	AGENDA("Agenda"),
	DAY("Day"),
	WEEK("Week"),
	MONTH("Month"),
}

// Weeks start on Sunday, as calendar-week-start-day 0 (Emacs's default, which init.el keeps) starts them.
private val WEEK_START = DayOfWeek.SUNDAY

private fun weekOf(d: LocalDate): LocalDate = d.with(TemporalAdjusters.previousOrSame(WEEK_START))

// The pinch that steps a level: a scale below PINCH_IN (fingers together) steps toward Month, one above
// PINCH_OUT (fingers apart) toward Agenda, once per gesture.
private const val PINCH_IN = 0.75f
private const val PINCH_OUT = 1.33f

// The width that a one-finger swipe must cross to step the date in Day, Week, & Month.
private val SWIPE = 64.dp

// The most height that the band of untimed rows atop the Day & Week grids takes.
private val BAND = 140.dp

// The height of a span's lane in the Week band & in a Month week, & of a Month cell's date & its padding.
private val SPAN_WEEK = 20.dp
private val SPAN_MONTH = 14.dp
private val MONTH_DATE = 18.dp
private val MONTH_PAD = 2.dp

// The height of one hour in the Day & Week grids, & the hour that a grid opens at.
private val HOUR = 48.dp
private const val FIRST_HOUR = 7

private val HOUR_LABELS = List(24) { "%02d:00".format(it) }

private val TITLE_DAY = DateTimeFormatter.ofPattern("EEEE, MMM d, yyyy")
private val TITLE_SHORT = DateTimeFormatter.ofPattern("MMM d")
private val TITLE_MONTH = DateTimeFormatter.ofPattern("MMMM yyyy")
private val DAY_SHORT = DateTimeFormatter.ofPattern("EEE d")

// The bar that steps the date, which the top bar holds: previous/next icon buttons around the title,
// & Today after them, shown only while today is out of view.
@Composable
fun DateBar(level: Level, focus: LocalDate, today: LocalDate, onFocus: (LocalDate) -> Unit) {
	Row(verticalAlignment = Alignment.CenterVertically) {
		IconButton(onClick = { onFocus(step(level, focus, -1)) }) {
			Icon(painterResource(R.drawable.ic_chevron_left), contentDescription = "Previous ${level.label.lowercase()}")
		}
		Text(
			title(level, focus),
			Modifier.weight(1f, fill = false),
			style = MaterialTheme.typography.titleMedium,
			maxLines = 1,
			overflow = TextOverflow.Ellipsis,
		)
		IconButton(onClick = { onFocus(step(level, focus, 1)) }) {
			Icon(painterResource(R.drawable.ic_chevron_right), contentDescription = "Next ${level.label.lowercase()}")
		}
		if (!shows(level, focus, today)) TextButton(onClick = { onFocus(today) }) { Text("Today") }
	}
}

// Whether the level at [focus] shows [today].
private fun shows(level: Level, focus: LocalDate, today: LocalDate): Boolean = when (level) {
	Level.AGENDA -> !today.isBefore(focus) && today.isBefore(focus.plusDays(Agenda.SPAN))
	Level.DAY -> today == focus
	Level.WEEK -> weekOf(today) == weekOf(focus)
	Level.MONTH -> today.withDayOfMonth(1) == focus.withDayOfMonth(1)
}

// Connected M3 Expressive button group for switching zoom levels alongside the pinch gesture.
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ZoomButtonGroup(level: Level, onLevel: (Level) -> Unit) {
	val levels = Level.entries
	Row(
		modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
		horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
	) {
		levels.forEachIndexed { index, item ->
			ToggleButton(
				checked = level == item,
				onCheckedChange = { checked -> if (checked) onLevel(item) },
				modifier = Modifier.weight(1f).semantics { role = Role.RadioButton },
				shapes = when (index) {
					0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
					levels.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
					else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
				},
				contentPadding = PaddingValues(horizontal = 4.dp, vertical = 8.dp),
			) {
				Text(item.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
			}
		}
	}
}

// The timeline: the zoom level button group & the level itself; the date in view ([focus]) is kept
// across a change of level.
@Composable
fun Timeline(
	files: List<OrgFile>,
	level: Level,
	onLevel: (Level) -> Unit,
	focus: LocalDate,
	onFocus: (LocalDate) -> Unit,
	today: LocalDate,
	onOpen: (AgendaRow) -> Unit,
	onShow: (AgendaRow) -> Unit,
) {
	val currentLevel by rememberUpdatedState(level)
	val currentFocus by rememberUpdatedState(focus)
	val currentOnLevel by rememberUpdatedState(onLevel)
	val currentOnFocus by rememberUpdatedState(onFocus)
	Column(Modifier.fillMaxSize()) {
		ZoomButtonGroup(level, onLevel)
		val levels = Level.entries
		Box(
			Modifier.weight(1f).fillMaxWidth().pinch(
				closer = {
					val lv = currentLevel
					if (lv.ordinal < levels.size - 1) currentOnLevel(levels[lv.ordinal + 1])
				},
				wider = {
					val lv = currentLevel
					if (lv.ordinal > 0) currentOnLevel(levels[lv.ordinal - 1])
				},
			).then(
				if (level == Level.AGENDA) Modifier
				else Modifier.swipe(
					back = { currentOnFocus(step(currentLevel, currentFocus, -1)) },
					ahead = { currentOnFocus(step(currentLevel, currentFocus, 1)) },
				),
			),
		) {
			AnimatedContent(
				targetState = level,
				transitionSpec = { fadeIn() togetherWith fadeOut() },
				label = "zoomLevel",
			) { targetLevel ->
				when (targetLevel) {
					Level.AGENDA -> {
						val agenda by produceState(initialValue = Agenda(emptyList(), emptyList()), files, focus, today) {
							value = withContext(Dispatchers.Default) { Agenda.of(files, focus, today) }
						}
						AgendaList(agenda, onOpen, onShow)
					}
					Level.DAY -> {
						val days by produceState(initialValue = listOf(AgendaDay(focus, emptyList())), files, focus, today) {
							value = withContext(Dispatchers.Default) { Agenda.days(files, focus, focus, today).withoutTodos() }
						}
						CalendarGrid(days, today, showDayNames = false, onOpen, onShow)
					}
					Level.WEEK -> {
						val start = weekOf(focus)
						val days by produceState(initialValue = emptyDays(start, start.plusDays(6)), files, start, today) {
							value = withContext(Dispatchers.Default) { Agenda.days(files, start, start.plusDays(6), today).withoutTodos() }
						}
						CalendarGrid(days, today, showDayNames = true, onOpen, onShow)
					}
					Level.MONTH -> {
						val first = focus.withDayOfMonth(1)
						val start = weekOf(first)
						val end = weekOf(first.plusMonths(1).minusDays(1)).plusDays(6)
						val days by produceState(initialValue = emptyDays(start, end), files, start, end, today) {
							value = withContext(Dispatchers.Default) { Agenda.days(files, start, end, today).withoutTodos() }
						}
						MonthGrid(days, first.month.value, today) { onFocus(it); onLevel(Level.DAY) }
					}
				}
			}
		}
	}
}

private fun emptyDays(from: LocalDate, to: LocalDate): List<AgendaDay> {
	val out = ArrayList<AgendaDay>()
	var d = from
	while (!d.isAfter(to)) {
		out.add(AgendaDay(d, emptyList()))
		d = d.plusDays(1)
	}
	return out
}

// The days w/o their todo items (any entry w/ a TODO keyword, open or done), which the Agenda & the
// saved filters alone show.
private fun List<AgendaDay>.withoutTodos(): List<AgendaDay> = map { day -> day.copy(rows = day.rows.filter { it.entry.state == null }) }

private fun step(level: Level, d: LocalDate, sign: Long): LocalDate = when (level) {
	Level.AGENDA -> d.plusDays(Agenda.SPAN * sign)
	Level.DAY -> d.plusDays(sign)
	Level.WEEK -> d.plusWeeks(sign)
	Level.MONTH -> d.plusMonths(sign)
}

private fun title(level: Level, d: LocalDate): String = when (level) {
	Level.AGENDA -> "${TITLE_SHORT.format(d)} to ${TITLE_SHORT.format(d.plusDays(Agenda.SPAN - 1))}"
	Level.DAY -> TITLE_DAY.format(d)
	Level.WEEK -> weekOf(d).let { "${TITLE_SHORT.format(it)} to ${TITLE_SHORT.format(it.plusDays(6))}, ${it.plusDays(6).year}" }
	Level.MONTH -> TITLE_MONTH.format(d)
}

// Two fingers that close past PINCH_IN call [closer], or open past PINCH_OUT call [wider]. Keyed on
// Unit so a level change never restarts pointerInput mid-gesture.
private fun Modifier.pinch(closer: () -> Unit, wider: () -> Unit): Modifier = pointerInput(Unit) {
	awaitEachGesture {
		var scale = 1f
		var fired = false
		do {
			val event = awaitPointerEvent(PointerEventPass.Initial)
			if (event.changes.count { it.pressed } >= 2) {
				scale *= event.calculateZoom()
				event.changes.forEach { it.consume() }
				if (!fired && scale < PINCH_IN) {
					fired = true
					closer()
				} else if (!fired && scale > PINCH_OUT) {
					fired = true
					wider()
				}
			}
		} while (event.changes.any { it.pressed })
	}
}

// One finger that ends a horizontal drag more than SWIPE to the right calls [back], or to the left
// calls [ahead]. Keyed on Unit so focus updates never cancel an ongoing gesture.
private fun Modifier.swipe(back: () -> Unit, ahead: () -> Unit): Modifier = pointerInput(Unit) {
	var dx = 0f
	detectHorizontalDragGestures(
		onDragStart = { dx = 0f },
		onDragEnd = {
			if (dx > SWIPE.toPx()) back() else if (dx < -SWIPE.toPx()) ahead()
		},
	) { change, amount ->
		change.consume()
		dx += amount
	}
}

// The Day & Week grids: a band of untimed rows atop each day, w/o the early warnings of coming
// deadlines, then one hour grid for all the days. Day's band holds rows as the Agenda's; Week's, the
// spans across their days & a list per day.
@Composable
private fun CalendarGrid(days: List<AgendaDay>, today: LocalDate, showDayNames: Boolean, onOpen: (AgendaRow) -> Unit, onShow: (AgendaRow) -> Unit) {
	val gutter = 44.dp
	val line = MaterialTheme.colorScheme.outlineVariant
	val todayBg = MaterialTheme.colorScheme.surfaceContainerHigh
	val todayIdx = remember(showDayNames, days, today) {
		if (showDayNames) days.indexOfFirst { it.date == today } else -1
	}
	Column(Modifier.fillMaxSize()) {
		if (showDayNames) {
			Row(Modifier.fillMaxWidth().padding(start = gutter)) {
				for (day in days) {
					Box(Modifier.weight(1f)) {
						TodayLabel(DAY_SHORT.format(day.date), day.date == today, MaterialTheme.colorScheme.onSurface)
					}
				}
			}
		}
		if (showDayNames) {
			WeekBand(days, today, gutter, onOpen, onShow)
		} else {
			val untimedRows = remember(days) { days.firstOrNull()?.rows?.filter { untimed(it) }.orEmpty() }
			Column(Modifier.fillMaxWidth().heightIn(max = BAND).verticalScroll(rememberCenteredScrollState())) {
				for (row in untimedRows) AgendaLine(row, onOpen, onShow)
			}
		}
		HorizontalDivider()
		val start = with(LocalDensity.current) { (HOUR * FIRST_HOUR).roundToPx() }
		Row(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberCenteredScrollState(start))) {
			Column(Modifier.width(gutter)) {
				for (label in HOUR_LABELS) {
					Text(
						label,
						Modifier.height(HOUR).padding(start = 4.dp),
						style = MaterialTheme.typography.labelSmall,
						color = MaterialTheme.colorScheme.onSurfaceVariant,
					)
				}
			}
			Row(
				Modifier.weight(1f).height(HOUR * 24).drawBehind {
					val n = days.size
					if (n > 0) {
						val colW = size.width / n
						if (todayIdx >= 0) {
							drawRect(todayBg, Offset(colW * todayIdx, 0f), Size(colW, size.height))
						}
						val hourPx = HOUR.toPx()
						for (h in 0 until 24) {
							val y = hourPx * h
							drawLine(line, Offset(0f, y), Offset(size.width, y))
						}
						for (i in 0 until n) {
							val x = colW * i
							drawLine(line, Offset(x, 0f), Offset(x, size.height))
						}
					}
				},
			) {
				for (day in days) {
					DayTimedColumn(day, onOpen, onShow, Modifier.weight(1f).fillMaxHeight())
				}
			}
		}
	}
}

@Composable
private fun DayTimedColumn(
	day: AgendaDay,
	onOpen: (AgendaRow) -> Unit,
	onShow: (AgendaRow) -> Unit,
	modifier: Modifier = Modifier,
) {
	val timed = remember(day) { day.rows.filter { it.time != null } }
	val lanes = remember(timed) { CalendarLayout.timedLanes(timed) }
	val count = remember(lanes) { (lanes.maxOrNull() ?: 0) + 1 }
	val starts = remember(timed) { IntArray(timed.size) { timed[it].time!!.toSecondOfDay() / 60 } }
	val ends = remember(timed) { IntArray(timed.size) { CalendarLayout.minutesEnd(timed[it]) } }
	val blockShape = MaterialTheme.shapes.extraSmall
	Layout(
		modifier = modifier,
		content = {
			for (row in timed) {
				val label = remember(row) {
					if (row.leaders.isEmpty()) row.title else (row.leaders + row.title).joinToString(" ")
				}
				Box(
					Modifier
						.padding(1.dp)
						.clip(blockShape)
						.combinedClickable(
							onClickLabel = "Edit entry",
							onLongClickLabel = "Show in outline",
							onLongClick = { onShow(row) },
						) { onOpen(row) }
						.background(MaterialTheme.colorScheme.primaryContainer)
						.padding(horizontal = 4.dp, vertical = 2.dp),
				) {
					Text(
						label,
						style = MaterialTheme.typography.labelSmall,
						color = MaterialTheme.colorScheme.onPrimaryContainer,
						overflow = TextOverflow.Ellipsis,
					)
				}
			}
		},
	) { measurables, constraints ->
		val width = constraints.maxWidth
		val height = constraints.maxHeight
		val hourPx = HOUR.toPx()
		val placeables = Array(measurables.size) { i ->
			val top = (hourPx * starts[i] / 60f).roundToInt()
			val bottom = (hourPx * ends[i] / 60f).roundToInt()
			val h = (bottom - top).coerceAtLeast(0)
			val x = width * lanes[i] / count
			val nextX = width * (lanes[i] + 1) / count
			val w = (nextX - x).coerceAtLeast(0)
			measurables[i].measure(Constraints.fixed(w, h))
		}
		layout(width, height) {
			for (i in placeables.indices) {
				val x = width * lanes[i] / count
				val y = (hourPx * starts[i] / 60f).roundToInt()
				placeables[i].placeRelative(x, y)
			}
		}
	}
}

// Whether a row goes in the band: w/o a time, & not a coming deadline's early warning.
private fun untimed(row: AgendaRow): Boolean = row.time == null && !row.early

// The Week band, no taller than BAND: the spans atop, each a bar over its days, then a list per day of
// its other untimed rows, each scrolled on its own. Limit: the spans' lanes do not scroll, so many
// spans at once crowd out the lists.
@Composable
private fun WeekBand(days: List<AgendaDay>, today: LocalDate, gutter: Dp, onOpen: (AgendaRow) -> Unit, onShow: (AgendaRow) -> Unit) {
	val bars = remember(days) { CalendarLayout.spans(days) }
	val lanes = remember(bars) { CalendarLayout.spanLanes(bars) }
	val count = remember(lanes) { (lanes.maxOrNull() ?: -1) + 1 }
	val labelSmall = MaterialTheme.typography.labelSmall
	val barStyle = remember(labelSmall) { labelSmall.copy(lineHeight = labelSmall.fontSize) }
	Column(Modifier.fillMaxWidth().heightIn(max = BAND).padding(start = gutter)) {
		if (count > 0 && days.isNotEmpty()) {
			val dayCount = days.size
			Layout(
				modifier = Modifier.fillMaxWidth().height(SPAN_WEEK * count),
				content = {
					for (s in bars) {
						Bar(
							s.row.title,
							Modifier,
							Modifier.combinedClickable(
								onClickLabel = "Edit entry",
								onLongClickLabel = "Show in outline",
								onLongClick = { onShow(s.row) },
							) { onOpen(s.row) },
							barStyle,
						)
					}
				},
			) { measurables, constraints ->
				val width = constraints.maxWidth
				val height = constraints.maxHeight
				val laneH = SPAN_WEEK.roundToPx()
				val placeables = Array(measurables.size) { i ->
					val s = bars[i]
					val x = width * s.first / dayCount
					val endX = width * (s.last + 1) / dayCount
					measurables[i].measure(Constraints.fixed((endX - x).coerceAtLeast(0), laneH))
				}
				layout(width, height) {
					for (i in placeables.indices) {
						val s = bars[i]
						val x = width * s.first / dayCount
						val y = laneH * lanes[i]
						placeables[i].placeRelative(x, y)
					}
				}
			}
		}
		Row(Modifier.fillMaxWidth().weight(1f, fill = false)) {
			for (day in days) {
				val rows = remember(day) { day.rows.filter { untimed(it) && !CalendarLayout.inSpan(it, day.date) } }
				Column(Modifier.weight(1f).background(todayTint(day.date == today)).verticalScroll(rememberScrollState()).padding(1.dp)) {
					for (row in rows) Untimed(row, onOpen, onShow)
				}
			}
		}
	}
}

// A bar of one line of [text], centered in its height, on the untimed rows' color: a span's, or an
// item of a Month cell. [place] sets its place & size, & [act] (after the clip, for the ripple's
// shape) takes its taps. The line is as tall as the font, lest the default style's taller line
// overrun the bar.
@Composable
private fun Bar(text: String, place: Modifier, act: Modifier, style: TextStyle) {
	Text(
		text,
		place
			.padding(1.dp)
			.clip(MaterialTheme.shapes.extraSmall)
			.then(act)
			.background(MaterialTheme.colorScheme.secondaryContainer)
			.padding(horizontal = 4.dp)
			.wrapContentHeight(Alignment.CenterVertically),
		style = style,
		color = MaterialTheme.colorScheme.onSecondaryContainer,
		maxLines = 1,
		overflow = TextOverflow.Ellipsis,
	)
}

@Composable
private fun Untimed(row: AgendaRow, onOpen: (AgendaRow) -> Unit, onShow: (AgendaRow) -> Unit) {
	val label = remember(row) {
		if (row.leaders.isEmpty()) row.title else (row.leaders + row.title).joinToString(" ")
	}
	Text(
		label,
		Modifier
			.fillMaxWidth()
			.padding(vertical = 1.dp)
			.clip(MaterialTheme.shapes.extraSmall)
			.combinedClickable(
				onClickLabel = "Edit entry",
				onLongClickLabel = "Show in outline",
				onLongClick = { onShow(row) },
			) { onOpen(row) }
			.background(MaterialTheme.colorScheme.secondaryContainer)
			.padding(horizontal = 4.dp, vertical = 2.dp),
		style = MaterialTheme.typography.labelSmall,
		color = MaterialTheme.colorScheme.onSecondaryContainer,
		maxLines = 2,
		overflow = TextOverflow.Ellipsis,
	)
}

// A day's label: today's in bold on a filled pill of the primary color, any other in [color].
@Composable
private fun TodayLabel(text: String, isToday: Boolean, color: Color) {
	Text(
		text,
		if (isToday) Modifier.clip(CircleShape).background(MaterialTheme.colorScheme.primary).padding(horizontal = 6.dp) else Modifier,
		style = MaterialTheme.typography.labelMedium,
		fontWeight = if (isToday) FontWeight.Bold else FontWeight.Normal,
		color = if (isToday) MaterialTheme.colorScheme.onPrimary else color,
	)
}

// The tint behind today's column or cell, & none behind any other.
@Composable
private fun todayTint(isToday: Boolean): Color =
	if (isToday) MaterialTheme.colorScheme.surfaceContainerHigh else Color.Transparent

// The Month grid: a row per week, a cell per day w/ its date & the titles that fit, each in a bar, &
// the week's spans as bars over their days below the dates; a tap on a day calls [onDay]. The days
// of the months before & after use surfaceContainerLow & onSurfaceVariant.
@Composable
private fun MonthGrid(days: List<AgendaDay>, month: Int, today: LocalDate, onDay: (LocalDate) -> Unit) {
	val line = MaterialTheme.colorScheme.outlineVariant
	val weeks = remember(days) { days.chunked(7) }
	var weeksHeightPx by remember { mutableIntStateOf(0) }
	val density = LocalDensity.current
	val weekHeightDp = if (weeksHeightPx > 0 && weeks.isNotEmpty()) {
		with(density) { (weeksHeightPx / weeks.size).toDp() }
	} else {
		0.dp
	}
	val maxSlots = ((weekHeightDp - MONTH_DATE - MONTH_PAD * 2) / SPAN_MONTH).toInt().coerceAtLeast(1)
	Column(Modifier.fillMaxSize()) {
		Row(Modifier.fillMaxWidth()) {
			for (day in days.take(7)) {
				Text(
					day.date.dayOfWeek.getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.getDefault()),
					Modifier.weight(1f).padding(4.dp),
					style = MaterialTheme.typography.labelMedium,
					color = MaterialTheme.colorScheme.onSurfaceVariant,
				)
			}
		}
		Column(
			Modifier
				.weight(1f)
				.fillMaxWidth()
				.onSizeChanged { weeksHeightPx = it.height },
		) {
			for (week in weeks) {
				MonthWeekRow(week, month, today, maxSlots, line, onDay, Modifier.fillMaxWidth().weight(1f).clipToBounds())
			}
		}
	}
}

@Composable
private fun MonthWeekRow(
	week: List<AgendaDay>,
	month: Int,
	today: LocalDate,
	maxSlots: Int,
	line: Color,
	onDay: (LocalDate) -> Unit,
	modifier: Modifier = Modifier,
) {
	val bars = remember(week) { CalendarLayout.spans(week) }
	val lanes = remember(bars) { CalendarLayout.spanLanes(bars) }
	val count = remember(lanes) { (lanes.maxOrNull() ?: -1) + 1 }
	val visibleLanes = minOf(count, maxOf(0, maxSlots - 1))
	val visibleBarIndices = remember(bars, lanes, visibleLanes) {
		bars.indices.filter { lanes[it] < visibleLanes }
	}
	val labelSmall = MaterialTheme.typography.labelSmall
	val monthBarStyle = remember(labelSmall) { labelSmall.copy(lineHeight = labelSmall.fontSize) }
	Layout(
		modifier = modifier.drawBehind { drawLine(line, Offset(0f, 0f), Offset(size.width, 0f)) },
		content = {
			Row(Modifier.fillMaxSize()) {
				week.forEachIndexed { dayIdx, day ->
					val inMonth = day.date.monthValue == month
					Column(
						Modifier
							.weight(1f)
							.fillMaxHeight()
							.background(if (inMonth) todayTint(day.date == today) else MaterialTheme.colorScheme.surfaceContainerLow)
							.clickable(onClickLabel = "Open day") { onDay(day.date) }
							.padding(MONTH_PAD),
					) {
						Box(Modifier.height(MONTH_DATE)) {
							TodayLabel(
								day.date.dayOfMonth.toString(),
								day.date == today,
								if (inMonth) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
							)
						}
						if (visibleLanes > 0) Spacer(Modifier.height(SPAN_MONTH * visibleLanes))
						val others = remember(day) { day.rows.filterNot { CalendarLayout.inSpan(it, day.date) } }
						val hiddenSpans = remember(bars, lanes, visibleLanes, dayIdx) {
							bars.indices.count { i -> lanes[i] >= visibleLanes && dayIdx in bars[i].first..bars[i].last }
						}
						val room = maxOf(0, minOf(3, maxSlots) - visibleLanes)
						val shownOthers = if (others.size + hiddenSpans > room) maxOf(0, room - 1) else others.size
						for (i in 0 until shownOthers) {
							Bar(others[i].title, Modifier.fillMaxWidth().height(SPAN_MONTH), Modifier, monthBarStyle)
						}
						val hidden = (others.size - shownOthers) + hiddenSpans
						if (hidden > 0) {
							Text("+$hidden", style = labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
						}
					}
				}
			}
			// The bars take no taps, so that a tap on one opens its day as a tap on the cell does.
			for (i in visibleBarIndices) {
				Bar(bars[i].row.title, Modifier, Modifier, monthBarStyle)
			}
		},
	) { measurables, constraints ->
		val width = constraints.maxWidth
		val height = constraints.maxHeight
		val gridPlaceable = measurables[0].measure(Constraints.fixed(width, height))
		val spanH = SPAN_MONTH.roundToPx()
		val topY = (MONTH_PAD + MONTH_DATE).roundToPx()
		val barCount = visibleBarIndices.size
		val barPlaceables = Array(barCount) { idx ->
			val s = bars[visibleBarIndices[idx]]
			val x = width * s.first / 7
			val endX = width * (s.last + 1) / 7
			measurables[idx + 1].measure(Constraints.fixed((endX - x).coerceAtLeast(0), spanH))
		}
		layout(width, height) {
			gridPlaceable.placeRelative(0, 0)
			for (idx in 0 until barCount) {
				val barIdx = visibleBarIndices[idx]
				val s = bars[barIdx]
				val x = width * s.first / 7
				val y = topY + spanH * lanes[barIdx]
				barPlaceables[idx].placeRelative(x, y)
			}
		}
	}
}
