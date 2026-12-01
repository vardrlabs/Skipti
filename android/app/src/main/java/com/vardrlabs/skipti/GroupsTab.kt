package com.vardrlabs.skipti

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.unit.sp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.statusBars
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import kotlin.math.roundToInt
import androidx.compose.material3.Icon
import androidx.compose.runtime.key
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.ViewConfiguration
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.zIndex
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import uniffi.skipti_core.GroupOrderIn
import uniffi.skipti_core.GroupOrderOut
import uniffi.skipti_core.GroupSectionKind
import uniffi.skipti_core.GroupSectionOut
import uniffi.skipti_core.GroupWire
import uniffi.skipti_core.NamedGroupWire

/**
 * D-179: a group's colour, from its id, the same on every phone and on both
 * shells (iOS's `GroupTone` in GroupsScreen.swift). The first byte of the id
 * modulo six picks one of six tones: a soft fill with the group's first
 * letter on it, every letter at 4.5:1 or better on its fill in every set
 * (.drafts/d212/palette.py; D-220 L29: blue replaced violet, .drafts/d220/palette.py; AppearanceTest measures them again).
 */
enum class GroupTone(private val fills: LongArray, private val letters: LongArray) {
    CORAL(longArrayOf(0xFFFFE4DA, 0xFF3A2119, 0xFF261F21, 0xFFDDDADA, 0xFF2C2829), longArrayOf(0xFFB53F18, 0xFFFF9C78, 0xFFE1AA96, 0xFF875342, 0xFFDAAD9D)),
    BLUE(longArrayOf(0xFFE3EBFC, 0xFF17223D, 0xFF1E212C, 0xFFD7DCE4, 0xFF262B34), longArrayOf(0xFF2F5BBF, 0xFF93B4FF, 0xFFABBDE7, 0xFF4F6089, 0xFFB1C0E1)),
    TEAL(longArrayOf(0xFFDDF5F0, 0xFF12302B, 0xFF172125, 0xFFD1DBDD, 0xFF1E2A2C), longArrayOf(0xFF0B7A6B, 0xFF5FD6C4, 0xFF7ABBB1, 0xFF2A5B55, 0xFF80B5AD)),
    AMBER(longArrayOf(0xFFFFF1D6, 0xFF33270F, 0xFF23201E, 0xFFD8D9D7, 0xFF2A2926), longArrayOf(0xFF8A5A00, 0xFFF2C063, 0xFFD2B683, 0xFF644E26, 0xFFCBB48A)),
    SKY(longArrayOf(0xFFDFF1FB, 0xFF10293A, 0xFF1B222A, 0xFFD2DBE0, 0xFF222B31), longArrayOf(0xFF0B6A96, 0xFF7CC9F0, 0xFF96C0D6, 0xFF315C70, 0xFF9CBFD0)),
    PINK(longArrayOf(0xFFFFE3F0, 0xFF3A1A2A, 0xFF261E27, 0xFFDCD9DF, 0xFF2D282F), longArrayOf(0xFFA8286A, 0xFFFF8CC2, 0xFFE5A6C4, 0xFF854B69, 0xFFDFACC4));

    fun fillOf(set: ThemeSet) = Color(fills[set.ordinal])
    fun letterOf(set: ThemeSet) = Color(letters[set.ordinal])
    fun fill(dark: Boolean) = fillOf(ThemeSet.resolve(Appearance.theme, dark))
    fun letter(dark: Boolean) = letterOf(ThemeSet.resolve(Appearance.theme, dark))

    companion object {
        fun of(groupId: String): GroupTone {
            val byte = groupId.take(2).toIntOrNull(16) ?: 0
            return entries[byte % entries.size]
        }

        /** The group's first letter, upper-cased; "?" for a name with none. */
        fun initial(name: String): String =
            name.trim().firstOrNull()?.uppercase() ?: "?"
    }
}

/** A group's tile: its first letter on its tone. */
@Composable
fun GroupTile(group: GroupWire, dark: Boolean, size: Int = 48) =
    PictureTile(group.id, group.name, GroupPictures.byId[group.id], dark, size)

/** D-187: a group's picture when it has one: a photo, or an emoji on the
 *  group's tone; its initial otherwise. Also the New group preview. */
@Composable
fun PictureTile(id: String, name: String, picture: PictureDTO?, dark: Boolean, size: Int = 48) {
    val tone = GroupTone.of(id)
    // D-213: Norse's diamond and Vardr Labs' square; Aurora keeps the rounded tile.
    val kind = TileShape.of(Appearance.theme, person = false)
    val shape = tileShape(kind, size)
    val photo = picture?.photoHex?.let { GroupPictures.bitmap(it) }
    // D-220 (L23): the tile keeps its `size` footprint; its shape is drawn at `tileDrawnSide`, centred on it (Norse's
    // diamond at size x sqrt 2, overflowing by 0.207 x size a side, art.py section 15).
    Box(Modifier.size(size.dp).clearAndSetSemantics {}, contentAlignment = Alignment.Center) {
        Box(
            Modifier
                .requiredSize(tileDrawnSide(kind, size).dp)
                .tileEdge(kind, size)
                .clip(shape)
                .background(tone.fill(dark), shape),
            contentAlignment = Alignment.Center,
        ) {
            when {
                photo != null -> androidx.compose.foundation.Image(
                    photo, contentDescription = null, modifier = Modifier.matchParentSize(),
                    contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                )
                picture?.emoji != null -> Text(picture.emoji, fontSize = (size * 0.5f).sp)
                else -> Text(GroupTone.initial(name), style = tileInitialStyle(kind, size, dark, tone.letter(dark)))
            }
        }
    }
}

