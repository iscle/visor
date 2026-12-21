package com.macedonga.visor

import com.macedonga.visor.di.CoroutineScopes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/** Scopes for a class a test builds by hand, on the dispatchers the app uses, under a root of their own. */
fun testScopes(): CoroutineScopes = CoroutineScopes(CoroutineScope(SupervisorJob()), Dispatchers.IO, Dispatchers.Default, Dispatchers.Main)
