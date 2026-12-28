package com.tinyime.android.ui

import android.content.SharedPreferences

data class EmojiCategory(val id: String, val icon: String, val emojis: List<String>)

/**
 * 7-category Unicode Emoji catalog with SharedPreferences-persisted recent history.
 */
class EmojiCatalog(private val prefs: SharedPreferences) {
    private val defaultRecent = listOf("😂", "❤️", "😭", "👍", "🙏", "😊", "🔥", "✨", "🤣", "🥰", "😍", "🎉")

    val categories: List<EmojiCategory> = listOf(
        EmojiCategory("recent", "🕒", emptyList()),
        EmojiCategory("smileys", "😀", listOf(
            "😀", "😃", "😄", "😁", "😆", "😅", "🤣", "😂", "🙂", "🙃", "😉", "😊", "😇", "🥰",
            "😍", "🤩", "😘", "😗", "😚", "😋", "😛", "😜", "🤪", "😝", "🤑", "🤗", "🤭", "🤫",
            "🤔", "🤐", "🤨", "😐", "😑", "😶", "😏", "😒", "🙄", "😬", "😔", "😪", "😴", "😭"
        )),
        EmojiCategory("gestures", "👋", listOf(
            "👋", "🤚", "🖐", "✋", "🖖", "👌", "🤌", "🤏", "✌️", "🤞", "🤟", "🤘", "🤙", "👈",
            "👉", "👆", "👇", "☝️", "👍", "👎", "✊", "👊", "👏", "🙌", "👐", "🤲", "🤝", "🙏",
            "💪", "❤️", "🧡", "💛", "💚", "💙", "💜"
        )),
        EmojiCategory("nature", "🐱", listOf(
            "🐶", "🐱", "🐭", "🐹", "🐰", "🦊", "🐻", "🐼", "🐨", "🐯", "🦁", "🐮", "🐷", "🐸",
            "🐵", "🙈", "🙉", "🙊", "🐔", "🐧", "🐦", "🐤", "🦆", "🦉", "🌸", "🌹", "🌺", "🌻",
            "🌞", "🌙", "⭐", "☁️", "⛈️", "❄️", "🌈"
        )),
        EmojiCategory("food", "🍔", listOf(
            "🍎", "🍊", "🍋", "🍌", "🍉", "🍇", "🍓", "🍒", "🍑", "🥭", "🍍", "🥝", "🍅", "🥑",
            "🍞", "🥐", "🧀", "🍗", "🍔", "🍟", "🍕", "🌭", "🌮", "🍜", "🍣", "🍤", "🥟", "🍰",
            "🍦", "🍩", "🍪", "☕", "🧋", "🍺", "🥂"
        )),
        EmojiCategory("activity", "⚽", listOf(
            "⚽", "🏀", "🏈", "⚾", "🎾", "🏐", "🏓", "🏸", "🥊", "🎮", "🎲", "🎯", "🎵", "🎶",
            "🎤", "🎧", "🎬", "🎨", "🚗", "🚕", "✈️", "🚀", "🎁", "🎈", "🎉", "🎊", "🏆", "🥇"
        )),
        EmojiCategory("symbols", "💡", listOf(
            "💡", "🔔", "📌", "📍", "✅", "❌", "⚠️", "❓", "❗", "💯", "🔥", "✨", "⚡", "💥",
            "💢", "💬", "💭", "🕒", "🔍", "🔒", "🔑", "➡️", "⬅️", "⬆️", "⬇️", "🔄", "➕", "➖"
        ))
    )

    fun emojisFor(categoryId: String): List<String> {
        if (categoryId == "recent") {
            val raw = prefs.getString("recent_emojis", "").orEmpty()
            val saved = raw.split(',').filter { it.isNotBlank() }
            return if (saved.isNotEmpty()) saved else defaultRecent
        }
        return categories.firstOrNull { it.id == categoryId }?.emojis.orEmpty()
    }

    fun recordUse(emoji: String) {
        val cur = emojisFor("recent").filter { it != emoji }
        val updated = (listOf(emoji) + cur).take(24)
        prefs.edit().putString("recent_emojis", updated.joinToString(",")).apply()
    }
}
