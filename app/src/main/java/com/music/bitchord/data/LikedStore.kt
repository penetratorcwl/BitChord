package com.music.bitchord.data

import android.content.Context
import android.content.SharedPreferences
import com.music.bitchord.auth.AuthStore
import com.music.bitchord.data.model.LikeStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * The account's liked video ids, kept on disk so a restart does not forget them.
 *
 * [LikeState] is deliberately a session map: it is what the player and the
 * notification paint from, and it wins over the library so an optimistic tap
 * is never undone by a refresh. But it dies with the process, and the library
 * only seeds Liked Music's first page — so after a restart every like past that
 * page read as "not liked" until the continuation sync happened to finish. On a
 * large collection, or one where a page fails, that was most of them.
 *
 * This is the missing half: the same ids, per listener, on disk. It is seeded
 * into [LikeState] at startup, before the first screen is drawn, and every
 * rating change is written back. Nothing here is authoritative — a completed
 * sync from YouTube still adds what the store did not know — it only means the
 * app never starts from zero.
 *
 * The key is `accountId:profileId`, because a brand channel has its own library
 * and its own likes; sharing one set would show one channel the other's hearts.
 */
object LikedStore {
    private const val PREFS = "bitchord_liked_ids"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()

    private var prefs: SharedPreferences? = null
    private var key: String? = null
    private var lastSeen: Map<String, LikeStatus> = emptyMap()

    /**
     * Opens the store and seeds the listener who was signed in at launch.
     *
     * Called from [com.music.bitchord.BitChordApplication.onCreate] after
     * [AuthStore], so the active account is already known and the ids are in
     * [LikeState] before any screen or the playback service can ask.
     */
    fun init(context: Context, authStore: AuthStore) {
        prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        bind(authStore.activeAccountId, authStore.activeProfileId)
        scope.launch {
            LikeState.overrides.collect { persist(it) }
        }
    }

    /**
     * Switches to [accountId]/[profileId]'s set and seeds what it already knew.
     *
     * The caller must have cleared [LikeState] first when the identity actually
     * changes (see MainViewModel's `clearListenerState`), otherwise the old
     * listener's overrides would still be in the map and get written under the
     * new key.
     */
    fun bind(accountId: String?, profileId: String?) {
        synchronized(lock) {
            val next = accountId?.let { "$it:${profileId.orEmpty()}" }
            if (next != key) {
                key = next
                lastSeen = emptyMap()
            }
            // Always seed, not only on a key change: a re-authentication of the
            // same listener clears LikeState and then binds the same key.
            val cached = next?.let { prefs?.getStringSet(it, null) }?.toHashSet() ?: return
            if (cached.isNotEmpty()) LikeState.seedLiked(cached)
        }
    }

    /**
     * Writes what changed since the last emission.
     *
     * A cleared map is ignored on purpose: [LikeState.clear] is a sign-out or a
     * listener switch, not the listener unliking every song. An empty set on
     * disk means "never seen this account", which is the honest answer until
     * the next sync.
     */
    private fun persist(overrides: Map<String, LikeStatus>) = synchronized(lock) {
        val store = prefs ?: return
        val storeKey = key ?: return
        if (overrides.isEmpty()) {
            lastSeen = emptyMap()
            return
        }
        val changed = overrides.filter { (videoId, status) -> lastSeen[videoId] != status }
        if (changed.isEmpty()) return
        val current = store.getStringSet(storeKey, null)?.toMutableSet() ?: mutableSetOf()
        var dirty = false
        changed.forEach { (videoId, status) ->
            dirty = if (status == LikeStatus.LIKE) {
                current.add(videoId) or dirty
            } else {
                current.remove(videoId) or dirty
            }
        }
        if (dirty) store.edit().putStringSet(storeKey, current).apply()
        lastSeen = overrides
    }
}
