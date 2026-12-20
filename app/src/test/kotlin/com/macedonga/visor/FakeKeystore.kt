package com.macedonga.visor

import java.io.InputStream
import java.io.OutputStream
import java.security.*
import java.security.cert.Certificate
import java.security.spec.AlgorithmParameterSpec
import java.util.*
import javax.crypto.*

/** The "AndroidKeyStore" provider Robolectric lacks: AES keys by alias, in memory. */
object FakeKeystore {
    val keys = HashMap<String, SecretKey>()
    /** What the keystore throws instead of a key. Its entries are then null, as Android's are. */
    var trouble: UnrecoverableKeyException? = null
    fun install() {
        trouble = null; keys.clear(); Security.removeProvider("AndroidKeyStore")
        Security.addProvider(object : Provider("AndroidKeyStore", 1.0, "") {
            init { put("KeyStore.AndroidKeyStore", Store::class.java.name); put("KeyGenerator.AES", Gen::class.java.name) }
        })
    }

    class Gen : KeyGeneratorSpi() {
        private var alias = ""
        override fun engineInit(r: SecureRandom?) = Unit
        override fun engineInit(s: Int, r: SecureRandom?) = Unit
        override fun engineInit(p: AlgorithmParameterSpec, r: SecureRandom?) { alias = p.javaClass.getMethod("getKeystoreAlias").invoke(p) as String }
        override fun engineGenerateKey(): SecretKey = KeyGenerator.getInstance("AES", "SunJCE").run { init(256); generateKey() }.also { keys[alias] = it }
    }

    class Store : KeyStoreSpi() {
        override fun engineGetEntry(a: String, p: KeyStore.ProtectionParameter?) = keys[a]?.takeIf { trouble == null }?.let { KeyStore.SecretKeyEntry(it) }
        override fun engineGetKey(a: String, p: CharArray?): Key? = trouble?.let { throw it } ?: keys[a]
        override fun engineLoad(i: InputStream?, p: CharArray?) = Unit
        override fun engineContainsAlias(a: String) = a in keys
        override fun engineGetCertificateChain(a: String): Array<Certificate>? = null
        override fun engineGetCertificate(a: String): Certificate? = null
        override fun engineGetCreationDate(a: String): Date? = null
        override fun engineSetKeyEntry(a: String, k: Key, p: CharArray?, c: Array<out Certificate>?) = Unit
        override fun engineSetKeyEntry(a: String, k: ByteArray, c: Array<out Certificate>?) = Unit
        override fun engineSetCertificateEntry(a: String, c: Certificate?) = Unit
        override fun engineDeleteEntry(a: String) { keys.remove(a) }
        override fun engineAliases(): Enumeration<String> = Collections.enumeration(keys.keys)
        override fun engineSize() = keys.size
        override fun engineIsKeyEntry(a: String) = a in keys
        override fun engineIsCertificateEntry(a: String) = false
        override fun engineGetCertificateAlias(c: Certificate?): String? = null
        override fun engineStore(s: OutputStream?, p: CharArray?) = Unit
    }
}