/** The Groups tab's words, one place; iOS's twin is `GroupsCopy`. */
object GroupsCopy {
    const val EMPTY = "No groups yet. Make one for a trip, a flat or a dinner, or join one a friend shared."
    const val SHOWING = "Showing"
    const val OPEN_HINT = "Opens this group"
    /** D-210 (Task 8 look): a group the records name but this account has no
     *  place in yet; iOS's twin has the same words. */
    const val WAITING = "Waiting for this group to finish arriving."
    /** D-220 (L25): the parts of a group's detail line; the plain card draws them with `Separator.annotated` (Norse's
     *  gold rune), the white line over a photo the joined string. */
    fun detailParts(people: Int, currency: String) = listOf(GroupCopy.people(people), currency)
    fun detail(people: Int, currency: String) = detailParts(people, currency).joinToString(Separator.meta())
    fun people(group: String) = "People in $group"
}

/**
 * D-179: the Groups tab (the founder's canvas, 2026-09-26): New group and
 * Join a group on top, then a card per group. Tapping a group makes it the
 * one Balance, Expenses, Add and Settle up work on and opens Balance.
 * D-265 (decisions 333, 334, 349; mock-up v1): the Sort button in the bar, Pinned first, then All groups (or, in the
 * amount sort, a section per currency and Settled); the order is core's (`GroupOrdering.layout`). Press and hold a card:
 * release it where it is for the menu (Pin or Unpin, Move up, Move down, Move to top; D-265 fix wave: the Group menu,
 * the mock-up's own surface, as iOS draws it), or drag it to move it (an unpinned card only). TalkBack offers the same
 * actions on each card. iOS's twin is GroupsScreen.swift.
 */
