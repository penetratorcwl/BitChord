package com.music.bitchord.data

import android.content.Context
import android.content.SharedPreferences
import com.music.bitchord.data.model.HomeShelf
import com.music.bitchord.data.model.LibraryPage
import com.music.bitchord.data.model.ShelfItem
import com.music.bitchord.data.model.ShelfLayout
import com.music.bitchord.data.model.Song
import org.json.JSONArray
import org.json.JSONObject

/**
 * The last library page YouTube served, kept on disk per listener.
 *
 * The Library tab is a page of cards, and the "Liked Music" card lives on the
 * playlists shelf. That shelf used to be dropped whenever its request came back
 * empty — and an empty answer is also what a failed request produces — so a
 * cold start with a flaky connection showed a library with the playlists (and
 * Liked Music with them) simply missing. A failed refresh then replaced the
 * whole tab with an error, taking the cards away again.
 *
 * This is the page that was on screen last time, so the tab has something
 * truthful to draw before the network answers, and a failed refresh keeps it
 * instead of blanking it. It is a placeholder, not a cache: the next successful
 * fetch replaces it.
 *
 * Only what the page draws is stored — the shelf cards and Liked Music's ids.
 * The liked rows are not shown anywhere on the Library tab (see LibraryScreen);
 * their ids are what the rest of the app reads a rating from, and those are
 * carried here so hearts are right before the sync finishes. [LikedStore] holds
 * the complete set for libraries larger than one page.
 */
object LibrarySnapshot {
    private const val PREFS = "bitchord_library_snapshot"

    /** Enough for the shelves the tab shows; "Show all" refetches anyway. */
    private const val MAX_ITEMS_PER_SHELF = 100

    private var prefs: SharedPreferences? = null

    fun init(context: Context) {
        prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    }

    fun save(key: String, page: LibraryPage) {
        val store = prefs ?: return
        if (page.isEmpty) return
        val json = JSONObject().apply {
            put("liked", JSONArray(page.likedSongs.map { it.videoId }))
            put("shelves", JSONArray(page.shelves.map { shelfToJson(it) }))
        }
        store.edit().putString(key, json.toString()).apply()
    }

    fun load(key: String): LibraryPage? {
        val raw = prefs?.getString(key, null) ?: return null
        return runCatching {
            val json = JSONObject(raw)
            val liked = json.optJSONArray("liked").strings().map { videoId ->
                // Only the id matters here: the tab does not draw these rows,
                // and LikeState reads the rating off the id.
                Song(videoId = videoId, title = "", artist = "", thumbnailUrl = null)
            }
            val shelves = json.optJSONArray("shelves").objects().mapNotNull { shelfFromJson(it) }
            LibraryPage(likedSongs = liked, librarySongs = emptyList(), shelves = shelves)
        }.getOrNull()?.takeIf { !it.isEmpty }
    }

    fun clear(key: String) {
        prefs?.edit()?.remove(key)?.apply()
    }

    private fun shelfToJson(shelf: HomeShelf): JSONObject = JSONObject().apply {
        put("title", shelf.title)
        put("subtitle", shelf.subtitle)
        put("layout", shelf.layout.name)
        put("moreBrowseId", shelf.moreBrowseId)
        put("moreParams", shelf.moreParams)
        put("items", JSONArray(shelf.items.take(MAX_ITEMS_PER_SHELF).map { itemToJson(it) }))
    }

    private fun shelfFromJson(json: JSONObject): HomeShelf? {
        val title = json.optString("title").takeIf { it.isNotEmpty() } ?: return null
        return HomeShelf(
            title = title,
            items = json.optJSONArray("items").objects().mapNotNull { itemFromJson(it) },
            subtitle = json.optString("subtitle"),
            moreBrowseId = json.stringOrNull("moreBrowseId"),
            moreParams = json.stringOrNull("moreParams"),
            layout = runCatching { ShelfLayout.valueOf(json.optString("layout")) }
                .getOrDefault(ShelfLayout.CARDS),
        )
    }

    private fun itemToJson(item: ShelfItem): JSONObject = JSONObject().apply {
        put("title", item.title)
        put("subtitle", item.subtitle)
        put("thumbnailUrl", item.thumbnailUrl)
        put("videoId", item.videoId)
        put("browseId", item.browseId)
        put("isVideo", item.isVideo)
    }

    private fun itemFromJson(json: JSONObject): ShelfItem? {
        val title = json.optString("title")
        val browseId = json.stringOrNull("browseId")
        val videoId = json.stringOrNull("videoId")
        if (title.isEmpty() && browseId == null && videoId == null) return null
        return ShelfItem(
            title = title,
            subtitle = json.optString("subtitle"),
            thumbnailUrl = json.stringOrNull("thumbnailUrl"),
            videoId = videoId,
            browseId = browseId,
            isVideo = json.optBoolean("isVideo"),
        )
    }
}

private fun JSONObject.stringOrNull(name: String): String? =
    if (has(name) && !isNull(name)) optString(name).takeIf { it.isNotEmpty() } else null

private fun JSONArray?.strings(): List<String> {
    if (this == null) return emptyList()
    return (0 until length()).mapNotNull { runCatching { optString(it) }.getOrNull() }
        .filter { it.isNotEmpty() }
}

private fun JSONArray?.objects(): List<JSONObject> {
    if (this == null) return emptyList()
    return (0 until length()).mapNotNull { runCatching { optJSONObject(it) }.getOrNull() }
}
