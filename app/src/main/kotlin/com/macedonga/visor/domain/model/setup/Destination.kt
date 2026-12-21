package com.macedonga.visor.domain.model.setup

/**
 * A place in the app that a notification, the widget, the tile or a launcher shortcut opens, by its [extra].
 * res/xml/shortcuts.xml names some of them too.
 */
enum class Destination(val extra: String) {
    GALLERY("gallery"),
    LIVE("live"),
    META_AI("metaai"),
    ACCOUNTS("accounts"),
    REMINDERS("reminders"),
    /** The new version's page, in the browser. */
    UPDATE("update");

    companion object {
        fun of(extra: String?): Destination? = entries.find { it.extra == extra }
    }
}
