package dev.myclient.core

import java.io.StringReader
import java.io.StringWriter
import java.util.Properties

/**
 * Many property sets in ONE text file, so a whole backup (current settings, every named config, GUI look, floating
 * buttons) can be saved to a single file and read back after a reinstall.
 *
 *   #MyClient backup v1
 *   @@current
 *   Esp.enabled=true
 *   @@config:pvp
 *   KillAura.range=3
 */
object ConfigBundle {

    const val HEADER = "#MyClient backup v1"

    fun write(sections: Map<String, Properties>): String {
        val sb = StringBuilder(HEADER).append('\n')
        for ((title, props) in sections) {
            sb.append("@@").append(title).append('\n')
            val w = StringWriter()
            props.store(w, null)
            for (line in w.toString().lines()) {
                if (line.isEmpty() || line.startsWith("#")) continue   // store() adds a date comment
                sb.append(line).append('\n')
            }
        }
        return sb.toString()
    }

    fun read(text: String): LinkedHashMap<String, Properties> {
        val out = LinkedHashMap<String, Properties>()
        var title: String? = null
        val buf = StringBuilder()
        fun flush() {
            val t = title ?: return
            out[t] = Properties().apply { load(StringReader(buf.toString())) }
            buf.setLength(0)
        }
        for (raw in text.lines()) {
            val line = raw.trimEnd('\r')
            if (line.startsWith("@@")) { flush(); title = line.substring(2).trim(); continue }
            if (title != null) buf.append(line).append('\n')
        }
        flush()
        return out
    }

    fun isBundle(text: String) = text.trimStart().startsWith(HEADER)
}
