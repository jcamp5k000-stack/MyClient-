package dev.myclient.core

/** Item ids the menu can offer: the ones you touched most recently, then whatever is in your inventory. */
object ItemSeen {
    private val touched = LinkedHashSet<String>()

    @Synchronized fun add(id: String) {
        touched.remove(id)
        touched.add(id)
        while (touched.size > 20) touched.remove(touched.first())
    }

    @Synchronized fun recent(): List<String> = touched.toList().asReversed()

    fun choices(): List<String> {
        val held = ((0..35).map { Inv.idOf(Inv.item(it)) } + Inv.idOf(Inv.offhand))
            .filter { it.isNotEmpty() && it != "minecraft:air" }
        return (recent() + held).distinct()
    }
}
