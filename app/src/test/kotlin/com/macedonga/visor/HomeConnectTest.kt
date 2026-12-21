package com.macedonga.visor

import android.app.Application
import android.os.Looper
import com.macedonga.visor.domain.model.glasses.GlassesState
import com.macedonga.visor.domain.model.glasses.KnownPair
import com.macedonga.visor.domain.model.glasses.LinkState
import com.macedonga.visor.domain.repository.glasses.ConnectionControl
import com.macedonga.visor.domain.repository.glasses.GlassesRepository
import com.macedonga.visor.domain.repository.glasses.PairRepository
import com.macedonga.visor.domain.repository.media.MediaImportRepository
import com.macedonga.visor.presentation.home.HomeViewModel
import com.macedonga.visor.presentation.stage.StageDebug
import java.lang.Integer
import java.lang.reflect.ParameterizedType
import java.lang.reflect.Proxy
import java.lang.reflect.Type
import java.lang.reflect.WildcardType
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Home's ViewModel, not its screen, decides when the glasses are reached and when their battery is asked for. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class HomeConnectTest {
    private val running = MutableStateFlow(false)
    private val state = MutableStateFlow(GlassesState())
    private val stopped = MutableStateFlow(false)
    private val stored = MutableStateFlow<List<KnownPair>?>(null)
    private var starts = 0
    private var asked = 0

    // Every getter a flow of its own; the ones the rule reads are the test's.
    private inline fun <reified T> fake(vararg values: Pair<String, Any?>): T =
        Proxy.newProxyInstance(javaClass.classLoader, arrayOf(T::class.java)) { _, m, _ ->
            val given = values.toMap()
            when {
                m.name in given -> given[m.name]
                m.name == "start" -> {
                    starts++; Unit
                }

                m.name == "refreshDeviceState" -> {
                    asked++; Unit
                }

                StateFlow::class.java.isAssignableFrom(m.returnType) -> MutableStateFlow(emptyOf(m.genericReturnType))
                m.returnType == Void.TYPE -> Unit
                else -> error("not faked: ${m.name}")
            }
        } as T

    private fun model(): HomeViewModel {
        val args = HomeViewModel::class.java.constructors.single().parameterTypes.map { type ->
            when (type) {
                GlassesRepository::class.java -> fake<GlassesRepository>(
                    "getRunning" to running,
                    "getState" to state
                )

                ConnectionControl::class.java -> fake<ConnectionControl>("getStoppedByUser" to stopped)
                PairRepository::class.java -> fake<PairRepository>("getStored" to stored)
                MediaImportRepository::class.java -> fake<MediaImportRepository>(
                    "getSaved" to MutableSharedFlow<Int>(),
                    "getImporting" to MutableStateFlow(false)
                )

                StageDebug::class.java -> StageDebug()

                else -> Proxy.newProxyInstance(javaClass.classLoader, arrayOf(type)) { _, m, _ ->
                    if (StateFlow::class.java.isAssignableFrom(m.returnType)) MutableStateFlow(
                        emptyOf(m.genericReturnType)
                    ) else null
                }
            }
        }
        return HomeViewModel::class.java.constructors.single()
            .newInstance(*args.toTypedArray()) as HomeViewModel
    }

    private fun settle() = shadowOf(Looper.getMainLooper()).idle()

    @Test
    fun `the rule`() {
        assertTrue(
            HomeViewModel.dueToConnect(
                allowed = true,
                paired = true,
                running = false,
                stoppedByUser = false
            )
        )
        assertFalse("not in view", HomeViewModel.dueToConnect(null, true, false, false))
        assertFalse("no Bluetooth", HomeViewModel.dueToConnect(false, true, false, false))
        assertFalse("store not read", HomeViewModel.dueToConnect(true, null, false, false))
        assertFalse("running", HomeViewModel.dueToConnect(true, true, true, false))
        assertFalse("let go by hand", HomeViewModel.dueToConnect(true, true, false, true))
    }

    @Test
    fun `in view and paired, the glasses are reached, but not after a disconnect by hand`() {
        val m = model()
        stored.value = listOf(KnownPair("S", "00:11:22:33:44:55"))
        settle()
        assertEquals("not in view", 0, starts)
        m.shown(allowed = true); settle()
        assertEquals(1, starts)
        running.value = true; settle()
        stopped.value = true; running.value = false; settle()
        assertEquals("let go by hand", 1, starts)
        m.hidden(); stopped.value = false; settle()
        assertEquals("out of view", 1, starts)
    }

    @Test
    fun `the battery is asked for while the home is in view and the link is up`() {
        val m = model()
        m.shown(allowed = true); settle()
        assertEquals("no link", 0, asked)
        state.value = GlassesState(link = LinkState.READY); settle()
        assertEquals(1, asked)
        m.hidden(); settle()
        state.value = GlassesState(link = LinkState.CONNECTING); state.value =
            GlassesState(link = LinkState.READY); settle()
        assertEquals("out of view", 1, asked)
    }

    // The model works its first state out at once: each flow starts at an empty value of its own type.
    private fun emptyOf(type: Type): Any? {
        val arg = (type as? ParameterizedType)?.actualTypeArguments?.firstOrNull() ?: return null
        val raw = when (arg) {
            is ParameterizedType -> arg.rawType as Class<*>
            is WildcardType -> (arg.upperBounds.first() as? Class<*>) ?: return null
            is Class<*> -> arg
            else -> return null
        }
        return when {
            raw == java.lang.Boolean::class.java -> false
            raw == Integer::class.java -> 0
            raw == java.lang.Long::class.java -> 0L
            raw == java.lang.Float::class.java -> 0f
            raw == String::class.java -> ""
            List::class.java.isAssignableFrom(raw) -> emptyList<Any>()
            Set::class.java.isAssignableFrom(raw) -> emptySet<Any>()
            Map::class.java.isAssignableFrom(raw) -> emptyMap<Any, Any>()
            else -> allDefaults(raw)
        }
    }

    // A Kotlin class whose every parameter has a default, built through its defaults constructor:
    // its n parameters, a bit mask of 32 of them per Int saying "use the default", and a marker. Else none.
    private fun allDefaults(raw: Class<*>): Any? {
        val c =
            raw.declaredConstructors.firstOrNull { it.parameterTypes.lastOrNull()?.name == "kotlin.jvm.internal.DefaultConstructorMarker" }
                ?: return zeros(raw)
        val types = c.parameterTypes
        val n = (0 until types.size).first { it + (it + 31) / 32 == types.size - 1 }
        val args = types.mapIndexed<Class<*>, Any?> { i, t ->
            when {
                i >= n -> if (i < types.size - 1) -1 else null
                t == Boolean::class.javaPrimitiveType -> false
                t == Int::class.javaPrimitiveType -> 0
                t == Long::class.javaPrimitiveType -> 0L
                t == Float::class.javaPrimitiveType -> 0f
                t == Double::class.javaPrimitiveType -> 0.0
                else -> null
            }
        }
        return runCatching {
            c.isAccessible = true; c.newInstance(*args.toTypedArray())
        }.getOrNull()
    }

    // No defaults: its first constructor, every primitive zero and every object empty.
    private fun zeros(raw: Class<*>): Any? {
        val c = raw.declaredConstructors.firstOrNull() ?: return null
        val args = c.parameterTypes.map<Class<*>, Any?> { t ->
            when (t) {
                Boolean::class.javaPrimitiveType -> false
                Int::class.javaPrimitiveType -> 0
                Long::class.javaPrimitiveType -> 0L
                Float::class.javaPrimitiveType -> 0f
                Double::class.javaPrimitiveType -> 0.0
                else -> null
            }
        }
        return runCatching {
            c.isAccessible = true; c.newInstance(*args.toTypedArray())
        }.getOrNull()
    }
}
