package dev.myclient.core.modules

import dev.myclient.core.Category
import dev.myclient.core.Module

/** Only the switch: the pressing is done by the app's accessibility service (AutoMineService). */
class AutoMine : Module("AutoMine", Category.PLAYER) {

    /** Never starts by itself when the app launches. */
    override val persistEnabled get() = false

    override fun status(): List<String> = listOf(
        "First time: Android Settings > Accessibility > Onyx Auto Mine > On.",
        "Then close this menu and aim at a block. It holds the middle of the screen.",
    )
}
