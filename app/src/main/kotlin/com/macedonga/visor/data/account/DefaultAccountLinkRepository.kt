package com.macedonga.visor.data.account

import com.google.protobuf.MessageLite
import com.macedonga.visor.data.glasses.connection.DefaultGlassesRepository
import com.macedonga.visor.data.glasses.session.ServiceData
import com.macedonga.visor.data.identity.TrustLedger
import com.macedonga.visor.data.identity.token.LinkedAccounts
import com.macedonga.visor.data.identity.token.MetaAuth
import com.macedonga.visor.data.identity.token.TokenError
import com.macedonga.visor.data.log.DefaultEventLogRepository
import com.macedonga.visor.data.proto.meta.wearable.whatsapp.IsMetaAccountPresentResponse
import com.macedonga.visor.data.proto.meta.wearable.whatsapp.MetaAccountSyncResponse
import com.macedonga.visor.data.proto.meta.wearable.whatsapp.MetaLinkedAccountSyncResponse
import com.macedonga.visor.data.proto.meta.wearable.whatsapp.isMetaAccountPresentRequest
import com.macedonga.visor.data.proto.meta.wearable.whatsapp.linkedAccountCredentials
import com.macedonga.visor.data.proto.meta.wearable.whatsapp.metaAccountSyncRequest
import com.macedonga.visor.data.proto.meta.wearable.whatsapp.metaLinkedAccountSyncRequest
import com.macedonga.visor.di.IoDispatcher
import com.macedonga.visor.domain.model.account.LinkOutcome
import com.macedonga.visor.domain.model.account.LinkedAccountRef
import com.macedonga.visor.domain.model.account.LinkedAccountType
import com.macedonga.visor.domain.repository.account.AccountLinkRepository
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * svc89, wearables_whatsapp_linking: the Meta account linking the Meta app runs with the Display. Visor opens the
 * channel. 25 asks whether a Meta account is present (answered by 26). 5 is the Meta account sync, with the user's token
 * minted for the glasses' accounts app (answered by 13, after an ack 17 Visor does not wait for). 6 is a linked provider
 * account, Facebook (which Messenger rides on), Instagram or Threads, with its tokens and ids (answered by 14, after an
 * ack 18). WhatsApp's own linking is not here: the phone's WhatsApp takes it only from an app signed with Meta's key.
 */
