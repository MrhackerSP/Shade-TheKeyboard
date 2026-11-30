package com.shade.keyboard

import androidx.core.graphics.PaintCompat
import androidx.core.widget.TextViewCompat
import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.TextWatcher
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Emoji panel: two pieces.
 *
 *  - [header] — ShadeService pins this above the keyboard content, directly in
 *    the place of the suggestion strip. It holds the emoji search field and,
 *    while a query is active, a results bar that opens up above the field and is
 *    used only for showing emoji results. Tapping the field hides the emoji grid
 *    and draws the real keyboard below the search box; ShadeService routes the
 *    typed keys into the query, and matching emojis stream into the results bar.
 *  - the panel body itself — a unified scrolling grid (the Recent section first,
 *    then every [EmojiCatalog] category with section headers) plus the bottom tab
 *    bar (ABC / category tabs / ⌫).
 *
 * Tapping an emoji — in the results bar, the grid or the skin-tone popup —
 * records it in the Recent section immediately, so the recently used emojis at
 * the top of the list stay up to date in real time.
 */
// Built programmatically with its dependencies; never inflated from XML.
@SuppressLint("ViewConstructor")
class EmojiPanel(
    context: Context,
    private val onEmoji: (String) -> Unit,
    private val onBack: () -> Unit,
    private val onDelete: () -> Unit
) : LinearLayout(context) {

    private val categories = EmojiCatalog.categories

    // One label per section: index 0 is the recents header, 1..N label the
    // categories. buildUnifiedList() reads categoryNames[i + 1], so this list
    // must always have exactly one more entry than there are categories.
    private val categoryNames = listOf("Recent") + categories.map { it.name }

    // Only emojis the Unicode standard actually gives skin-tone variants (RGI set).
    // The earlier list also held organs and objects (🧠 🫀 🦷 🦴 👀 🦾 …) that have no
    // tone variants, so long-pressing them opened a meaningless popup.
    private val skinToneBases: Set<String> = setOf(
        "👋", "🤚", "✋", "🖖", "👌", "🤌", "🤏", "✌️", "🤞", "🫰", "🤟", "🤘", "🤙",
        "👈", "👉", "👆", "🖕", "👇", "☝️", "🫵", "👍", "👎", "✊", "👊", "🤛", "🤜",
        "👏", "🙌", "🫱", "🫲", "🫳", "🫴", "🫷", "🫸", "👐", "🤲", "🤝", "🙏", "✍️",
        "💅", "🤳", "💪", "🦵", "🦶", "👂", "🦻", "👃"
    )

    private val skinTones = listOf("🏻", "🏼", "🏽", "🏾", "🏿")
    private val recentIcon = "🕘"

    private val recentPrefs =
        context.getSharedPreferences("shade_emoji_recent", Context.MODE_PRIVATE)
    private var recent: MutableList<String> = loadRecent()

    private var theme: KbTheme = Themes.LIGHT

    // ── Header (lives in the service's root layout, above the keyboard content) ──

    /** Search field row + results bar; replaces the suggestion strip in emoji mode. */
    val header = LinearLayout(context)

    /** Results strip above the search box; opens only when a query has matches. */
    private val resultsBar = HorizontalScrollView(context)
    private val resultsRow = LinearLayout(context)
    private val searchField = EditText(context)
    private val searchClear = TextView(context)
    private val backBtn = TextView(context)

    private var searchMode = false

    /**
     * Fired when the search field is activated or dismissed. ShadeService uses it
     * to swap the emoji grid for the real keyboard underneath the header.
     */
    var onSearchModeChanged: ((Boolean) -> Unit)? = null

    /**
     * Fired whenever the results bar flips visibility (a query started or stopped matching).
     * ShadeService uses it to expand/shrink the strip slot — see syncStripSlotHeight — so the
     * results row takes real space above the keyboard instead of drawing over it.
     */
    var onResultsBarVisibilityChanged: ((Boolean) -> Unit)? = null

    /** True while the user is typing an emoji search (keyboard visible below the header). */
    val isSearching: Boolean get() = searchMode

    /** True while the live results bar under the search box is on screen. */
    fun resultsBarShowing(): Boolean = resultsBar.visibility == VISIBLE

    // ── Body ──────────────────────────────────────────────────────────────

    /** Unified RecyclerView: all categories with section headers, smooth scroll. */
    private val emojiList = RecyclerView(context)

    /** Category tab bar at the bottom. */
    private val bar = LinearLayout(context)
    private val abc = TextView(context)
    private val del = ImageView(context)
    private val tabs = ArrayList<TextView>()
    private var selected = 0

    /** keyword -> list of emojis, loaded lazily from assets/emoji/emoji_keywords_*.tsv */
    private val keywordMap: Map<String, List<String>> by lazy { loadKeywordMap() }

    /** emoji -> weight-ordered related emojis, for the thin-results search fill */
    private val relatedMap: Map<String, List<String>> by lazy { loadRelatedMap() }

    /** query word -> canonical keyword alternatives, for the synonym search bridge */
    private val synonymMap: Map<String, List<String>> by lazy { loadSynonymMap() }

    @Volatile private var searchTablesPreloaded = false

    /**
     * Warms the three search TSV maps off the main thread. Call once when the
     * emoji panel opens (ShadeService does it right after construction); without
     * this the FIRST search keystroke parses all three emoji-keyword TSV assets
     * inline on the main thread — a visible hitch on mid-range devices.
     */
    fun preloadSearchTables(scope: CoroutineScope) {
        if (searchTablesPreloaded) return
        searchTablesPreloaded = true
        scope.launch(Dispatchers.Default) {
            keywordMap; relatedMap; synonymMap  // force the lazy initializers
        }
    }

    private fun dp(v: Float) = (v * resources.displayMetrics.density).toInt()

    /**
     * Display form of an emoji: strips U+FE0F (variation selector-16).
     *
     * The bundled Noto Color Emoji encodes every ZWJ-sequence ligature rule
     * WITHOUT variation selectors — its cmap has no FE0F mapping at all — so a
     * fully-qualified RGI string like ❤️‍🩹 (U+2764 U+FE0F U+200D U+1FA79) fails
     * to match the font's GSUB ligature and renders as the separate component
     * emoji (heart + bandage). Stripping the selector for display lets the
     * sequence ligate into one glyph. The original string is still what gets
     * inserted on tap, so the app's text field keeps the canonical form.
     */
    private fun displayEmoji(s: String) = s.replace("\uFE0F", "")

    // ── Unified list item types ───────────────────────────────────────────

    private companion object {
        const val TYPE_HEADER = 0
        const val TYPE_EMOJI = 1
        const val MAX_RECENT = 32
        const val EMOJI_COLUMNS = 8
        const val SPAN_HEADER = 8

        /** Upper bound for the results bar above the search box. */
        const val SEARCH_RESULTS_LIMIT = 48
    }

    private sealed class ListItem {
        data class HeaderItem(val title: String) : ListItem()
        data class EmojiItem(val emoji: String) : ListItem()
    }

    /** Build the flat list: Recent header + recents, then each category header + its emojis. */
    private fun buildUnifiedList(): List<ListItem> {
        val out = ArrayList<ListItem>()
        if (recent.isNotEmpty()) {
            out += ListItem.HeaderItem(categoryNames[0])
            recent.take(MAX_RECENT).forEach { out += ListItem.EmojiItem(it) }
        }
        for (i in categories.indices) {
            // getOrNull keeps a mismatched names list from crashing the keyboard; the
            // categoryNames comment above documents the required invariant.
            out += ListItem.HeaderItem(categoryNames.getOrNull(i + 1) ?: "Category")
            categories[i].emojis.forEach { out += ListItem.EmojiItem(it) }
        }
        return out
    }

    private var unifiedItems: List<ListItem> = emptyList()

    // ── Unified RecyclerView adapter ──────────────────────────────────────

    private val unifiedAdapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun getItemViewType(position: Int): Int = when (unifiedItems[position]) {
            is ListItem.HeaderItem -> TYPE_HEADER
            is ListItem.EmojiItem -> TYPE_EMOJI
        }

        override fun getItemCount() = unifiedItems.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            return when (viewType) {
                TYPE_HEADER -> {
                    val tv = TextView(context).apply {
                        textSize = 13f
                        typeface = ShadeFonts.family(context)
                        setTextColor(theme.hint)
                        setPadding(dp(16f), dp(12f), dp(16f), dp(4f))
                    }
                    HeaderVH(tv)
                }
                else -> {
                    val tv = TextView(context).apply {
                        gravity = Gravity.CENTER
                        textSize = 24f
                        typeface = ShadeFonts.emoji(context)
                        setPadding(0, dp(6f), 0, dp(6f))
                    }
                    EmojiVH(tv)
                }
            }
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            when (val item = unifiedItems[position]) {
                is ListItem.HeaderItem -> {
                    // `itemView` comes from the RecyclerView library, so the compiler will not
                    // smart-cast it after an `as` cast; keep the cast result in a local instead.
                    val view = holder.itemView as TextView
                    view.text = item.title
                    view.setTextColor(theme.hint)
                }
                is ListItem.EmojiItem -> {
                    val view = holder.itemView as TextView
                    view.text = displayEmoji(item.emoji)
                    view.setOnClickListener {
                        recordRecent(item.emoji)
                        onEmoji(item.emoji)
                    }
                    view.setOnLongClickListener {
                        // Recents can store an already-toned emoji ("👋🏻"): strip the tone
                        // modifier before looking up the base, then show the popup only if
                        // the emoji font can actually render tone variants — otherwise the
                        // popup drew unrenderable sequences as boxes (tofu).
                        val stripped = item.emoji.dropLastWhile { it.code in 0x1F3FB..0x1F3FF }
                        val base = skinToneBases.firstOrNull { stripped.startsWith(it) }
                        base != null && showSkinTonePopup(view, base)
                    }
                }
            }
        }

        inner class HeaderVH(v: View) : RecyclerView.ViewHolder(v)
        inner class EmojiVH(v: View) : RecyclerView.ViewHolder(v)
    }

    // ── Init ──────────────────────────────────────────────────────────────

    init {
        orientation = VERTICAL
        buildHeader()
        buildEmojiList()
        buildBottomBar()
        rebuildUnifiedList()
    }

    /** Header = results bar (hidden until a query matches) + the search box row. */
    private fun buildHeader() {
        header.orientation = VERTICAL

        resultsBar.isHorizontalScrollBarEnabled = false
        resultsBar.visibility = GONE
        resultsRow.orientation = HORIZONTAL
        resultsRow.gravity = Gravity.CENTER_VERTICAL
        resultsBar.addView(
            resultsRow,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT)
        )
        header.addView(resultsBar, LayoutParams(LayoutParams.MATCH_PARENT, dp(46f)))

        searchField.hint = context.getString(R.string.emoji_search_hint)
        searchField.maxLines = 1
        searchField.isSingleLine = true
        searchField.textSize = 14f
        searchField.typeface = ShadeFonts.family(context)
        searchField.setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_search, 0, 0, 0)
        searchField.compoundDrawablePadding = dp(8f)
        searchField.setPadding(dp(10f), dp(8f), dp(10f), dp(8f))
        // The real keyboard is drawn below the header; this field must never ask
        // the system for another IME.
        searchField.showSoftInputOnFocus = false
        searchField.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                applySearch(s?.toString().orEmpty())
            }
        })
        searchField.setOnClickListener { enterSearch() }
        // Some taps only grant focus (e.g. the first tap after the panel opens, or when the
        // click is consumed by cursor placement). Entering search on focus as well guarantees
        // the keyboard appears on the FIRST tap, never the second.
        searchField.setOnFocusChangeListener { _, hasFocus ->
            if (hasFocus) enterSearch()
        }
        // Hardware enter closes the search and returns to the emoji grid.
        searchField.setOnEditorActionListener { _, _, _ -> exitSearch(); true }

        searchClear.text = "✕"
        searchClear.textSize = 16f
        searchClear.typeface = ShadeFonts.family(context)
        searchClear.gravity = Gravity.CENTER
        searchClear.setPadding(dp(10f), 0, dp(10f), 0)
        searchClear.visibility = GONE
        searchClear.setOnClickListener { exitSearch() }

        // Back button on the left of the search field, mirroring the GIF panel's:
        // closes the emoji panel and returns to the keyboard.
        backBtn.text = "←"
        backBtn.textSize = 18f
        backBtn.gravity = Gravity.CENTER
        backBtn.contentDescription = context.getString(R.string.emoji_close)
        backBtn.setOnClickListener { onBack() }

        val searchRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10f), dp(6f), dp(10f), dp(8f))
            // Tapping the row around the field (padding, margins) must behave exactly like
            // tapping the field itself — one tap, keyboard up.
            setOnClickListener { enterSearch() }
        }
        searchRow.addView(backBtn, LayoutParams(dp(40f), dp(40f)))
        searchRow.addView(searchField, LayoutParams(0, dp(40f), 1f))
        searchRow.addView(searchClear, LayoutParams(dp(40f), LayoutParams.MATCH_PARENT))
        header.addView(searchRow, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    private fun buildEmojiList() {
        val layoutManager = GridLayoutManager(context, EMOJI_COLUMNS)
        layoutManager.spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
            override fun getSpanSize(position: Int): Int {
                if (position >= unifiedItems.size) return 1
                return when (unifiedItems[position]) {
                    is ListItem.HeaderItem -> SPAN_HEADER
                    is ListItem.EmojiItem -> 1
                }
            }
        }
        emojiList.layoutManager = layoutManager
        emojiList.adapter = unifiedAdapter
        emojiList.setHasFixedSize(true)
        addView(emojiList, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
    }

    private fun buildBottomBar() {
        bar.orientation = HORIZONTAL
        bar.gravity = Gravity.CENTER_VERTICAL
        abc.text = context.getString(R.string.abc)
        abc.gravity = Gravity.CENTER
        abc.textSize = 14f
        abc.typeface = ShadeFonts.family(context)
        abc.setOnClickListener { onBack() }
        bar.addView(abc, LayoutParams(dp(56f), LayoutParams.MATCH_PARENT))

        // Recent tab (index 0)
        val recentTab = TextView(context).apply {
            text = recentIcon
            textSize = 17f
            typeface = ShadeFonts.family(context)
            gravity = Gravity.CENTER
            setOnClickListener { scrollToCategory(0) }
        }
        tabs.add(recentTab)
        bar.addView(recentTab, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))

        // Category tabs (index 1+)
        categories.forEachIndexed { i, cat ->
            val t = TextView(context).apply {
                text = cat.icon
                textSize = 17f
                typeface = ShadeFonts.family(context)
                gravity = Gravity.CENTER
                setOnClickListener { scrollToCategory(i + 1) }
            }
            tabs.add(t)
            bar.addView(t, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        }

        del.setImageResource(R.drawable.ic_backspace)
        del.setPadding(dp(14f), dp(10f), dp(14f), dp(10f))
        del.setOnClickListener { onDelete() }
        bar.addView(del, LayoutParams(dp(56f), LayoutParams.MATCH_PARENT))
        addView(bar, LayoutParams(LayoutParams.MATCH_PARENT, dp(44f)))
    }

    private fun rebuildUnifiedList() {
        unifiedItems = buildUnifiedList()
        unifiedAdapter.notifyDataSetChanged()
    }

    /** Scroll the unified list to a section by index (0=Recent, 1+=categories). */
    private fun scrollToCategory(catIndex: Int) {
        selected = catIndex
        // Find the header position for this section
        var headerPos = -1
        var currentCat = 0
        for (i in unifiedItems.indices) {
            if (unifiedItems[i] is ListItem.HeaderItem) {
                if (currentCat == catIndex) {
                    headerPos = i
                    break
                }
                currentCat++
            }
        }
        if (headerPos >= 0) {
            emojiList.smoothScrollToPosition(headerPos)
        }
        paintTabs()
    }

    // ── Search mode ───────────────────────────────────────────────────────

    private fun enterSearch() {
        if (searchMode) return
        searchMode = true
        searchClear.visibility = VISIBLE
        searchField.requestFocus()
        onSearchModeChanged?.invoke(true)
    }

    fun exitSearch() {
        if (!searchMode) return
        searchMode = false
        searchField.setText("")
        searchField.clearFocus()
        searchClear.visibility = GONE
        searchResults = emptyList()
        rebuildResultsRow()
        hideResultsBar()
        onSearchModeChanged?.invoke(false)
    }

    /**
     * Clears search state without firing [onSearchModeChanged] — used when the
     * panel is closed or re-opened, where the service sets visibilities itself.
     */
    fun resetSearch() {
        searchMode = false
        searchField.setText("")
        searchField.clearFocus()
        searchClear.visibility = GONE
        searchResults = emptyList()
        rebuildResultsRow()
        hideResultsBar()
    }

    /** Hides the results bar, reporting the flip so the service can restore the fixed strip slot. */
    private fun hideResultsBar() {
        if (resultsBar.visibility != GONE) {
            resultsBar.visibility = GONE
            onResultsBarVisibilityChanged?.invoke(false)
        }
    }

    /** Routes keyboard input into the query (called by ShadeService while searching). */
    fun typeIntoSearch(text: String) {
        searchField.append(text)
        searchField.setSelection(searchField.text.length)
    }

    /** Removes the last query character (backspace key routing while searching). */
    fun searchBackspace() {
        val s = searchField.text.toString()
        if (s.isNotEmpty()) {
            // Code-point safe: never cut a surrogate pair (an emoji pasted into
            // the query) in half — same treatment as GifController.backspace().
            val cut = s.offsetByCodePoints(s.length, -1)
            searchField.setText(s.substring(0, cut))
            searchField.setSelection(searchField.text.length)
        }
    }

    private fun applySearch(query: String) {
        val results = if (searchMode) {
            EmojiSearch.search(query, keywordMap, SEARCH_RESULTS_LIMIT, relatedMap, synonymMap)
        } else {
            emptyList()
        }
        searchResults = results
        rebuildResultsRow()
        // The results bar opens up only for showing emoji results. The visibility flip is
        // reported so the service can give the bar real space above the keyboard
        // (ShadeService.syncStripSlotHeight) instead of letting it clip into the strip slot.
        val showResults = searchMode && results.isNotEmpty()
        if ((resultsBar.visibility == VISIBLE) != showResults) {
            resultsBar.visibility = if (showResults) VISIBLE else GONE
            onResultsBarVisibilityChanged?.invoke(showResults)
        }
    }

    // ── Results bar ───────────────────────────────────────────────────────

    private var searchResults: List<String> = emptyList()

    private fun rebuildResultsRow() {
        resultsRow.removeAllViews()
        for (emoji in searchResults) {
            val tv = TextView(context).apply {
                text = displayEmoji(emoji)
                textSize = 26f
                gravity = Gravity.CENTER
                typeface = ShadeFonts.emoji(context)
                setPadding(dp(12f), 0, dp(12f), 0)
                setOnClickListener {
                    recordRecent(emoji)
                    onEmoji(emoji)
                }
            }
            resultsRow.addView(
                tv,
                LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT)
            )
        }
    }

    // ── Recent ────────────────────────────────────────────────────────────

    private fun loadRecent(): MutableList<String> {
        val set = recentPrefs.getStringSet("items", emptySet()) ?: return mutableListOf()
        val order = recentPrefs.getString("order", "").orEmpty()
            .split('\n').filter { it.isNotEmpty() }
        val ordered = order.filter { set.contains(it) }.toMutableList()
        for (e in set) if (e !in ordered) ordered.add(e)
        while (ordered.size > MAX_RECENT) ordered.removeAt(ordered.size - 1)
        return ordered
    }

    /**
     * Moves [emoji] to the front of the Recent section and persists it. Called on
     * every tap — from the results bar, the grid or the skin-tone popup — so the
     * recently used emojis at the top of the list update in real time.
     */
    fun recordRecent(emoji: String) {
        if (emoji.isBlank()) return
        val anchor = (emojiList.layoutManager as? GridLayoutManager)?.findFirstVisibleItemPosition() ?: -1
        val oldIndex = unifiedItems.indexOfFirst { it is ListItem.EmojiItem && it.emoji == emoji }
        val wasInRecents = recent.contains(emoji)

        recent.removeAll { it == emoji }
        recent.add(0, emoji)
        while (recent.size > MAX_RECENT) recent.removeAt(recent.size - 1)
        recentPrefs.edit()
            .putStringSet("items", recent.toSet())
            .putString("order", recent.joinToString("\n"))
            .apply()

        // Always rebuild — even while the grid is hidden behind the keyboard — so
        // the recents section is current the moment the user leaves search mode.
        rebuildUnifiedList()

        // Keep the viewport stable: moving the tapped emoji to the front of the
        // recents section shifts the rows between it and the top by one. When the
        // recents header is on screen (anchor 0) we stay put so the real-time
        // update is visible.
        if (anchor > 0) {
            val shift = when {
                !wasInRecents -> 1
                oldIndex > anchor -> 1
                else -> 0
            }
            emojiList.scrollToPosition((anchor + shift).coerceAtMost(unifiedItems.size - 1))
        }
    }

    // ── Keyword map loading ────────────────────────────────────────────────

    private fun loadKeywordMap(): Map<String, List<String>> {
        val map = LinkedHashMap<String, MutableList<String>>()
        // Load order = search priority: curated tables first, then the generated
        // CLDR-name catalog, then "shortcuts" last so curated keywords keep their
        // priority and shorthand entries only extend the map.
        for (tag in listOf("en", "hi", "concepts", "catalog", "shortcuts")) {
            com.shade.keyboard.engine.AssetTsv.use(
                context, "emoji/emoji_keywords_${tag}.tsv", "EmojiPanel", Unit
            ) { lines ->
                for (line in lines) {
                    val parts = line.split('\t')
                    if (parts.size < 2) continue
                    val keyword = parts[0].trim().lowercase()
                    val emoji = parts[1].trim()
                    if (keyword.isNotEmpty() && emoji.isNotEmpty()) {
                        map.getOrPut(keyword) { mutableListOf() }.add(emoji)
                    }
                }
            }
        }
        return map
    }

    private fun loadRelatedMap(): Map<String, List<String>> =
        com.shade.keyboard.engine.AssetTsv.use(
            context, "emoji/emoji_related.tsv", "EmojiPanel", emptyMap()
        ) { lines -> EmojiSearch.parseRelatedTsv(lines) }

    private fun loadSynonymMap(): Map<String, List<String>> =
        com.shade.keyboard.engine.AssetTsv.use(
            context, "emoji/emoji_synonyms.tsv", "EmojiPanel", emptyMap()
        ) { lines -> EmojiSearch.parseSynonymTsv(lines) }

    // ── Public API ────────────────────────────────────────────────────────

    fun setTheme(t: KbTheme) {
        theme = t
        setBackgroundColor(t.bg)
        header.setBackgroundColor(t.bg)
        searchField.setTextColor(t.text)
        searchField.setHintTextColor(t.hint)
        searchField.background = GradientDrawable().apply {
            cornerRadius = dp(12f).toFloat()
            setColor(t.keyFn)
        }
        TextViewCompat.setCompoundDrawableTintList(searchField, ColorStateList.valueOf(t.hint))
        searchClear.setTextColor(t.hint)
        backBtn.setTextColor(t.text)
        abc.setTextColor(t.text)
        del.setColorFilter(t.text)
        paintTabs()
        unifiedAdapter.notifyDataSetChanged()
    }

    fun onShow() {
        resetSearch()
        rebuildUnifiedList()
        emojiList.scrollToPosition(0)
    }

    private fun paintTabs() {
        tabs.forEachIndexed { i, t ->
            t.background = if (i == selected) GradientDrawable().apply {
                cornerRadius = dp(10f).toFloat()
                setColor(theme.keyFn)
            } else null
        }
    }

    // ── Skin tone popup ───────────────────────────────────────────────────

    // Interceptor only watches for touches outside the popup to dismiss it.
    // Returns false when the font has no renderable tone variants for [base] —
    // the long-press then counts as unhandled (no empty/box-only popup).
    private val toneProbe = Paint()

    @SuppressLint("ClickableViewAccessibility")
    private fun showSkinTonePopup(anchor: View, base: String): Boolean {
        toneProbe.typeface = ShadeFonts.emoji(context)
        val tones = skinTones.map { base + it }
            .filter { PaintCompat.hasGlyph(toneProbe, it) }
        if (tones.isEmpty()) return false
        val variants = listOf(base) + tones
        val container = LinearLayout(context).apply {
            orientation = HORIZONTAL
            setPadding(dp(8f), dp(6f), dp(8f), dp(6f))
            background = GradientDrawable().apply {
                cornerRadius = dp(12f).toFloat()
                setColor(theme.keyFn)
            }
        }
        val popup = PopupWindow(container, ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT, false)
        popup.isOutsideTouchable = true
        popup.isFocusable = false
        popup.elevation = dp(6f).toFloat()
        popup.setTouchInterceptor { _, event ->
            if (event.action == MotionEvent.ACTION_OUTSIDE) {
                popup.dismiss()
                true
            } else false
        }
        variants.forEach { variant ->
            val tv = TextView(context).apply {
                text = displayEmoji(variant)
                textSize = 24f
                gravity = Gravity.CENTER
                typeface = ShadeFonts.emoji(context)
                setPadding(dp(12f), dp(6f), dp(12f), dp(6f))
                setOnClickListener {
                    recordRecent(variant)
                    onEmoji(variant)
                    popup.dismiss()
                }
            }
            container.addView(tv)
        }
        popup.showAsDropDown(anchor, 0, -anchor.height)
        return true
    }
}