@Composable
fun GroupsTab(
    vaultPath: String,
    dark: Boolean,
    onOpen: () -> Unit,
    onOpenGroup: (String) -> Unit,
    onCreate: () -> Unit,
    onJoin: () -> Unit,
    onPeople: (String) -> Unit,
    onJoinInvite: (IncomingInvites.Item) -> Unit = {},
    /** D-217: the account glyph, the bar's trailing item. */
    onOpenAccount: (() -> Unit)? = null,
    /** D-225 T7 (A5): the tab's place, kept by the shell across a pushed route, a group's page or another tab. */
    keep: TabKeep = remember { TabKeep() },
) {
    val scope = rememberCoroutineScope()
    // D-225 T7 (A5): the kept read, so the cards are there on the first frame back and the kept offset holds.
    var groups by keep.slot<List<NamedGroupWire>>("groups") { emptyList() }
    var waiting by keep.slot<List<LedgerStore.WaitingGroup>>("waiting") { emptyList() }
    var selectedId by keep.slot<String?>("selectedId") { null }
    var error by keep.slot<String?>("error") { null }
    var loaded by keep.slot("loaded") { false }
    // D-210: the groups that are read-only copies: their People link is absent.
    var copies by keep.slot<Set<String>>("copies") { emptySet() }
    // D-265: core's ordering inputs (created, last activity, nets) and the groups core marked too large to add up.
    var inputs by keep.slot<List<GroupOrderIn>>("orderInputs") { emptyList() }
    var tooLarge by keep.slot<Set<String>>("tooLarge") { emptySet() }

    LaunchedEffect(vaultPath, SyncStatus.revision) {
        withContext(Dispatchers.IO) {
            runCatching {
                val store = LedgerStore(vaultPath)
                val marked = store.readOnlyChecked().keys
                try {
                    val named = store.namedGroups()
                    // The nets Home draws (one ffiOverview); a group's amounts past i64 leave its nets empty.
                    val overview = runCatching { HomeOverview.overviewOf(store, named) }.getOrNull()
                    GroupsLoad(
                        named, store.waitingGroups(), store.currentGroup()?.group?.id, marked,
                        GroupOrdering.read(store, named, overview),
                        overview?.groups?.filter { it.overflowed }?.map { it.groupId }?.toSet().orEmpty(),
                    )
                } catch (_: NeedsYourNameException) {
                    GroupsLoad(emptyList(), emptyList(), null, marked, emptyList(), emptySet())
                }
            }
        }.fold(
            onSuccess = { load ->
                groups = load.groups
                waiting = load.waiting
                selectedId = load.current
                copies = load.marked
                inputs = load.inputs
                tooLarge = load.tooLarge
                error = null
            },
            onFailure = { error = "Could not load groups. ${GroupCopy.message(it)}" },
        )
        loaded = true
    }

    val context = LocalContext.current
    val view = LocalView.current
    val order = GroupOrderPrefs.order
    val pins = GroupOrderPrefs.pins
    val sortWord = GroupOrderPrefs.sort
    val sort = GroupSort.parse(sortWord)
    val currency = DefaultCurrency.current
    // The list as core orders it; a read that fails (it should not) shows the groups as they were read, in one section.
    val layout = remember(groups, inputs, order, pins, sortWord, currency) {
        runCatching { GroupOrdering.layout(inputs, order, pins, sortWord, currency) }.getOrNull()
            ?: GroupOrderOut(emptyList(), listOf(GroupSectionOut(GroupSectionKind.All, groups.map { it.group.id })))
    }
    // The amount sort: the currency each card's amount is in (core's filing, pinned cards too).
    val filing = remember(inputs, currency, sort) {
        if (sort == GroupSort.AMOUNT) runCatching { GroupOrdering.filing(inputs, currency) }.getOrDefault(emptyMap()) else emptyMap()
    }
    val byId = remember(groups) { groups.associateBy { it.group.id } }
    val nets = remember(inputs) { inputs.associate { it.id to it.nets } }
    val visible = remember(layout) { GroupOrdering.visible(layout) }
    val current by rememberUpdatedState(Triple(layout, pins, sortWord))
    fun act(writes: List<GroupOrdering.Write>) = GroupOrderPrefs.write(context, writes)
    fun perform(action: GroupAction, id: String) {
        val (l, p, s) = current
        act(GroupOrdering.writes(action, id, l, p, s))
    }

    // The press and hold: the lifted card, the card whose menu is open, and the cards whose next tap is the hold's release.
    var lift by remember { mutableStateOf<GroupLift?>(null) }
    var menuFor by remember { mutableStateOf<String?>(null) }
    // The card being held, from its long press to its release: the gesture's cancel also runs when a card's gesture is
    // restarted (its place changed after a pin), and that is no release.
    var holding by remember { mutableStateOf<String?>(null) }
    val swallow = remember { mutableSetOf<String>() }
    val slots = remember { HashMap<String, Pair<Float, Float>>() }
    val reduce = rememberMotionState().reduce
    val density = LocalDensity.current
    val slopPx = LocalViewConfiguration.current.touchSlop
    // Wave 2: a card lifts after iOS's 0.5 s, not the platform's long-press timeout.
    val baseConfig = LocalViewConfiguration.current
    val holdConfig = remember(baseConfig) {
        object : ViewConfiguration by baseConfig {
            override val longPressTimeoutMillis: Long get() = GroupMenu.HOLD_MILLIS
        }
    }
    // Wave 2: a list that changes under a lifted card (a read landing, a sync arrival) cancels the hold: its tops and
    // index are of the list it was lifted from. iOS's twin cancels in its `.onChange(of:)`.
    val visibleNow by rememberUpdatedState(visible)
    LaunchedEffect(visible) {
        val l = lift
        if (l != null && !GroupOrdering.holdSurvives(l.id, l.from, l.tops.size, visible)) {
            lift = null
            holding = null
        }
    }
    val cardShape = ThemeArt.cardShape(Appearance.theme)
    val accent = Tok.accent(dark)

    TabRootScaffold(
        title = "Groups",
        ornament = true,
        scroll = rememberShellScrollState(keep.scroll),
        trailing = {
            // D-265 fix wave: iOS 27's gap between the Sort button and the account glyph.
            Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(GroupMenu.BAR_GAP.dp)) {
                GroupSortButton(sort, dark, onAccount = onOpenAccount != null) { picked ->
                    if (picked.stored != sortWord) act(listOf(GroupOrdering.Write(SettingsSync.GROUPS_SORT, picked.stored)))
                }
                accountGlyph(dark, onOpenAccount)?.invoke()
            }
        },
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(Modifier.weight(1f)) { PrimaryAction("New group", dark, onClick = onCreate) }
            Box(Modifier.weight(1f)) { SecondaryAction(InviteCopy.JOIN_TITLE, dark, onClick = onJoin) }
        }
        // D-197: invitations sent to this account.
        InvitationsList(dark, (groups.map { it.group.id } + waiting.map { it.id }).toSet(), onJoinInvite)
        if (loaded && groups.isEmpty() && waiting.isEmpty() && error == null) {
            Text(GroupsCopy.EMPTY, style = Type.bodyDim(dark), modifier = Modifier.glassCard(dark))
        }
        if (groups.isNotEmpty()) CompositionLocalProvider(LocalViewConfiguration provides holdConfig) {
            Column(
                Modifier
                    .fillMaxWidth()
                    // Where the lifted card will land: a dashed outline in the card's own shape, behind the cards.
                    .drawBehind {
                        val l = lift ?: return@drawBehind
                        if (!l.moved) return@drawBehind
                        val top = GroupOrdering.slotTop(l.tops, l.heights, l.from, l.target)
                        val outline = cardShape.createOutline(Size(size.width, l.heights[l.from]), layoutDirection, this)
                        translate(top = top) {
                            drawOutline(
                                outline, accent.copy(alpha = 0.6f),
                                style = Stroke(width = 1.5.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 5.dp.toPx()))),
                            )
                        }
                    },
                verticalArrangement = Arrangement.spacedBy(BarDecisions.CONTENT_SPACING.dp),
            ) {
                val sections = buildList {
                    if (layout.pinned.isNotEmpty()) add(GroupOrderCopy.PINNED to layout.pinned)
                    for (section in layout.sections) add(GroupOrderCopy.label(section.kind) to section.ids)
                }
                for ((label, ids) in sections) {
                    GroupSectionHeader(label, ids.size, dark)
                    for (id in ids) {
                        val named = byId[id] ?: continue
                        key(id) {
                            val pinned = id in layout.pinned
                            val index = if (pinned) -1 else visible.indexOf(id)
                            val l = lift
                            val lifted = l != null && l.id == id
                            // D-265 fix wave: the step counts what lies between the cards (a currency header too).
                            val shiftTarget = if (l != null && index >= 0 && !lifted) {
                                GroupOrdering.shift(index, l.from, l.target, l.tops, l.heights)
                            } else 0f
                            val shifting by animateFloatAsState(shiftTarget, if (reduce) snap() else tween(150), label = "groupShift")
                            // Only while a card is held: after a drop the list is laid out in its new order at once.
                            val shift = if (l == null) 0f else shifting
                            val actions = remember(layout, pins, id) { GroupOrdering.actions(id, layout, pins) }
                            val spoken = actions.map { a -> CustomAccessibilityAction(a.word) { perform(a, id); true } }
                            // Lifted, or its menu open: the raised fill and the accent edge (iOS's twin).
                            val raised = lifted || menuFor == id
                            val trailing: (@Composable () -> Unit)? = when {
                                lifted -> ({ GripGlyph(dark) })
                                sort == GroupSort.AMOUNT -> ({
                                    GroupAmountEnd(GroupOrdering.amount(nets[id].orEmpty(), filing[id], id in tooLarge), dark, onPhoto = GroupPictures.byId[id]?.photoHex != null)
                                })
                                pinned -> ({ PinGlyph(dark, onPhoto = GroupPictures.byId[id]?.photoHex != null) })
                                else -> null
                            }
                            val open = { if (!swallow.remove(id)) onOpenGroup(id) }
                            val people = { if (!swallow.remove(id)) onPeople(id) }
                            Box(
                                Modifier
                                    .fillMaxWidth()
                                    .zIndex(if (lifted) 1f else 0f)
                                    .onGloballyPositioned { if (lift == null) slots[id] = it.positionInParent().y to it.size.height.toFloat() }
                                    .graphicsLayer {
                                        translationY = if (lifted) l!!.dy else shift
                                        if (lifted) {
                                            scaleX = 1.03f
                                            scaleY = 1.03f
                                            rotationZ = -0.6f
                                            shadowElevation = 18.dp.toPx()
                                            shape = cardShape
                                        }
                                    }
                                    .pointerInput(id, index, visible) {
                                        detectDragGesturesAfterLongPress(
                                            onDragStart = {
                                                holding = id
                                                swallow += id
                                                Haptics.play(view, HapticKind.LIGHT)
                                                lift = if (index < 0) null else GroupLift.of(id, index, visible.map { slots[it] ?: (0f to 0f) })
                                            },
                                            onDrag = { change, amount ->
                                                change.consume()
                                                lift = lift?.let { it.copy(dy = it.dy + amount.y, moved = it.moved || kotlin.math.abs(it.dy + amount.y) > slopPx) }
                                            },
                                            onDragEnd = {
                                                val held = lift
                                                lift = null
                                                if (holding != id) return@detectDragGesturesAfterLongPress
                                                holding = null
                                                if (held == null || !held.moved) {
                                                    menuFor = id
                                                } else if (held.target != held.from) {
                                                    val (l2, _, s2) = current
                                                    act(GroupOrdering.drop(id, held.target, l2, s2))
                                                }
                                                scope.launch { delay(300); swallow.remove(id) }
                                            },
                                            // A hold released where it was ends here too: the card's own tap takes the release
                                            // (and is swallowed), which cancels the drag. Unmoved, it is still the menu.
                                            onDragCancel = {
                                                val held = lift
                                                if (holding != id) return@detectDragGesturesAfterLongPress
                                                holding = null
                                                lift = null
                                                // Wave 2: restarted because the list changed under it: cancelled, no menu.
                                                if (visibleNow != visible) return@detectDragGesturesAfterLongPress
                                                if (held == null || !held.moved) menuFor = id
                                                scope.launch { delay(300); swallow.remove(id) }
                                            },
                                        )
                                    },
                            ) {
                                val photo = GroupPictures.byId[id]?.photoHex?.let { GroupPictures.bitmap(it) }
                                if (photo != null) {
                                    PhotoGroupCard(named, photo, dark, id == selectedId, id !in copies, open, people, trailing, spoken, raised)
                                } else {
                                    PlainGroupCard(named, dark, id == selectedId, id !in copies, open, people, trailing, spoken, raised)
                                }
                                // The press-and-hold menu: the card's actions (one list with TalkBack's), below the card.
                                if (menuFor == id && actions.isNotEmpty()) {
                                    GroupMenuPopup(
                                        GroupMenu.HOLD_WIDTH,
                                        actions.map { a -> GroupMenuRow(a.word) { perform(a, id) } },
                                        dark,
                                        onClose = { menuFor = null },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
        // D-210 (Task 8 look): a group still arriving: a row, nothing to tap.
        waiting.forEach { WaitingGroupRow(it, dark) }
        error?.let { Text(it, style = Type.body(dark).copy(color = Tok.owed(dark)), modifier = Modifier.glassCard(dark)) }
    }
}

/** D-265: a card held up: which, from which place in the visible list, how far it moved, whether past the touch slop,
 *  and where every visible card sat when it was lifted (tops and heights, px in the list's column). */
internal data class GroupLift(
    val id: String,
    val from: Int,
    val dy: Float,
    val moved: Boolean,
    val tops: List<Float>,
    val heights: List<Float>,
) {
    val centres: List<Float> get() = tops.indices.map { tops[it] + heights[it] / 2 }
    /** Where it would land now (core's `To { index }`). */
    val target: Int get() = GroupOrdering.dropIndex(centres, from, centres[from] + dy)

    companion object {
        fun of(id: String, from: Int, slots: List<Pair<Float, Float>>) =
            GroupLift(id, from, 0f, false, slots.map { it.first }, slots.map { it.second })
    }
}

/** D-265: a section's label and how many cards it holds (the mock-up's "Pinned 2"), one TalkBack heading. */
@Composable
private fun GroupSectionHeader(label: String, count: Int, dark: Boolean) {
    // D-265 fix wave: 4 above the label, iOS's.
    Row(
        Modifier.fillMaxWidth().padding(top = 4.dp).semantics(mergeDescendants = true) { heading() },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SectionLabel(label, dark, Modifier.weight(1f))
        Text(Type.kicker("$count"), style = Type.microLabel(dark))
    }
}

/** D-265: the Sort button, the bar's item before the account glyph: the sort in use and a chevron, in the accent on
 *  the surface, in the body face (D-265 fix wave: iOS's type role). Its menu of the five sorts (the one in use marked) is
 *  the Group menu, opened below the button's 44 dp box (iOS anchors to the same frame). */
@Composable
private fun GroupSortButton(sort: GroupSort, dark: Boolean, onAccount: Boolean, onPick: (GroupSort) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val shape = ThemeArt.pillShape(Appearance.theme)
    Box(Modifier.padding(end = if (onAccount) 0.dp else 16.dp)) {
        Box(
            Modifier
                .height(44.dp)
                .clickable(role = Role.Button) { open = true }
                .semantics {
                    contentDescription = GroupOrderCopy.SORT
                    stateDescription = sort.button
                },
            contentAlignment = Alignment.Center,
        ) {
            Row(
                Modifier
                    .clip(shape)
                    .background(Tok.surface(dark), shape)
                    .border(1.dp, Tok.hairline(dark), shape)
                    .padding(horizontal = 12.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(sort.button, style = Type.bodyWeight(dark, 500).copy(color = Tok.accent(dark), fontSize = TypeScale.pill.sp))
                Icon(TabIcons.ChevronRight, contentDescription = null, tint = Tok.accent(dark), modifier = Modifier.size(12.dp).rotate(90f))
            }
            if (open) {
                GroupMenuPopup(
                    GroupMenu.SORT_WIDTH,
                    GroupSort.entries.map { option -> GroupMenuRow(option.title, option.hint, on = option == sort) { onPick(option) } },
                    dark,
                    onClose = { open = false },
                )
            }
        }
    }
}

/** D-265 fix wave: one row of a Group menu: its words (a hint beside or under them), whether it is the one in use, and
 *  what it does. iOS's twin is `GroupMenuRow`. */
internal data class GroupMenuRow(val title: String, val hint: String? = null, val on: Boolean = false, val act: () -> Unit)

/** D-265 fix wave: a Group menu in its own window, placed by `GroupOrdering.menuOrigin` from the box it is called in (the
 *  Sort button's, a held card's): below it, else above it, inside the screen and clear of the tab bar (iOS's layer). */
@Composable
private fun GroupMenuPopup(width: Int, rows: List<GroupMenuRow>, dark: Boolean, onClose: () -> Unit) {
    val density = LocalDensity.current
    val top = WindowInsets.statusBars.getTop(density)
    val bar = with(density) { LocalShellBarInset.current.toPx() }
    // Wave 2: the anchor's frame is the window from the screen's top; the root view runs edge to edge in it.
    val root = LocalView.current.rootView
    val provider = remember(top, bar, density, root) {
        object : PopupPositionProvider {
            override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize): IntOffset {
                val px = density.density
                val reach = GroupMenu.SHADOW_REACH * px
                val (upper, lower) = GroupOrdering.menuBounds(root.height.toFloat(), top.toFloat(), bar, GroupMenu.GAP * px)
                val (x, y) = GroupOrdering.menuOrigin(
                    anchorBounds.top.toFloat(), anchorBounds.bottom.toFloat(), anchorBounds.right.toFloat(),
                    popupContentSize.width - 2 * reach, popupContentSize.height - 2 * reach, root.width.toFloat(),
                    upper, lower, GroupMenu.GAP * px, GroupMenu.MARGIN * px,
                )
                // The panel lands at the origin; the window around it holds the shadow's reach.
                return IntOffset((x - reach).roundToInt(), (y - reach).roundToInt())
            }
        }
    }
    // The shadow's room may run past the screen's edge (a card's edge is 16 in): unclipped, so the window is never pushed
    // back in, which moved the panel off its anchor's edge (Wave 2 look).
    Popup(popupPositionProvider = provider, onDismissRequest = onClose, properties = PopupProperties(focusable = true, clippingEnabled = false)) {
        SkiptiWindowLocals { Box(Modifier.padding(GroupMenu.SHADOW_REACH.dp)) { GroupMenuPanel(width, rows, dark, onClose) } }
    }
}

/** D-265 fix wave: the menu's surface (both menus, the mock-up's): the raised surface in the theme's panel shape (Norse's
 *  notch), a hairline edge, 6 in; rows 12 by 10, the one in use on the accent's soft fill in its own panel shape, in the
 *  accent. iOS's twin is `GroupMenuPanel`. */
@Composable
private fun GroupMenuPanel(width: Int, rows: List<GroupMenuRow>, dark: Boolean, close: () -> Unit) {
    val theme = Appearance.theme
    val shape = ThemeArt.panelShape(theme, GroupMenu.RADIUS)
    val rowShape = ThemeArt.panelShape(theme, GroupMenu.ROW_RADIUS)
    Column(
        Modifier
            .width(width.dp)
            .shadow(GroupMenu.SHADOW.dp, shape)
            .background(Tok.surfaceRaised(dark), shape)
            .border(1.dp, Tok.hairline(dark), shape)
            .padding(GroupMenu.PAD.dp),
    ) {
        for (row in rows) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = GroupMenu.ROW_MIN.dp)
                    .clip(rowShape)
                    .then(if (row.on) Modifier.background(Tok.accentSoft(dark), rowShape) else Modifier)
                    .clickable(role = Role.Button) {
                        close()
                        row.act()
                    }
                    .semantics { selected = row.on }
                    .padding(horizontal = GroupMenu.ROW_PAD_H.dp, vertical = GroupMenu.ROW_PAD_V.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                val title: @Composable () -> Unit = {
                    Text(row.title, style = Type.body(dark).copy(color = if (row.on) Tok.accent(dark) else Tok.text(dark)))
                }
                val hint = row.hint
                if (hint == null) {
                    title()
                } else {
                    GroupMenuTitleHint(title) {
                        Text(hint, style = Type.body(dark).copy(color = if (row.on) Tok.accent(dark) else Tok.textDim(dark), fontSize = TypeScale.footnote.sp))
                    }
                }
            }
        }
    }
}

/** D-265 fix wave: a menu row's words: the title at the start and the hint at the end when both fit with the gap between,
 *  else the hint under the title (never cut). The decision is `GroupMenu.beside`, the width table's too; iOS's twin is the
 *  `GroupMenuTitleHint` layout. */
@Composable
private fun GroupMenuTitleHint(title: @Composable () -> Unit, hint: @Composable () -> Unit) {
    androidx.compose.ui.layout.Layout(contents = listOf(title, hint)) { (t, h), constraints ->
        val tw = t.first().maxIntrinsicWidth(constraints.maxHeight)
        val hw = h.first().maxIntrinsicWidth(constraints.maxHeight)
        val room = constraints.maxWidth
        if (GroupMenu.beside(tw.toFloat(), hw.toFloat(), room.toFloat(), density)) {
            val tp = t.first().measure(androidx.compose.ui.unit.Constraints())
            val hp = h.first().measure(androidx.compose.ui.unit.Constraints())
            val height = maxOf(tp.height, hp.height)
            layout(room, height) {
                tp.placeRelative(0, (height - tp.height) / 2)
                hp.placeRelative(room - hp.width, (height - hp.height) / 2)
            }
        } else {
            val loose = constraints.copy(minWidth = 0, minHeight = 0)
            val tp = t.first().measure(loose)
            val hp = h.first().measure(loose)
            val under = GroupMenu.HINT_UNDER.dp.roundToPx()
            layout(room, tp.height + under + hp.height) {
                tp.placeRelative(0, 0)
                hp.placeRelative(0, tp.height + under)
            }
        }
    }
}

/** D-265: Lucide's pin on a pinned card, in the watch colour (white over a photo). */
@Composable
private fun PinGlyph(dark: Boolean, onPhoto: Boolean) {
    Icon(TabIcons.Pin, contentDescription = GroupOrderCopy.PINNED, tint = if (onPhoto) Color.White else Tok.watch(dark), modifier = Modifier.size(16.dp))
}

/** D-265: the lifted card's grip, six dots in the faint colour (the mock-up's drawing). */
@Composable
private fun GripGlyph(dark: Boolean) {
    val ink = Tok.textFaint(dark)
    Canvas(Modifier.size(18.dp).clearAndSetSemantics {}) {
        val r = size.width * 1.6f / 24f
        for (x in listOf(9f, 15f)) for (y in listOf(6f, 12f, 18f)) {
            drawCircle(ink, r, Offset(size.width * x / 24f, size.height * y / 24f))
        }
    }
}

/** D-265: a card's end in the amount sort: core's amount in the owing colour (owed to you) or the owed colour (you owe),
 *  its caption under it in the faint colour; Settled is the caption alone. White over a photo. */
@Composable
private fun GroupAmountEnd(amount: GroupAmount, dark: Boolean, onPhoto: Boolean) {
    val faint = if (onPhoto) Color.White.copy(alpha = 0.85f) else Tok.textFaint(dark)
    val caption = Type.body(dark).copy(color = faint, fontSize = TypeScale.footnote.sp)
    Column(horizontalAlignment = Alignment.End) {
        when (amount) {
            is GroupAmount.Owed -> {
                Text(RolesMoney.format(amount.minor, amount.code) ?: "", style = Type.numericColored(TypeScale.detail, if (onPhoto) Color.White else Tok.owing(dark)))
                Text(GroupOrderCopy.OWED, style = caption)
            }
            is GroupAmount.YouOwe -> {
                Text(RolesMoney.format(amount.minor, amount.code) ?: "", style = Type.numericColored(TypeScale.detail, if (onPhoto) Color.White else Tok.owed(dark)))
                Text(GroupOrderCopy.YOU_OWE, style = caption)
            }
            GroupAmount.Settled -> Text(GroupOrderCopy.SETTLED_CAPTION, style = caption)
            GroupAmount.TooLarge -> Text(LedgerCopy.TOO_LARGE, style = caption, textAlign = TextAlign.End, modifier = Modifier.widthIn(max = 120.dp))
        }
    }
}

/** A plain card (no photo): the tile, the name and detail, the Showing chip, D-265's end (the pin, the amount or the
 *  grip), and the People link. [actions] are TalkBack's on the card's tap. */
@Composable
private fun PlainGroupCard(
    named: NamedGroupWire,
    dark: Boolean,
    showing: Boolean,
    peopleLink: Boolean,
    onOpen: () -> Unit,
    onPeople: () -> Unit,
    trailing: (@Composable () -> Unit)?,
    actions: List<CustomAccessibilityAction>,
    raised: Boolean,
) {
    // D-223 (L-D217-1): iOS's spacing, from the one table; the row has no 48 dp floor of its own (the tile is 48).
    Column(
        Modifier
            .then(if (raised) Modifier.border(1.dp, Tok.accent(dark), ThemeArt.cardShape(Appearance.theme)) else Modifier)
            .glassCard(dark, tint = if (raised) Tok.surfaceRaised(dark).copy(alpha = 0.9f) else null),
        verticalArrangement = Arrangement.spacedBy(ThemeArt.m("groupsCardSpacing").dp),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .semantics { customActions = actions }
                // D-180: a group opens its page, which makes it the
                // group Add, Expenses and Settle up use.
                .clickable(onClickLabel = GroupsCopy.OPEN_HINT, onClick = onOpen),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            GroupTile(named.group, dark)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(named.group.name, style = Type.name(dark, 17))
                // D-220 (L25): Norse's gold rune between the parts.
                Text(
                    Separator.annotated(GroupsCopy.detailParts(named.members.size, named.group.settlementCurrency)),
                    style = Type.bodyDim(dark).copy(fontSize = TypeScale.detail.sp),
                )
            }
            if (showing) {
                Spacer(Modifier.width(8.dp))
                Text(
                    Type.kicker(GroupsCopy.SHOWING),
                    style = Type.microLabel(dark).copy(color = ThemePills.text(PillTone.ACCENT, dark)),
                    modifier = Modifier
                        .themePill(PillTone.ACCENT, dark)
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                )
            }
            if (trailing != null) {
                Spacer(Modifier.width(12.dp))
                trailing()
            }
        }
        if (peopleLink) {
            // D-220 (L28): plain words that take a tap, as iOS's NavigationLink label (no Material button inset).
            // D-220 fix wave (I1): a touch target, the words centred in it at the start. D-223 fix wave (decision
            // 20): laid out 44 dp tall as iOS's 44 pt; Compose widens the touch area to 48 dp where it is free.
            Box(
                Modifier
                    .heightIn(min = PeopleLinkMinHeight.dp)
                    .clickable(role = Role.Button, onClick = onPeople),
                contentAlignment = Alignment.CenterStart,
            ) {
                Text(
                    GroupsCopy.people(named.group.name),
                    style = Type.body(dark).copy(color = Tok.accent(dark), fontSize = TypeScale.detail.sp),
                )
            }
        }
    }
}

/** D-220 fix wave (I1): the "People in X" link's height on both card kinds. D-223 fix wave (decision 20): 44 dp, iOS's
 *  44 pt, so the plain card is iOS's 136 (48 made it 140.2). The touch area is at least 44 dp, widened to 48 by
 *  Compose where no neighbour claims the space (the card's row above is clickable, so not on its top edge). */
internal const val PeopleLinkMinHeight = 44

/** D-223 follow-up (R1, decision 22): the photo card's inner gaps, iOS's `photoCard`'s (iOS is the scale, 190.67 pt with
 *  the link): the label stack's spacing (the band, the spacer, the title and the detail), the spacer's least height, and
 *  the card stack's spacing above "People in X". */
internal object PhotoCardGaps {
    const val STACK = 2
    const val TITLE_MIN = 12
    const val LINK = 10
    /** dp from the band to the title at the card's least height: the stack's spacing on both sides of the spacer. */
    const val ABOVE_TITLE = STACK + TITLE_MIN + STACK
}

private data class GroupsLoad(
    val groups: List<NamedGroupWire>,
    val waiting: List<LedgerStore.WaitingGroup>,
    val current: String?,
    val marked: Set<String>,
    val inputs: List<GroupOrderIn>,
    val tooLarge: Set<String>,
)

/** A group whose place for this account has not arrived: its tile and name, and
 *  the waiting line. No actions; it resolves when the missing records arrive. */
@Composable
private fun WaitingGroupRow(group: LedgerStore.WaitingGroup, dark: Boolean) {
    Row(
        Modifier.glassCard(dark).heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PictureTile(group.id, group.name, null, dark)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(group.name, style = Type.name(dark, 17))
            Text(GroupsCopy.WAITING, style = Type.bodyDim(dark).copy(fontSize = TypeScale.detail.sp))
        }
    }
}

