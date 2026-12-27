package com.crowncheats.app.core

enum class ActionKind { TAP, SWIPE, WAIT }

data class Decision(
    val kind: ActionKind,
    val x: Int = 0,
    val y: Int = 0,
    val x2: Int = 0,
    val y2: Int = 0,
    val objective: String,
    val confidence: Float,
    val context: String = "",
    val action: Int = -1,
    val learn: Boolean = false,
    val label: String = "",
    val nextCandidates: List<Int> = emptyList(),
)

/**
 * Game-specific policy. A [GameProfile] supplies the vocabulary of the game's screens
 * (button words, words that must never be tapped); the controller turns perception into actions.
 * Add a new profile for a particular game by registering it in [GameProfiles].
 */
data class GameProfile(
    val id: String,
    val startWords: List<String> = listOf("tap to start", "tap to play", "start", "play", "new game", "continue", "next level"),
    val victoryWords: List<String> = listOf("next level", "next", "continue", "tap to continue", "ok"),
    val gameOverWords: List<String> = listOf("try again", "retry", "play again", "restart", "tap to retry", "tap to play", "tap to restart"),
    val pausedWords: List<String> = listOf("resume", "continue", "play"),
    val neverTap: List<String> = listOf(
        "watch", "ad", "ads", "free", "reward", "claim", "revive", "x2", "x3", "double", "buy", "shop",
        "purchase", "install", "download", "remove", "no ads", "rate", "$", "gems", "coins", "offer", "sale",
    ),
)

object GameProfiles {
    private val custom = HashMap<String, GameProfile>()
    fun register(p: GameProfile) { custom[p.id] = p }
    fun forGame(pkg: String): GameProfile = custom[pkg] ?: GameProfile(pkg)
}

class AIController(private val learning: LearningEngine, private val helix: HelixPlayer) {
    companion object {
        const val COLS = 6
        const val ROWS = 10
        const val SWIPE_BASE = COLS * ROWS // 60..63: left, right, up, down
    }

    fun isHelixGame(label: String) = label.lowercase().let { it.contains("crown crush") || it.contains("helix") }

    fun decide(p: Perception, game: String, label: String = "", helixTap: Boolean = false): Decision {
        val profile = GameProfiles.forGame(game)
        return when (p.screen) {
            ScreenState.MENU -> button(p, profile, profile.startWords, "Press the start button")
            ScreenState.VICTORY -> button(p, profile, profile.victoryWords, "Advance to the next level")
            ScreenState.GAME_OVER -> button(p, profile, profile.gameOverWords, "Restart after game over")
            ScreenState.PAUSED -> button(p, profile, profile.pausedWords, "Resume the game")
            ScreenState.GAMEPLAY -> if (isHelixGame(label)) helix.decide(p, helixTap) else play(p, profile, game)
            ScreenState.LOADING -> wait("Waiting for loading to finish")
            ScreenState.AD -> wait("Advertisement active - not playing")
            ScreenState.NOT_ACTIVE -> wait("Waiting for the game to be in the foreground")
            ScreenState.UNKNOWN -> wait("Unknown screen - observing")
        }
    }

    private fun wait(obj: String) = Decision(ActionKind.WAIT, objective = obj, confidence = 0.5f)

    private fun isForbidden(text: String, profile: GameProfile): Boolean {
        val words = text.lowercase().split(Regex("[^a-z0-9$]+")).filter { it.isNotEmpty() }
        return profile.neverTap.any { n -> n in words || (n == "$" && text.contains("$")) }
    }

    private fun button(p: Perception, profile: GameProfile, words: List<String>, obj: String): Decision {
        for (w in words) {
            val rx = Regex("(^|\\W)" + Regex.escape(w) + "(\\W|$)")
            val hit = p.texts
                .filter { it.text.length <= 28 && rx.containsMatchIn(it.text.lowercase()) && !isForbidden(it.text, profile) }
                .minByOrNull { it.text.length }
            if (hit != null) {
                return Decision(
                    ActionKind.TAP, hit.box.cx, hit.box.cy, objective = "$obj ('${hit.text}')",
                    confidence = 0.85f, label = hit.text,
                )
            }
        }
        return wait("$obj - no matching button visible")
    }

    private fun cellOf(x: Int, y: Int, w: Int, h: Int): Int {
        val c = (x * COLS / w).coerceIn(0, COLS - 1)
        val r = (y * ROWS / h).coerceIn(0, ROWS - 1)
        return r * COLS + c
    }

    private fun play(p: Perception, profile: GameProfile, game: String): Decision {
        learning.load(game)
        val w = p.frame.width
        val h = p.frame.height
        val avoid = p.texts.filter { isForbidden(it.text, profile) }.map { it.box }.toMutableList()
        p.glyphs.forEach { avoid.add(it.box) }
        fun safe(x: Int, y: Int) = avoid.none { it.overlaps(Box(x - 4, y - 4, x + 4, y + 4), 8) }

        val objs = p.objects.filter { safe(it.box.cx, it.box.cy) }
        val objectCells = LinkedHashMap<Int, DetectedObject>()
        objs.forEach { objectCells.putIfAbsent(cellOf(it.box.cx, it.box.cy, w, h), it) }

        val context = "G|objs=${minOf(objs.size, 4)}"
        val candidates = ArrayList<Int>()
        if (objectCells.isNotEmpty()) {
            candidates.addAll(objectCells.keys)
        } else {
            // No recognised objects: explore the inner play area, away from screen-edge UI.
            for (r in 1 until ROWS - 1) for (c in 0 until COLS) {
                val x = (c * 2 + 1) * w / (COLS * 2)
                val y = (r * 2 + 1) * h / (ROWS * 2)
                if (safe(x, y)) candidates.add(r * COLS + c)
            }
        }
        candidates.addAll(SWIPE_BASE until SWIPE_BASE + 4)

        val (action, conf) = learning.choose(context, candidates)
        val cx = w / 2
        val cy = h / 2
        return when {
            action >= SWIPE_BASE -> {
                val dx = w / 3
                val dy = h / 4
                val (x2, y2) = when (action - SWIPE_BASE) {
                    0 -> cx - dx to cy
                    1 -> cx + dx to cy
                    2 -> cx to cy - dy
                    else -> cx to cy + dy
                }
                val name = listOf("left", "right", "up", "down")[action - SWIPE_BASE]
                Decision(ActionKind.SWIPE, cx, cy, x2, y2, "Swipe $name (learned policy)", conf, context, action, true, "swipe $name", candidates)
            }
            else -> {
                val obj = objectCells[action]
                val x = obj?.box?.cx ?: ((action % COLS) * 2 + 1) * w / (COLS * 2)
                val y = obj?.box?.cy ?: ((action / COLS) * 2 + 1) * h / (ROWS * 2)
                val what = obj?.label ?: "play area"
                Decision(ActionKind.TAP, x, y, objective = "Tap $what (learned policy)", confidence = conf, context = context, action = action, learn = true, label = what, nextCandidates = candidates)
            }
        }
    }
}
