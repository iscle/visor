package com.macedonga.visor.domain.model.apps

/** A web app on the glasses: its partner_app_settings key, title, page and icon. */
data class WebApp(val key: String, val name: String, val url: String, val icon: String = "")

enum class AddResult { ADDED, EXISTS, NOT_HTTPS, FULL, NOT_CONNECTED, UNREADABLE }
