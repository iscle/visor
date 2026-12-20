package com.macedonga.visor.domain.model.settings

/** A phone app that can reach the glasses, with its name and an icon of the screen's kind. */
class PhoneApp<I>(val pkg: String, val name: String, val icon: I?)
