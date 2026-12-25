package dev.myclient.core.modules

import dev.myclient.core.Category
import dev.myclient.core.Module
import dev.myclient.core.Setting

/** Names that TargetHud and AutoLog ignore. Switch it on and type names separated by commas (or `.set Friends names a, b`). */
class Friends : Module("Friends", Category.PLAYER) {
    private val names = setting(Setting.Text("names", ""))

    init { inst = this }

    companion object {
        @Volatile private var inst: Friends? = null
        fun isFriend(name: String): Boolean {
            val f = inst ?: return false
            if (!f.enabled) return false
            return f.names.value.split(',').any { it.trim().equals(name.trim(), ignoreCase = true) && it.isNotBlank() }
        }
    }

    override fun status(): List<String> = listOf("Friends are ignored by TargetHud and AutoLog.", "Edit the list with: .set Friends names a, b")
}
