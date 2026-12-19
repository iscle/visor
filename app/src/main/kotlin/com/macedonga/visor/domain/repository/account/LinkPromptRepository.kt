package com.macedonga.visor.domain.repository.account

import com.macedonga.visor.domain.model.account.LinkedAccountType
import kotlinx.coroutines.flow.StateFlow

/** The account one of the glasses' apps asked to link. */
interface LinkPromptRepository {
    val asked: StateFlow<LinkedAccountType?>
    fun answered()
}