@Singleton
class DefaultAccountLinkRepository @Inject constructor(
    private val connection: DefaultGlassesRepository,
    private val login: DefaultLoginRepository,
    private val log: DefaultEventLogRepository,
    private val auth: MetaAuth,
    private val linked: LinkedAccounts,
    private val trust: TrustLedger,
    @param:IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) : AccountLinkRepository {
    // One exchange at a time: each answer is taken as the next one of its type.
    private val lock = Mutex()

    override suspend fun metaPresent(): Boolean? {
        val request = isMetaAccountPresentRequest { attemptId = uuid() }
        val answer = ask(
            MT_PRESENT_REQUEST,
            MT_PRESENT_RESPONSE,
            request,
            ANSWER_MS,
            IsMetaAccountPresentResponse::parseFrom
        ) ?: return null
        return answer.isPresent
    }

    override suspend fun syncMeta(): LinkOutcome {
        if (!login.source.hasCachedLogin) return LinkOutcome.LOGGED_OUT
        if (!trust.mayCarrySecrets(connection.pairSerial.value, "the Meta account")) return LinkOutcome.REFUSED
        val identity = try {
            withContext(ioDispatcher) { login.source.withToken { auth.exchangeAccountToken(it) } }
        } catch (error: TokenError) {
            log.add("Accounts: ${error.message}")
            return if (error.unreachable) LinkOutcome.UNREACHABLE else LinkOutcome.META_REFUSED
        }
        val request = metaAccountSyncRequest {
            sessionId = uuid()
            accessToken = identity.accessToken
            appId = identity.appId
            userId = identity.userId
            analyticsClaim = identity.analyticsClaim
            source = SOURCE
            accountId = identity.accountId
            profilePictureUrl = identity.profilePictureUrl
            isEmployee = identity.isEmployee
            isTestUser = identity.isTestUser
            name = identity.name
            uuid = uuid()
        }
        val answer = ask(
            MT_META_SYNC_REQUEST,
            MT_META_SYNC_RESPONSE,
            request,
            ANSWER_MS,
            MetaAccountSyncResponse::parseFrom
        )
        if (answer == null) {
            log.add("Accounts: the glasses did not answer the Meta account")
            return LinkOutcome.NO_ANSWER
        }
        if (!answer.isSuccessful) {
            log.add("Accounts: the glasses refused the Meta account, code ${answer.errorCode}")
            return LinkOutcome.REFUSED
        }
        log.add("Accounts: Meta account sent to the glasses")
        return LinkOutcome.LINKED
    }

    override suspend fun linkedAccounts(): List<LinkedAccountRef>? {
        if (!login.source.hasCachedLogin) return null
        return try {
            withContext(ioDispatcher) {
                linked.accounts(login.source.withToken {
                    auth.exchangeAccountToken(
                        it
                    )
                }.accessToken)
            }
        } catch (error: TokenError) {
            log.add("Accounts: ${error.message}")
            null
        }
    }

    override suspend fun syncLinked(type: LinkedAccountType): LinkOutcome {
        val name = type.name.lowercase()
        if (!login.source.hasCachedLogin) return LinkOutcome.LOGGED_OUT
        if (!trust.mayCarrySecrets(connection.pairSerial.value, "the $name account")) return LinkOutcome.REFUSED
        val found = try {
            withContext(ioDispatcher) {
                val accountsToken = login.source.withToken { auth.exchangeAccountToken(it) }.accessToken
                val account = linked.accounts(accountsToken).firstOrNull { it.type == type }
                    ?: return@withContext null
                val tokens = linked.tokens(accountsToken, account, login.deviceId)
                    ?: throw TokenError("Meta gave no $name token")
                val metadata = try {
                    linked.metadata(type, tokens)
                } catch (error: TokenError) {
                    log.add("Accounts: no $name ids: ${error.message}")
                    null
                }
                Triple(account, tokens, metadata)
            }
        } catch (error: TokenError) {
            log.add("Accounts: ${error.message}")
            return if (error.unreachable) LinkOutcome.UNREACHABLE else LinkOutcome.META_REFUSED
        }
        if (found == null) {
            log.add("Accounts: $name is not linked to this Meta account")
            return LinkOutcome.NOT_LINKED
        }
        val (account, tokens, metadata) = found
        val request = metaLinkedAccountSyncRequest {
            sessionId = uuid()
            this.accountTypeValue = type.wire
            obfuscatedId = account.obfuscatedId
            isLogin = true
            if (metadata != null) credentials = linkedAccountCredentials {
                accessToken = tokens.accessToken
                tokens.firstPartyToken?.let { firstPartyToken = it }
                this.accountMetadataJson = metadata
            }
        }
        if (metadata == null) log.add("Accounts: sending $name without its ids; the glasses look it up")
        val answer = ask(
            MT_LINKED_SYNC_REQUEST,
            MT_LINKED_SYNC_RESPONSE,
            request,
            LINKED_MS,
            MetaLinkedAccountSyncResponse::parseFrom
        )
        if (answer == null) {
            log.add("Accounts: the glasses did not answer the $name account")
            return LinkOutcome.NO_ANSWER
        }
        if (!answer.isSuccessful) {
            log.add("Accounts: the glasses refused the $name account, code ${answer.errorCode}")
            return if (answer.errorCode == CODE_NO_INTERNET) LinkOutcome.NEEDS_INTERNET else LinkOutcome.REFUSED
        }
        log.add("Accounts: $name account sent to the glasses")
        return LinkOutcome.LINKED
    }

    /** Sends one request on svc89 and waits for the answer of [answer] type; null when none comes in [waitMs]. */
    private suspend fun <T> ask(
        type: Int,
        answer: Int,
        request: MessageLite,
        waitMs: Long,
        parse: (ByteArray) -> T
    ): T? = lock.withLock {
        coroutineScope {
            val fromGlasses = Channel<ServiceData>(Channel.UNLIMITED)
            // Subscribed before the request goes out, so the answer is not missed.
            val listening = launch(start = CoroutineStart.UNDISPATCHED) {
                connection.serviceData.collect {
                    if (it.serviceId == SVC && it.messageType == answer) fromGlasses.send(
                        it
                    )
                }
            }
            try {
                connection.submit { it.sendOnService(SVC, type, request.toByteArray()) }
                withTimeoutOrNull(waitMs) { fromGlasses.receive() }?.let { runCatching { parse(it.payload) }.getOrNull() }
            } finally {
                listening.cancel()
                fromGlasses.close()
            }
        }
    }

    private fun uuid() = UUID.randomUUID().toString()

    companion object {
        const val SVC = 89

        // As long as the Meta app waits for an account answer.
        private const val ANSWER_MS = 20_000L

        // Past the glasses' own 32 s deadline for a provider account, so their answer is heard.
        private const val LINKED_MS = 35_000L

        // LinkedAccountSyncResponse's error when the glasses could not reach the internet.
        private const val CODE_NO_INTERNET = 101

        // The Meta app's source constant for the account sync.
        private const val SOURCE = "306760944872162"

        private const val MT_META_SYNC_REQUEST = 5
        private const val MT_META_SYNC_RESPONSE = 13
        private const val MT_PRESENT_REQUEST = 25
        private const val MT_PRESENT_RESPONSE = 26
        private const val MT_LINKED_SYNC_REQUEST = 6
        private const val MT_LINKED_SYNC_RESPONSE = 14
    }
}
