package com.macedonga.visor

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.google.protobuf.kotlin.toByteString
import com.macedonga.visor.data.account.DefaultLoginRepository
import com.macedonga.visor.data.glasses.protocol.HandshakeBinding
import com.macedonga.visor.data.glasses.protocol.IdentityStatus
import com.macedonga.visor.data.glasses.session.ChannelRegistry
import com.macedonga.visor.data.glasses.session.DataXConnection
import com.macedonga.visor.data.glasses.session.TrustResult
import com.macedonga.visor.data.identity.BundleCredentials
import com.macedonga.visor.data.identity.DefaultOwnedPairsRepository
import com.macedonga.visor.data.identity.DeviceTrust
import com.macedonga.visor.data.identity.IdentityBundle
import com.macedonga.visor.data.identity.IdentityTrustExchange
import com.macedonga.visor.data.identity.KeystoreSealer
import com.macedonga.visor.data.identity.MetaPost
import com.macedonga.visor.data.identity.RxVerdict
import com.macedonga.visor.data.identity.TrustLedger
import com.macedonga.visor.data.identity.TrustRecord
import com.macedonga.visor.data.identity.keyHint
import com.macedonga.visor.data.identity.point64
import com.macedonga.visor.data.identity.provision.PairingBackend
import com.macedonga.visor.data.identity.provision.ProvisioningFlow
import com.macedonga.visor.data.identity.provision.pairingFailure
import com.macedonga.visor.data.identity.provision.provisionFailureOf
import com.macedonga.visor.data.identity.signDigest
import com.macedonga.visor.data.identity.signsDigest
import com.macedonga.visor.data.identity.toBundleJson
import com.macedonga.visor.data.identity.toBundles
import com.macedonga.visor.data.identity.token.MetaAuth
import com.macedonga.visor.data.identity.token.Token
import com.macedonga.visor.data.log.DefaultEventLogRepository
import com.macedonga.visor.data.proto.meta.identity.enableTrust
import com.macedonga.visor.data.proto.meta.identity.enableTrustEC
import com.macedonga.visor.data.proto.meta.identity.manifestKey
import com.macedonga.visor.domain.model.setup.ProvisionFailure
import com.macedonga.visor.domain.model.setup.ProvisioningError
import java.nio.file.Files
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import java.util.Date
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.bouncycastle.asn1.ASN1Integer
import org.bouncycastle.asn1.DERBitString
import org.bouncycastle.asn1.DERNull
import org.bouncycastle.asn1.DERSequence
import org.bouncycastle.asn1.pkcs.PKCSObjectIdentifiers
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x509.AlgorithmIdentifier
import org.bouncycastle.asn1.x509.SubjectPublicKeyInfo
import org.bouncycastle.asn1.x509.Time
import org.bouncycastle.asn1.x509.V3TBSCertificateGenerator
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** svc36 trust as the Meta app runs it: the glasses' own credential checked, the retry, MANIFEST_KEY, and setup's failures. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class TrustTest {
    private val app: Application get() = ApplicationProvider.getApplicationContext()
    private val log by lazy { DefaultEventLogRepository(app) }

    private fun ec(): KeyPair = KeyPairGenerator.getInstance("EC").run { initialize(ECGenParameterSpec("secp256r1")); generateKeyPair() }
    private fun rsa(): KeyPair = KeyPairGenerator.getInstance("RSA").run { initialize(2048); generateKeyPair() }
    private val KeyPair.raw get() = (public as ECPublicKey).point64()

    private val owner = ec()
    private val device = ec()
    private val deviceRsa = rsa()
    private val certificate = certificate(deviceRsa)
    private val rx = ByteArray(32) { (it * 7).toByte() }

    /** A self-signed X.509 certificate of [pair]'s RSA key, as the glasses' device certificate. */
    private fun certificate(pair: KeyPair): ByteArray {
        val algorithm = AlgorithmIdentifier(PKCSObjectIdentifiers.sha256WithRSAEncryption, DERNull.INSTANCE)
        val name = X500Name("CN=glasses")
        val tbs = V3TBSCertificateGenerator().apply {
            setSerialNumber(ASN1Integer(1)); setIssuer(name); setSubject(name); setSignature(algorithm)
            setStartDate(Time(Date(0))); setEndDate(Time(Date(4_000_000_000_000)))
            setSubjectPublicKeyInfo(SubjectPublicKeyInfo.getInstance(pair.public.encoded))
        }.generateTBSCertificate()
        val signature = Signature.getInstance("SHA256withRSA").run { initSign(pair.private); update(tbs.encoded); sign() }
        return DERSequence(arrayOf(tbs, algorithm, DERBitString(signature))).encoded
    }

    private fun bundle(ecKey: ByteArray? = device.raw, cert: ByteArray? = certificate) = IdentityBundle(
        "-----BEGIN PRIVATE KEY-----\n${Base64.getMimeEncoder().encodeToString(owner.private.encoded)}\n-----END PRIVATE KEY-----\n".toByteArray(),
        "AA:BB", "S1", "then", "change-owner", "owned", devicePublicKey = ecKey, deviceCertificate = cert, deviceEcKdk = "kdk",
    )

    private fun ecPush(challenge: ByteArray = rx, key: ByteArray = device.raw) = enableTrustEC {
        keyHint = key.keyHint().toByteString()
        signature = device.private.signDigest(challenge).toByteString()
    }.toByteArray()

    private fun rsaPush(challenge: ByteArray = rx, capabilities: Int = 1, key: ByteArray = deviceRsa.public.encoded) = enableTrust {
        identifier = sha256(key).toByteString()
        signature = Signature.getInstance("SHA256withRSA").run { initSign(deviceRsa.private); update(challenge); sign() }.toByteString()
        provisioningCapabilities = capabilities
    }.toByteArray()

    private fun store() = DefaultOwnedPairsRepository(Files.createTempDirectory("trust").toFile(), KeystoreSealer(), Dispatchers.IO)

    @Before fun keys() = FakeKeystore.install()

    @After fun offline() = FakeHttp.stop()

    @Test fun `a signature checks against the key that made it, and no other`() {
        val digest = sha256("x".toByteArray())
        val signature = owner.private.signDigest(digest)
        assertTrue(signature.signsDigest(digest, owner.raw))
        assertFalse(signature.signsDigest(digest, device.raw))
        assertFalse(signature.signsDigest(sha256("y".toByteArray()), owner.raw))
        assertFalse(signature.copyOf(63).signsDigest(digest, owner.raw))
        assertFalse(signature.also { it[40] = (it[40] + 1).toByte() }.signsDigest(digest, owner.raw))
    }

    @Test fun `a 0x1001 checks out against the device EC key`() {
        val check = DeviceTrust(null, device.raw)
        assertEquals(RxVerdict.Verified, check.check(0x1001, ecPush(), rx))
        fun status(verdict: RxVerdict) = (verdict as RxVerdict.Refused).status
        assertEquals(IdentityStatus.KEY_NOT_FOUND, status(check.check(0x1001, ecPush(key = owner.raw), rx)))
        assertEquals(IdentityStatus.INVALID_SIGNATURE, status(check.check(0x1001, ecPush(challenge = sha256(rx)), rx)))
        assertEquals(IdentityStatus.KEY_NOT_FOUND, status(DeviceTrust(certificate, null).check(0x1001, ecPush(), rx)))
        assertEquals(IdentityStatus.FAILURE, status(check.check(0x1001, ecPush(), null)))
        assertEquals(IdentityStatus.FAILURE, status(check.check(0x1001, byteArrayOf(1), rx)))
    }

    @Test fun `a 0x1000 checks out against the device certificate`() {
        val check = DeviceTrust(certificate, null)
        assertEquals(RxVerdict.Verified, check.check(0x1000, rsaPush(), rx))
        assertEquals(RxVerdict.Verified, check.check(0x1000, rsaPush(capabilities = 0), rx))
        fun status(verdict: RxVerdict) = (verdict as RxVerdict.Refused).status
        assertEquals(IdentityStatus.INVALID_APP_IDENTITY, status(check.check(0x1000, rsaPush(key = owner.raw), rx)))
        assertEquals(IdentityStatus.INVALID_SIGNATURE, status(check.check(0x1000, rsaPush(challenge = sha256(rx)), rx)))
        assertEquals(IdentityStatus.FAILURE, status(check.check(0x1000, rsaPush(capabilities = 2), rx)))
        assertEquals(IdentityStatus.INVALID_APP_IDENTITY, status(DeviceTrust(null, device.raw).check(0x1000, rsaPush(), rx)))
        assertEquals(IdentityStatus.FAILURE, status(check.check(0x1000, rsaPush(), null)))
    }

    @Test fun `theirs is verified, still answered SUCCESS when it does not verify, and either way recorded`() = linkTest {
        for (good in listOf(true, false)) {
            val ledger = TrustLedger(log, store())
            val glasses = PretendGlasses()
            val link = linkTo(glasses)
            val mux = DataXConnection(link, ChannelRegistry()).also { it.startReader(this) }
            val result = async { IdentityTrustExchange(BundleCredentials(bundle()), ledger, { rx }).run(mux, link.binding!!) }
            assertEquals(0x1000, glasses.hearMessage().type)
            glasses.say(Dx(0x0002, error = 0x1000))
            glasses.say(Dx(0x8006, ecPush(challenge = if (good) rx else sha256(rx)), service = 36, type = 0x1001))
            glasses.hearMessage().let { assertEquals(listOf(0x0006, 0x1000), listOf(it.channel, it.error)) }
            assertEquals(TrustResult(txOk = true, rxOk = true), result.await())
            assertEquals(TrustRecord("S1", txOk = true, rxOk = true, rxVerified = good), ledger.last)
            assertEquals(!good, log.lines.value.any { "0x1001 did not verify: the signature does not verify" in it })
            log.clear()
        }
    }

    @Test fun `a verified 0x1000 asks for the EC key, and MANIFEST_KEY's is kept when none is`() = linkTest {
        val store = store()
        val ledger = TrustLedger(log, store)
        val pair = bundle(ecKey = null)
        store.save(pair)
        val glasses = PretendGlasses()
        val link = linkTo(glasses)
        val mux = DataXConnection(link, ChannelRegistry()).also { it.startReader(this) }
        val result = async { IdentityTrustExchange(BundleCredentials(pair), ledger, { rx }).run(mux, link.binding!!) }
        assertEquals(0x1000, glasses.hearMessage().type)
        glasses.say(Dx(0x0002, error = 0x1000))
        glasses.say(Dx(0x8006, rsaPush(), service = 36, type = 0x1000))
        // ENABLE_EC_AUTH, empty, on the phone's channel, before the answer to theirs.
        glasses.hearMessage().let { assertEquals(listOf(0x8002, 0x5001, 0), listOf(it.channel, it.type, it.payload.size)) }
        glasses.hearMessage().let { assertEquals(listOf(0x0006, 0x1000), listOf(it.channel, it.error)) }
        glasses.say(Dx(0x0002, manifestKey { pubkey = (byteArrayOf(4) + device.raw).toByteString() }.toByteArray(), type = 0x5000))
        assertEquals(TrustResult(txOk = true, rxOk = true), result.await())
        assertTrue(ledger.last!!.rxVerified)
        assertArrayEquals(device.raw, store.load("S1")!!.devicePublicKey)
    }

    @Test fun `MANIFEST_KEY is dropped before their credential verified`() = linkTest {
        val store = store()
        val pair = bundle(ecKey = null)
        store.save(pair)
        val glasses = PretendGlasses()
        val link = linkTo(glasses)
        val mux = DataXConnection(link, ChannelRegistry()).also { it.startReader(this) }
        val result = async { IdentityTrustExchange(BundleCredentials(pair), TrustLedger(log, store)).run(mux, link.binding!!) }
        glasses.hearMessage()
        glasses.say(Dx(0x0002, manifestKey { pubkey = device.raw.toByteString() }.toByteArray(), type = 0x5000))
        glasses.say(Dx(0x0002, error = 0x1000), Dx(0x8006, rsaPush(), service = 36, type = 0x1000))
        // No RX challenge from this link: not verified, so no ENABLE_EC_AUTH, and the answer is SUCCESS as before.
        glasses.hearMessage().let { assertEquals(listOf(0x0006, 0x1000), listOf(it.channel, it.error)) }
        assertEquals(TrustResult(txOk = true, rxOk = true), result.await())
        assertNull(store.load("S1")!!.devicePublicKey)
    }

    @Test fun `an unanswered credential is sent once more`() = linkTest {
        val glasses = PretendGlasses()
        val link = linkTo(glasses)
        val mux = DataXConnection(link, ChannelRegistry()).also { it.startReader(this) }
        val result = async { IdentityTrustExchange(BundleCredentials(bundle()), timeoutMillis = 300).run(mux, link.binding!!) }
        val first = glasses.hearMessage()
        val again = glasses.hearMessage()
        assertEquals(listOf(0x8002, 0x1000), listOf(again.channel, again.type))
        assertArrayEquals(first.payload, again.payload)
        glasses.say(Dx(0x0002, error = 0x1000), Dx(0x8006, ecPush(), service = 36, type = 0x1001))
        glasses.hearMessage().let { assertEquals(listOf(0x0006, 0x1000), listOf(it.channel, it.error)) }
        assertEquals(TrustResult(txOk = true, rxOk = true), result.await())
    }

    @Test fun `tokens go only over a link whose glasses took our credential`() {
        val ledger = TrustLedger(log, store())
        assertTrue("nothing recorded, as before", ledger.mayCarrySecrets("S1", "it"))
        ledger.record(TrustRecord("S1", txOk = false, rxOk = true, rxVerified = true))
        assertFalse(ledger.mayCarrySecrets("S1", "it"))
        assertTrue("another pair's trust says nothing", ledger.mayCarrySecrets("S2", "it"))
        ledger.record(TrustRecord("S1", txOk = true, rxOk = false, rxVerified = false))
        assertTrue("theirs is not required yet", ledger.mayCarrySecrets("S1", "it"))
        ledger.record(TrustRecord("S1", txOk = true, rxOk = true, rxVerified = false))
        log.clear()
        assertTrue(ledger.mayCarrySecrets("S1", "it"))
        assertTrue(log.lines.value.single().endsWith("Trust: the glasses' own credential is not verified; sending it"))
    }

    @Test fun `the glasses sign the phone's challenge with the sides swapped`() {
        val gl = ByteArray(16) { 1 }
        val mine = ByteArray(16) { 2 }
        val glPub = ByteArray(64) { 3 }
        val myPub = ByteArray(64) { 4 }
        val ours = HandshakeBinding(gl, mine, glPub, myPub)
        val theirs = HandshakeBinding(mine, gl, myPub, glPub)
        assertArrayEquals(ours.txChallenge(), theirs.rxChallenge())
        assertArrayEquals(ours.rxChallenge(), theirs.txChallenge())
        assertFalse(ours.txChallenge().contentEquals(ours.rxChallenge()))
    }

    @Test fun `setup answers the glasses' credential with a refusal and names their statuses`() = linkTest {
        val glasses = PretendGlasses()
        val link = linkTo(glasses)
        val mux = DataXConnection(link, ChannelRegistry()).also { it.startReader(this) }
        val flow = ProvisioningFlow(mux, PairingBackend("t", MetaPost(FakeHttp.ktor) { "Meta" }), owner.raw, {}, Dispatchers.IO)
        val run = async { runCatching { flow.run() }.exceptionOrNull() }
        assertEquals(0x3000, glasses.hearMessage().type)
        glasses.say(Dx(0x8006, rsaPush(), service = 36, type = 0x1000), Dx(0x8007, ecPush(), service = 36, type = 0x1001))
        glasses.hearMessage().let { assertEquals(listOf(0x0006, 0x1043), listOf(it.channel, it.error)) }
        glasses.hearMessage().let { assertEquals(listOf(0x0007, 0x1010), listOf(it.channel, it.error)) }
        glasses.say(Dx(0x0002, error = 0x1003))
        assertEquals(ProvisionFailure.Unavailable, (run.await() as ProvisioningError).failure)

        val statuses = listOf(0x1001, 0x1003, 0x1040, 0x1041, 0x1042, 0x1043, 0x1044, 0x1045)
        assertEquals(
            listOf(ProvisionFailure.Stopped, ProvisionFailure.Unavailable, ProvisionFailure.ReceiptRefused, ProvisionFailure.ReceiptRefused,
                ProvisionFailure.WrongOwner, ProvisionFailure.KeyRefused, ProvisionFailure.KeyRefused, ProvisionFailure.ReceiptRefused),
            statuses.map(::provisionFailureOf),
        )
    }

    @Test fun `Meta's pairing errors that speak of the glasses`() {
        fun failure(error: String) = Json.parseToJsonElement("""{"error":$error}""").jsonObject.pairingFailure()
        assertEquals(ProvisionFailure.Defective, failure("""{"message":"m","error_subcode":4618010}"""))
        assertEquals(ProvisionFailure.Banned, failure("""{"error_subcode":2699019}"""))
        assertEquals(ProvisionFailure.Banned, failure("""{"error_subcode":3335008}"""))
        assertEquals(ProvisionFailure.ActivationLock, failure("""{"error_subcode":3335018}"""))
        assertEquals(ProvisionFailure.ActivationLock, failure("""{"error_user_title":"Device in Activation Lock Session"}"""))
        assertEquals(ProvisionFailure.Banned, failure("""{"error_user_title":"Denylisted Serial"}"""))
        assertEquals(ProvisionFailure.Banned, failure("""{"error_user_title":"Device Banned From Authentication"}"""))
        assertNull(failure("""{"error_subcode":1}"""))
        assertNull(failure("\"text\""))
    }

    @Test fun `the store keeps the device certificate and kdk, and reads bundles without them`() {
        val kept = listOf(bundle()).toBundleJson()
        assertTrue("\"device_certificate\"" in kept && "\"device_ec_kdk\":\"kdk\"" in kept)
        assertEquals(bundle(), kept.toBundles().single())
        val old = listOf(bundle().copy(deviceCertificate = null, deviceEcKdk = null)).toBundleJson()
        assertFalse("device_certificate" in old || "device_ec_kdk" in old)
        assertNull(old.toBundles().single().deviceCertificate)
    }

    @Test fun `every login sends this install's one device id`() = runBlocking {
        FakeHttp.start { FakeHttp.Reply("""{"access_token":"A"}""") }
        val auth = MetaAuth(MetaPost(FakeHttp.ktor) { "Meta" }) { "app" }
        val login = DefaultLoginRepository(app, OwnDisk().stores, log, MetaPost(FakeHttp.ktor) { "Meta" }, auth, testScopes(), Dispatchers.Default, Dispatchers.IO)
        login.source.finishToken("frla")
        login.source.forget(login.source.get())
        login.source.get()
        val ids = FakeHttp.requests.filter { it.url.endsWith("/login") }.map { r -> r.body.split('&').single { it.startsWith("device_id=") } }
        assertEquals(listOf("device_id=${login.deviceId}", "device_id=${login.deviceId}"), ids)
    }

    @Test fun `a login is sent as the Meta app sends it`() = runBlocking {
        FakeHttp.start { FakeHttp.Reply("""{"access_token":"A"}""") }
        val auth = MetaAuth(MetaPost(FakeHttp.ktor) { "Meta" }) { "app" }
        auth.exchangeFrla("frla", "dev")
        auth.exchangeFrla("frla", "dev")
        val (first, second) = FakeHttp.requests
        assertEquals("https://ar-genai.graph.meta.com/login", first.url)
        assertEquals(listOf("OAuth app", "gzip", "Meta"), listOf("Authorization", "Content-Encoding", "User-Agent").map { first.header(it) })
        // The app token goes in the header alone, the method last; one logging session for the run.
        val fields = first.body.split('&').map { it.substringBefore('=') }
        assertEquals(
            listOf("frl_access_token", "logging_session_id", "format", "device_id", "generate_session_cookies", "generate_analytics_claim", "method"),
            fields,
        )
        assertTrue(first.body.endsWith("&method=POST"))
        fun session(r: FakeHttp.Request) = r.body.split('&').single { it.startsWith("logging_session_id=") }
        assertEquals(session(first), session(second))
    }

    @Test fun `an account token is asked as the Meta app asks it`() = runBlocking {
        FakeHttp.start { FakeHttp.Reply("""{"access_token":"B","user_id":"1"}""") }
        MetaAuth(MetaPost(FakeHttp.ktor) { "Meta" }) { "app" }.exchangeAccountToken(Token("user"))
        val asked = FakeHttp.requests.single()
        assertEquals("https://ar-genai.graph.meta.com/app_token_exchange", asked.url)
        assertEquals(listOf("OAuth user", "gzip"), listOf("Authorization", "Content-Encoding").map { asked.header(it) })
        assertEquals(listOf("target_app_id", "package_name", "extras", "method"), asked.body.split('&').map { it.substringBefore('=') })
        assertTrue(asked.body.endsWith("&method=post"))
    }
}