/** D-187 (the founder): a group with a photo is the photo, edge to edge,
 *  its words white over `PhotoCard`'s gradient. iOS's twin is
 *  `GroupsScreen.photoCard`. */
@Composable
private fun PhotoGroupCard(
    named: NamedGroupWire,
    photo: androidx.compose.ui.graphics.ImageBitmap,
    dark: Boolean,
    showing: Boolean,
    /** D-210: false for a read-only copy: no People link. */
    peopleLink: Boolean,
    onOpen: () -> Unit,
    onPeople: () -> Unit,
    /** D-265: the pin, the amount or the grip, in the top band before the chip. */
    trailing: (@Composable () -> Unit)?,
    actions: List<CustomAccessibilityAction>,
    raised: Boolean,
) {
    val white = Color.White
    Box(
        Modifier
            .fillMaxWidth()
            .heightIn(min = PhotoCard.CARD_HEIGHT.dp)
            // D-220 (L21): the card's own shape and edge (Norse's notch and edge, Vardr Labs' white marks).
            .photoFrame(null, dark)
            .then(if (raised) Modifier.border(1.dp, Tok.accent(dark), ThemeArt.cardShape(Appearance.theme)) else Modifier),
    ) {
        PhotoBackdrop(photo, Modifier.matchParentSize())
        // The whole card opens the group; the link below takes its own tap.
        Column(
            Modifier
                .fillMaxWidth()
                .heightIn(min = PhotoCard.CARD_HEIGHT.dp)
                .semantics { customActions = actions }
                .clickable(onClickLabel = GroupsCopy.OPEN_HINT, onClick = onOpen)
                .padding(16.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            // The top band holds only the chip, on its own capsule.
            Row(
                Modifier.fillMaxWidth().height((PhotoCard.BAND - 16).dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
            ) {
                trailing?.invoke()
                if (showing) {
                    Text(
                        Type.kicker(GroupsCopy.SHOWING),
                        style = Type.microLabel(false).copy(color = ThemePills.text(PillTone.PHOTO, dark)),
                        modifier = Modifier
                            .themePill(PillTone.PHOTO, dark)
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                    )
                }
            }
            // D-223 follow-up (R1, decision 22): iOS's gaps (PhotoCardGaps): 16 from the band to the title at the least
            // height, 2 between the title and the detail, 10 above the link.
            Column(Modifier.padding(top = PhotoCardGaps.ABOVE_TITLE.dp)) {
                Column(verticalArrangement = Arrangement.spacedBy(PhotoCardGaps.STACK.dp)) {
                    Text(
                        named.group.name,
                        style = Type.display(false).copy(fontSize = 22.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold, color = white),
                    )
                    Text(
                        GroupsCopy.detail(named.members.size, named.group.settlementCurrency).withRunes(),
                        style = Type.body(false).copy(color = white, fontSize = TypeScale.detail.sp),
                    )
                }
                if (peopleLink) {
                    // D-220 fix wave (I1): a touch target with a button role, as the plain card's link (44 dp, decision 20).
                    Box(
                        Modifier
                            .padding(top = PhotoCardGaps.LINK.dp)
                            .heightIn(min = PeopleLinkMinHeight.dp)
                            .clickable(role = Role.Button, onClick = onPeople),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        Text(
                            GroupsCopy.people(named.group.name),
                            style = Type.label(false, 14).copy(color = white, textDecoration = androidx.compose.ui.text.style.TextDecoration.Underline),
                        )
                    }
                }
            }
        }
    }
}
