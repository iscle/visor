package com.macedonga.visor.domain.model.backup

/** Wrong passphrase or tampered ciphertext when opening an encrypted backup. */
class WrongPassphraseException(cause: Throwable? = null) : Exception("wrong passphrase or damaged backup", cause)

/** The encrypted backup envelope is malformed or uses unsupported parameters. */
class InvalidBackupException(message: String, cause: Throwable? = null) : Exception(message, cause)
