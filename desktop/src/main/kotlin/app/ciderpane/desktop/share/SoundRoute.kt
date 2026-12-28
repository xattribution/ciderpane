package app.ciderpane.desktop.share

/**
 * Picks which of this PC's sound outputs to listen to. That is the default one, unless the sound is somewhere else:
 *
 * - Programs such as Wave Link or Voicemeeter give Windows outputs of their own, one for each kind of program, and play
 *   all of them together on the real speakers. What the person hears is only there.
 * - Windows lets each program play on an output of its own, past the default one.
 */
internal class SoundRoute {
    /** One output, as it is at the moment. */
    data class Output(
        val id: String,
        /** The sound card it belongs to, by name. */
        val card: String,
        val isDefault: Boolean,
        /** How loud it is, from 0 to 1. */
        val peak: Float,
        /** The programs that play on it, without their folders and in lower case. */
        val players: Set<String>,
    )

    private val heard = HashMap<String, Long>()
    private var chosen: String? = null

    /** The one to listen to now, or null when there is none. */
    fun choose(outputs: List<Output>, nowMs: Long): String? {
        for (output in outputs) if (output.peak > SILENCE) heard[output.id] = nowMs
        heard.keys.retainAll(outputs.mapTo(HashSet()) { it.id })
        val default = outputs.find { it.isDefault } ?: return outputs.firstOrNull()?.id.also { chosen = it }
        fun quiet(id: String) = heard[id]?.let { nowMs - it } ?: Long.MAX_VALUE
        // A mixer also plays on outputs of its own, such as the microphone it makes. The speakers are another card's.
        val mix = outputs.filter { it.card != default.card && it.players.any(::isMixer) }.minWithOrNull(compareBy({ quiet(it.id) > LONG_MS }, { it.id != chosen }, { quiet(it.id) }))
        val now = chosen
        chosen = when {
            mix != null -> mix.id
            // What was playing elsewhere goes on. A ding on the default output must not cut it.
            now != null && now != default.id && quiet(now) < LONG_MS -> now
            quiet(default.id) < SHORT_MS -> default.id
            else -> outputs.filter { quiet(it.id) < SHORT_MS }.maxByOrNull { it.peak }?.id ?: default.id
        }
        return chosen
    }

    private fun isMixer(player: String) = MIXERS.any(player::startsWith)

    private companion object {
        /** Below what anyone hears. */
        const val SILENCE = 0.00005f
        const val SHORT_MS = 700L
        const val LONG_MS = 3000L
        val MIXERS = listOf("elgato.wavelink", "wavelink", "voicemeeter", "steelseriessonar", "steelseriesgg", "rodecentral", "rode unify", "goxlr", "tc-helicon.goxlr", "beacn")
    }
}
