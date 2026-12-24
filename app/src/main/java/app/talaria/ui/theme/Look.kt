package app.talaria.ui.theme

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonPrimitive

/** Settings → Colours: light or dark, and which look for each. */
@Serializable(with = LookAsText::class)
data class Look(val mode: Mode = Mode.System, val dark: Palette = Palettes.dark[0], val light: Palette = Palettes.light[0]) {
    enum class Mode { System, Light, Dark }

    fun isDark(phoneDark: Boolean) = when (mode) { Mode.System -> phoneDark; Mode.Light -> false; Mode.Dark -> true }
    fun palette(phoneDark: Boolean) = if (isDark(phoneDark)) dark else light
}

/**
 * "System|Night Gold|Marble". Anything else in storage, whatever it is, reads as the default and never fails: the app lock
 * is kept in the same record.
 */
internal object LookAsText : KSerializer<Look> {
    override val descriptor = PrimitiveSerialDescriptor("app.talaria.Look", PrimitiveKind.STRING)
    override fun serialize(encoder: Encoder, value: Look) = encoder.encodeString(listOf(value.mode.name, value.dark.name, value.light.name).joinToString("|"))
    override fun deserialize(decoder: Decoder): Look {
        val words = ((decoder as JsonDecoder).decodeJsonElement() as? JsonPrimitive)?.content.orEmpty().split('|')
        val d = Look()
        return Look(
            Look.Mode.entries.firstOrNull { it.name == words[0] } ?: d.mode,
            Palettes.dark.firstOrNull { it.name == words.getOrNull(1) } ?: d.dark,
            Palettes.light.firstOrNull { it.name == words.getOrNull(2) } ?: d.light,
        )
    }
}
