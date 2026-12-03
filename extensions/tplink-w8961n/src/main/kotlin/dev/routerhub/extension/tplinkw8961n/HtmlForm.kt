package dev.routerhub.extension.tplinkw8961n

import dev.routerhub.api.FirmwareParseException

/**
 * One form of a router page, read the way a browser would send it. The firmware saves a page by
 * posting its whole form back, so a save here sends every field the page holds, with only the changed
 * ones replaced.
 *
 * [fields] are the controls a browser submits, in page order: text and hidden inputs, the checked
 * radio of each group, checked boxes, and the selected option of each list. Buttons and controls
 * marked `disabled` in the HTML are left out, as a browser leaves them out.
 */
internal class HtmlForm(
    val action: String,
    val fields: List<Pair<String, String>>,
    /** The option values of each list, and their labels, for checking a new choice. */
    val options: Map<String, List<Option>>,
    /** Every value of each radio group, checked or not. */
    val radios: Map<String, List<String>>,
) {
    data class Option(val value: String, val label: String)

    /** The value sent for [name], or null when the form doesn't send it. */
    operator fun get(name: String): String? = fields.firstOrNull { it.first == name }?.second

    fun has(name: String) = fields.any { it.first == name }

    /**
     * The fields with [changes] applied: a changed field keeps its place, and a change to a field the
     * form doesn't send is refused rather than added, so we never post something the page can't.
     */
    fun with(changes: Map<String, String>): List<Pair<String, String>> {
        changes.keys.firstOrNull { !has(it) }?.let { throw FirmwareParseException("The router's form has no field $it") }
        return fields.map { (name, value) -> name to (changes[name] ?: value) }
    }

    companion object {
        private val FORM = Regex("""<form\b([^>]*)>([\s\S]*?)</form>""", RegexOption.IGNORE_CASE)
        private val CONTROL = Regex("""<input\b[^>]*>|<select\b([^>]*)>([\s\S]*?)</select>""", RegexOption.IGNORE_CASE)
        private val OPTION = Regex("""<option\b([^>]*)>([^<]*)""", RegexOption.IGNORE_CASE)
        private val ATTRIBUTE = Regex("""([A-Za-z_:][-\w:.]*)(?:\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s>"']+)))?""")

        /** The form called [name] (its `name` attribute) on [html]. */
        fun parse(html: String, name: String): HtmlForm {
            val form = FORM.findAll(html).firstOrNull { attributes(it.groupValues[1])["name"] == name }
                ?: throw FirmwareParseException("The page has no form $name")
            val action = attributes(form.groupValues[1])["action"] ?: throw FirmwareParseException("The form $name has no action")
            val fields = mutableListOf<Pair<String, String>>()
            val options = mutableMapOf<String, List<Option>>()
            val radios = mutableMapOf<String, MutableList<String>>()
            for (control in CONTROL.findAll(form.groupValues[2])) {
                val select = control.groups[1] != null
                val attrs = attributes(if (select) control.groupValues[1] else control.value.drop("<input".length).dropLast(1))
                val field = attrs["name"] ?: continue
                if (select) {
                    val list = OPTION.findAll(control.groupValues[2]).map { option ->
                        val optionAttrs = attributes(option.groupValues[1])
                        val label = decode(option.groupValues[2]).trim()
                        // An option without a value sends its text, as the page's lists mostly do.
                        Triple(Option(optionAttrs["value"] ?: label, label), "selected" in optionAttrs, "disabled" in optionAttrs)
                    }.toList()
                    options[field] = list.map { it.first }
                    if ("disabled" in attrs) continue
                    val chosen = list.firstOrNull { it.second } ?: list.firstOrNull() ?: continue
                    fields += field to chosen.first.value
                    continue
                }
                val type = attrs["type"]?.lowercase() ?: "text"
                val value = attrs["value"]
                if (type == "radio") radios.getOrPut(field) { mutableListOf() } += value.orEmpty()
                if ("disabled" in attrs) continue
                when (type) {
                    "button", "submit", "reset", "image", "file" -> Unit
                    "radio", "checkbox" -> if ("checked" in attrs) fields += field to (value ?: "on")
                    else -> fields += field to value.orEmpty()
                }
            }
            return HtmlForm(action, fields, options, radios)
        }

        /** The attributes of a tag, by lower-case name; a bare attribute like `checked` maps to "". */
        fun attributes(text: String): Map<String, String> = ATTRIBUTE.findAll(text).associate { match ->
            val value = match.groups[2]?.value ?: match.groups[3]?.value ?: match.groups[4]?.value ?: ""
            match.groupValues[1].lowercase() to decode(value)
        }

        private val ENTITY = Regex("""&(#x[0-9a-fA-F]+|#\d+|amp|lt|gt|quot|apos|nbsp);""")

        fun decode(text: String): String = ENTITY.replace(text) { match ->
            val entity = match.groupValues[1]
            when {
                entity.startsWith("#x") -> entity.drop(2).toIntOrNull(16)?.let { String(Character.toChars(it)) } ?: match.value
                entity.startsWith("#") -> entity.drop(1).toIntOrNull()?.let { String(Character.toChars(it)) } ?: match.value
                entity == "amp" -> "&"
                entity == "lt" -> "<"
                entity == "gt" -> ">"
                entity == "quot" -> "\""
                entity == "apos" -> "'"
                else -> " "
            }
        }
    }
}
