package com.macedonga.visor.data.maps

import android.content.Context
import com.macedonga.visor.R
import com.macedonga.visor.data.glasses.connection.DefaultGlassesRepository
import com.macedonga.visor.data.glasses.connection.SessionWatcher
import com.macedonga.visor.data.glasses.session.DataXConnection
import com.macedonga.visor.data.glasses.session.DataXMessage
import com.macedonga.visor.data.glasses.session.Responder
import com.macedonga.visor.data.internet.DefaultRequestLogRepository
import com.macedonga.visor.data.log.DefaultEventLogRepository
import com.macedonga.visor.data.phone.PhonePosition
import com.macedonga.visor.data.proto.meta.wearable.companion.navigation.Maneuver
import com.macedonga.visor.data.proto.meta.wearable.companion.navigation.NavInitChannelRequest
import com.macedonga.visor.data.proto.meta.wearable.companion.navigation.NavMessage
import com.macedonga.visor.data.proto.meta.wearable.companion.navigation.RouteDetails
import com.macedonga.visor.data.proto.meta.wearable.companion.navigation.RouteRequest
import com.macedonga.visor.data.proto.meta.wearable.companion.navigation.geoCoordinate
import com.macedonga.visor.data.proto.meta.wearable.companion.navigation.maneuver
import com.macedonga.visor.data.proto.meta.wearable.companion.navigation.maneuverNotification
import com.macedonga.visor.data.proto.meta.wearable.companion.navigation.navInitChannelRequest
import com.macedonga.visor.data.proto.meta.wearable.companion.navigation.navMessage
import com.macedonga.visor.data.proto.meta.wearable.companion.navigation.navUpdate
import com.macedonga.visor.data.proto.meta.wearable.companion.navigation.rerouteUpdate
import com.macedonga.visor.data.proto.meta.wearable.companion.navigation.routeDetails
import com.macedonga.visor.data.proto.meta.wearable.companion.navigation.routeResponse
import com.macedonga.visor.di.CoroutineScopes
import com.macedonga.visor.domain.model.glasses.LinkState
import com.macedonga.visor.domain.model.glasses.isDisplayBuild
import com.macedonga.visor.domain.model.log.GlassesRequest
import com.macedonga.visor.domain.util.runSuspendCatching
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** svc42, the Display's turn-by-turn: a route from [OsrmRouter], then a NAV_UPDATE each second and a notice per maneuver. */
@Singleton
class Navigation @Inject constructor(
    @ApplicationContext private val context: Context,
    private val glasses: Provider<DefaultGlassesRepository>,
    private val position: PhonePosition,
    private val router: OsrmRouter,
    private val requests: DefaultRequestLogRepository,
    private val maps: Provider<MapsConstellation>,
    private val log: DefaultEventLogRepository,
    scopes: CoroutineScopes,
) : Responder, SessionWatcher {
    private val scope = scopes.default("Navigation") { log.add("Navigation: failed: $it") }

    @Volatile
    private var session: Session? = null

    /** Opens the channel once a Display is linked, and drops the session when the link goes. */
    override fun start(owner: CoroutineScope) {
        owner.launch {
            glasses.get().state.map { it.link == LinkState.READY && (it.buildInfo?.build).isDisplayBuild() }
                .distinctUntilChanged().collect { ready ->
                if (ready) {
                    glasses.get().submit {
                        it.sendOnService(
                            SVC,
                            MT_INIT_REQUEST,
                            navInitChannelRequest {
                                platform = NavInitChannelRequest.Platform.Android
                            }.toByteArray()
                        )
                    }
                } else {
                    endSession()
                }
            }
        }
    }

    override suspend fun respond(message: DataXMessage, connection: DataXConnection) {
        if (message.info.messageType != MT_NAV_MESSAGE) return
        val f = runCatching { NavMessage.parseFrom(message.payload) }.getOrNull() ?: return
        val s = session?.takeIf { it.mux === connection } ?: run {
            endSession()
            // The bit flipped: set on Visor's own channel, cleared on one the glasses opened.
            Session(
                connection,
                message.info.channelId xor DataXConnection.ORIGINATOR_BIT
            ).also { session = it }
        }
        when (f.msgType) {
            MSG_ROUTE_REQUEST -> scope.launch { routeRequest(f.routeRequest, s) }
            MSG_NAV_REQUEST -> startGuidance(s)
            MSG_STOP_NAVIGATION -> stopGuidance(s, "stopped")
            MSG_APP_START -> keepAlive(s)
            MSG_APP_EXIT, MSG_APP_DIED -> endSession()
        }
    }

    override suspend fun closed(channelId: Int, connection: DataXConnection) {
        val s = session ?: return
        if (s.mux === connection && DataXConnection.mirror(s.reply) == DataXConnection.mirror(
                channelId
            )
        ) endSession()
    }

    private suspend fun routeRequest(req: RouteRequest, s: Session) {
        val requestId = req.requestId
        val place = req.place
        val geo = place.geo
        val title = place.title.ifBlank { "place" }
        val to = if (geo.hasLat()) LatLng(geo.lat, geo.lng) else null
        val logId = requests.start("route://$title", GlassesRequest.FROM_MAPS, "walking")
        if (s.guiding.get()) return answerRoute(
            s,
            requestId,
            null,
            "Error: Navigation in progress.",
            logId
        )
        val from = position.current()
        if (to == null || from == null) return answerRoute(
            s,
            requestId,
            null,
            context.getString(R.string.nav_err_no_position),
            logId
        )
        val route = try {
            router.route(from, to)
        } catch (e: Exception) {
            return answerRoute(
                s,
                requestId,
                null,
                context.getString(R.string.nav_err_no_route),
                logId,
                e.message
            )
        }
        s.route = route
        s.destination = to
        s.title = title
        s.spot = Spot(route.line[0], 0, 0.0)
        answerRoute(s, requestId, route, null, logId)
    }

    private suspend fun answerRoute(
        s: Session,
        requestId: String,
        route: Route?,
        error: String?,
        logId: Long,
        detail: String? = null
    ) {
        say(s, navMessage {
            msgType = MSG_ROUTE_RESPONSE
            routeResponse = routeResponse {
                resultValue = if (route != null) RESULT_SUCCESS else RESULT_ERROR
                sourceValue = if (route != null) SOURCE_GLASS else SOURCE_MWA
                if (route != null) this.routeDetails = routeDetails(route) else this.routeError =
                    error ?: ""
                this.requestId = requestId
            }
        })
        if (route != null) {
            requests.finish(logId, "${route.steps.size} steps, ${route.km} km", failed = false)
            log.add("Navigation: route to ${s.title}, ${route.steps.size} maneuvers")
        } else {
            requests.finish(logId, detail ?: error.orEmpty(), failed = true)
            log.add("Navigation: no route: ${error.orEmpty()}")
        }
    }

    private suspend fun startGuidance(s: Session) {
        val route = s.route ?: return log.add("Navigation: guidance asked with no route")
        if (!s.guiding.compareAndSet(false, true)) return
        s.notified = -1
        s.offTicks = 0
        s.logId = requests.start("guide://${s.title}", GlassesRequest.FROM_MAPS, "walking")
        position.use()
        s.spot = Spot(route.line[0], 0, 0.0)
        sendUpdate(s, route, STATE_STARTED, NAVIGATOR_ON_ROUTE, 0)
        s.ticker = scope.launch {
            while (true) {
                delay(TICK_MS)
                if (!tick(s)) break
            }
        }
    }

    /** One second of guidance. Returns false once guidance has ended. */
    private suspend fun tick(s: Session): Boolean {
        if (!s.guiding.get()) return false
        val route = s.route ?: return false
        // The Display's Maps guides from svc11004 then; this one stays quiet so turns are not told twice.
        if (maps.get().guiding) return true
        val here = position.current()
        if (here == null) {
            sendUpdate(s, route, STATE_IN_PROGRESS, NAVIGATOR_BAD_GPS, max(s.notified, 0))
            return true
        }
        val snap = route.snap(here)
        val offRoute = snap.offRoute
        s.offTicks = if (offRoute) s.offTicks + 1 else 0
        if (s.offTicks >= REROUTE_TICKS) {
            reroute(s, here)
            return s.guiding.get()
        }
        s.spot = Spot(snap.at, snap.index, snap.along)
        if (route.arrived(snap.along)) {
            sendUpdate(s, route, STATE_ARRIVED, NAVIGATOR_STOPPED, route.steps.lastIndex)
            finish(s, "arrived")
            return false
        }
        val steps = route.steps
        val next = route.nextStep(snap.along)
        sendUpdate(
            s,
            route,
            STATE_IN_PROGRESS,
            if (offRoute) NAVIGATOR_OFF_ROUTE else NAVIGATOR_ON_ROUTE,
            next
        )
        if (next != s.notified) {
            s.notified = next
            say(s, navMessage {
                msgType = MSG_MANEUVER_NOTIFICATION
                maneuverNotification = maneuverNotification {
                    maneuver = maneuver(steps[next])
                    id = "HNNAV-${UUID.randomUUID().toString().take(8)}"
                }
            })
        }
        return true
    }

    private suspend fun reroute(s: Session, here: LatLng) {
        val to = s.destination ?: return
        s.offTicks = 0
        sendUpdate(s, s.route ?: return, STATE_IN_PROGRESS, NAVIGATOR_REROUTING, max(s.notified, 0))
        val fresh = try {
            router.route(here, to)
        } catch (e: Exception) {
            log.add("Navigation: reroute failed: ${e.message}")
            say(
                s,
                navMessage {
                    msgType = MSG_REROUTE_UPDATE; rerouteUpdate =
                    rerouteUpdate { result = RESULT_ERROR }
                })
            return
        }
        s.route = fresh
        s.spot = Spot(fresh.line[0], 0, 0.0)
        s.notified = -1
        say(s, navMessage {
            msgType = MSG_REROUTE_UPDATE
            rerouteUpdate =
                rerouteUpdate { result = RESULT_SUCCESS; routeDetails = routeDetails(fresh) }
        })
        log.add("Navigation: rerouted, ${fresh.steps.size} maneuvers")
    }

    private suspend fun stopGuidance(s: Session, outcome: String) {
        if (!s.guiding.get()) return
        s.ticker?.cancel()
        s.ticker = null
        try {
            s.route?.let { sendUpdate(s, it, STATE_STOPPED, NAVIGATOR_STOPPED, max(s.notified, 0)) }
        } finally {
            finish(s, outcome)
        }
    }

    /** Ends guidance's bookkeeping, once per guidance. */
    private fun finish(s: Session, outcome: String) {
        if (!s.guiding.compareAndSet(true, false)) return
        position.release()
        requests.finish(s.logId, outcome, failed = false)
        log.add("Navigation: $outcome")
    }

    private fun keepAlive(s: Session) {
        s.keepAlive?.cancel()
        s.keepAlive = scope.launch {
            while (true) {
                say(s, navMessage { msgType = MSG_KEEPALIVE })
                delay(KEEPALIVE_MS)
            }
        }
    }

    private suspend fun endSession() {
        val s = session ?: return
        session = null
        s.keepAlive?.cancel()
        runSuspendCatching { stopGuidance(s, "ended by the link") }
    }

    /** NAV_UPDATE for the spot, with the next maneuver's distance and time, as the glasses' guidance needs them. */
    private suspend fun sendUpdate(
        s: Session,
        route: Route,
        state: Int,
        navigator: Int,
        maneuver: Int
    ) {
        val spot = s.spot
        val remaining = max(0.0, route.metres - spot.along)
        val next = route.steps.getOrNull(maneuver)
        val toNext = max(0.0, (next?.along ?: route.metres) - spot.along)
        val perMetre = route.secondsPerMetre
        say(s, navMessage {
            msgType = MSG_NAV_UPDATE
            navUpdate = navUpdate {
                this.stateValue = state
                snappedLocation = geoCoordinate { lat = spot.at.lat; lng = spot.at.lng }
                snappedLocationIndex = spot.index
                maneuverIndex = maneuver
                durationRemainingInSeconds = (remaining * perMetre).roundToInt()
                distanceRemainingInMeters = remaining.roundToInt()
                maneuverDurationRemainingInSeconds = (toNext * perMetre).roundToInt()
                maneuverDistanceRemainingInMeters = toNext.roundToInt()
                nextTurnInstruction = next?.text ?: ""
                this.navigatorState = navigator
            }
        })
    }

    private fun routeDetails(r: Route): RouteDetails = routeDetails {
        routeId = ROUTE_ID
        durationInSeconds = r.seconds.roundToInt()
        distanceInMeters = r.metres.roundToInt()
        maneuvers += r.steps.map(::maneuver)
        encodedGeometry = r.encoded
    }

    private fun maneuver(step: Step): Maneuver = maneuver {
        directionValue = step.direction
        street = step.street
        distanceInMeters = step.metres
        durationInSeconds = step.seconds
        instruction = step.text
    }

    private suspend fun say(s: Session, message: NavMessage) =
        s.mux.send(s.reply, message.toByteArray(), MT_NAV_MESSAGE)

    private class Spot(val at: LatLng, val index: Int, val along: Double)

    /** The channel's state: where replies go, the route and the guidance running on it. */
    private class Session(val mux: DataXConnection, val reply: Int) {
        @Volatile
        var route: Route? = null
        @Volatile
        var destination: LatLng? = null
        @Volatile
        var title = ""
        val guiding = AtomicBoolean(false)
        @Volatile
        var logId = 0L
        @Volatile
        var spot = Spot(LatLng(0.0, 0.0), 0, 0.0)
        @Volatile
        var notified = -1
        @Volatile
        var offTicks = 0
        var ticker: Job? = null
        var keepAlive: Job? = null
    }

    companion object {
        const val SVC = 42
        private const val MT_INIT_REQUEST = 0
        private const val MT_NAV_MESSAGE = 2

        private const val MSG_ROUTE_REQUEST = 0
        private const val MSG_ROUTE_RESPONSE = 1
        private const val MSG_NAV_REQUEST = 2
        private const val MSG_NAV_UPDATE = 3
        private const val MSG_STOP_NAVIGATION = 6
        private const val MSG_REROUTE_UPDATE = 7
        private const val MSG_MANEUVER_NOTIFICATION = 8
        private const val MSG_APP_START = 13
        private const val MSG_APP_EXIT = 14
        private const val MSG_APP_DIED = 15
        private const val MSG_KEEPALIVE = 17

        private const val RESULT_SUCCESS = 0
        private const val RESULT_ERROR = 1
        private const val SOURCE_GLASS = 0
        private const val SOURCE_MWA = 1
        private const val ROUTE_ID = 1

        private const val STATE_STARTED = 0
        private const val STATE_IN_PROGRESS = 1
        private const val STATE_STOPPED = 2
        private const val STATE_ARRIVED = 3

        private const val NAVIGATOR_ON_ROUTE = 1
        private const val NAVIGATOR_OFF_ROUTE = 2
        private const val NAVIGATOR_BAD_GPS = 3
        private const val NAVIGATOR_REROUTING = 4
        private const val NAVIGATOR_STOPPED = 5

        /** Not known from the glasses; a guess. */
        private const val KEEPALIVE_MS = 5_000L
        private const val TICK_MS = 1_000L
        private const val REROUTE_TICKS = 10
    }
}
