package com.macedonga.visor.presentation.stage

import android.content.Context
import android.opengl.Matrix
import android.util.Log
import android.view.Choreographer
import android.view.Surface
import android.view.TextureView
import com.google.android.filament.Box
import com.google.android.filament.Camera
import com.google.android.filament.ColorGrading
import com.google.android.filament.Engine
import com.google.android.filament.EntityManager
import com.google.android.filament.Filament
import com.google.android.filament.IndirectLight
import com.google.android.filament.LightManager
import com.google.android.filament.MaterialInstance
import com.google.android.filament.PBRNeutralToneMapper
import com.google.android.filament.Renderer
import com.google.android.filament.Scene
import com.google.android.filament.SwapChain
import com.google.android.filament.Texture
import com.google.android.filament.View
import com.google.android.filament.Viewport
import com.google.android.filament.android.UiHelper
import com.google.android.filament.gltfio.AssetLoader
import com.google.android.filament.gltfio.FilamentAsset
import com.google.android.filament.gltfio.Gltfio
import com.google.android.filament.gltfio.ResourceLoader
import com.google.android.filament.gltfio.UbershaderProvider
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/** What the stage asks of the glasses this frame. Written by Compose, read by the renderer, both on the main thread. */
class GlassesPose {
    /** Each temple, 0 open to 1 folded. */
    var foldLeft = 0f
    var foldRight = 0f

    /** How far the framing has followed the pair as it folds: 0 framed open, 1 framed folded. */
    var framing = 0f
    var yawDegrees = 0f

    /** A gesture of the pair's own: the dip of a nod, the turn of a shake. */
    var pitchDegrees = 0f
    var gestureYaw = 0f

    /** From the phone's tilt: a few degrees of turn and lean, and a few millimetres of drift. */
    var tiltYawDegrees = 0f
    var tiltPitchDegrees = 0f
    var shiftX = 0f
    var shiftY = 0f

    /** Sideways out of the light, in stage widths. */
    var slide = 0f

    /** Its own slow drift, so it never looks frozen. */
    var idleYaw = 0f
    var idlePitch = 0f
    var idleRoll = 0f
    var idleLift = 0f
    var led = 0f

    /** Where a screen that tells a story turns and leans the pair, on top of everything else. */
    var viewYaw = 0f
    var viewPitch = 0f

    /** The notification LED inside the frame, 0 off to 1 lit blue, and the capture button lit up, 0 to 1. */
    var innerLed = 0f
    var button = 0f

    /** The model's material variants for the pair's look, best first: the first the model has is drawn. */
    var variants = null.variants()

    /** Which frame is drawn; another loads in its place on the next frame. */
    var model = FrameModel.WAYFARER
}

/** The glasses, drawn by Filament into a transparent TextureView only when the light, the pose or the surface changed. */
class GlassesRenderer(
    private val context: Context,
    private val light: LightFrame,
    private val pose: GlassesPose
) {
    private val studio = Studio()

    private val engine: Engine
    private val renderer: Renderer
    private val scene: Scene
    private val view: View
    private val grading: ColorGrading
    private val camera: Camera
    private val cameraEntity: Int
    private val materials: UbershaderProvider
    private val loader: AssetLoader
    private val resources: ResourceLoader
    private var model: Model? = null
    private val key: Int
    private val fill: Int
    private val reflections: Texture
    private val ibl: IndirectLight
    private val ledLight: Int
    private val buttonLight: Int
    private var target: Target? = null
    private var framedFor = 0L
    private val choreographer = Choreographer.getInstance()
    private var pending = false
    private var destroyed = false
    private var lastSignature = FloatArray(0)

    init {
        Filament.init()
        Gltfio.init()
        engine = Engine.create()
        renderer = engine.createRenderer().apply {
            clearOptions = clearOptions.apply {
                clear = true
                clearColor = doubleArrayOf(0.0, 0.0, 0.0, 0.0)
            }
        }
        scene = engine.createScene()
        cameraEntity = EntityManager.get().create()
        // Exposure 1.3: f/1, 1.56 s, ISO 100.
        camera = engine.createCamera(cameraEntity).apply { setExposure(1f, 1.56f, 100f) }
        grading = ColorGrading.Builder().toneMapper(PBRNeutralToneMapper()).build(engine)
        view = engine.createView().apply {
            scene = this@GlassesRenderer.scene
            camera = this@GlassesRenderer.camera
            blendMode = View.BlendMode.TRANSLUCENT
            antiAliasing = View.AntiAliasing.FXAA
            // Filament's dither lifts every transparent pixel a hair above black, and on OLED the view's edge shows.
            dithering = View.Dithering.NONE
            multiSampleAntiAliasingOptions = multiSampleAntiAliasingOptions.apply {
                enabled = true
                sampleCount = 4
            }
            colorGrading = grading
        }

        val radiance = studio.radiance()
        reflections = studio.reflections(engine, radiance)
        ibl = IndirectLight.Builder().reflections(reflections)
            .irradiance(2, studio.irradiance(radiance)).intensity(1f).build(engine)
        scene.indirectLight = ibl

        // A sun with a wide disc: its highlights spread like a big diffuser's instead of a point's.
        key = light(LightManager.Type.SUN) {
            direction(-0.25f, -1f, -0.45f)
            sunAngularRadius(14f)
            sunHaloSize(0f)
        }
        // A soft fill from above-left of the camera, so the black acetate front shows its shape.
        fill = light(LightManager.Type.SUN) {
            direction(0.22f, -0.32f, -1f)
            sunAngularRadius(24f)
            sunHaloSize(0f)
        }

        materials = UbershaderProvider(engine)
        loader = AssetLoader(engine, materials, EntityManager.get())
        resources = ResourceLoader(engine)
        model = Model(pose.model)
        // Small point lights at the marks, so the frame around them catches their colour.
        ledLight = light(LightManager.Type.POINT) {
            color(INNER_LED_COLOR[0], INNER_LED_COLOR[1], INNER_LED_COLOR[2])
            intensity(0f)
            falloff(MARK_FALLOFF)
        }
        buttonLight = light(LightManager.Type.POINT) {
            color(BUTTON_COLOR[0], BUTTON_COLOR[1], BUTTON_COLOR[2])
            intensity(0f)
            falloff(MARK_FALLOFF)
        }
    }

    /** A part of the model drawn only while it is lit. */
    private inner class Mark(val entity: Int, val material: MaterialInstance) {
        var shown = true

        fun show(on: Boolean) {
            if (on == shown) return
            shown = on
            if (on) scene.addEntity(entity) else scene.removeEntities(intArrayOf(entity))
        }
    }

    /** One frame's model in the scene, and the parts of it the stage lights. */
    private inner class Model(val frame: FrameModel) {
        val asset: FilamentAsset? = loader.createAsset(readModel(context, frame.asset))
        val led: MaterialInstance?
        val innerLed: Mark?
        val button: Mark?
        var loaded = false
        var appliedVariants = emptyList<String>()

        init {
            if (asset == null) Log.w(TAG, "the glasses model ${frame.asset} did not load")
            asset?.let {
                resources.asyncBeginLoad(it)
                scene.addEntities(it.entities)
            }
            led = asset?.getFirstEntityByName("led")?.let { materialOf(it) }
            innerLed = mark(asset, "inner_led")
            button = mark(asset, "button")
        }

        fun destroy() {
            if (!loaded) resources.asyncCancelLoad()
            asset?.let {
                scene.removeEntities(it.entities)
                loader.destroyAsset(it)
            }
        }
    }

    /** The model the pose asks for, loaded in place of the one shown when that is another frame. */
    private fun current(): Model? {
        if (destroyed) return null
        model?.takeIf { it.frame == pose.model }?.let { return it }
        model?.destroy()
        lastSignature = FloatArray(0)
        return Model(pose.model).also { model = it }
    }

    private fun mark(asset: FilamentAsset?, name: String): Mark? {
        val e = asset?.getFirstEntityByName(name)?.takeIf { it != 0 } ?: return null
        val mi = materialOf(e) ?: return null
        return Mark(e, mi).also { it.show(false) }
    }

    private fun materialOf(entity: Int): MaterialInstance? {
        val rm = engine.renderableManager
        return rm.getInstance(entity).takeIf { it != 0 }?.let { rm.getMaterialInstanceAt(it, 0) }
    }

    fun attach(textureView: TextureView) {
        if (target?.view === textureView) return
        target?.release()
        textureView.isOpaque = false
        target = Target(textureView)
    }

    /** Stops drawing into [textureView]: its surface goes, the scene and the model stay loaded for the next one. */
    fun detach(textureView: TextureView) {
        if (target?.view === textureView) {
            target?.release()
            target = null
        }
    }

    /** Nothing on screen shows the pair: no frames are drawn until it is wanted again. */
    var paused = false
        set(value) {
            if (field == value) return
            field = value
            if (!value) {
                lastSignature = FloatArray(0)
                invalidate()
            }
        }

    /** Ask for a frame; cheap to call every vsync, it draws only if something changed. */
    fun invalidate() {
        if (pending || destroyed) return
        pending = true
        choreographer.postFrameCallback(onFrame)
    }

    private val onFrame = Choreographer.FrameCallback { now ->
        pending = false
        draw(now)
    }

    private fun draw(frameTimeNanos: Long) {
        if (paused) return
        val t = target ?: return
        val chain = t.chain ?: return
        val model = current() ?: return
        val asset = model.asset ?: return
        if (!model.loaded) {
            resources.asyncUpdateLoad()
            if (resources.asyncGetLoadProgress() >= 1f) {
                model.loaded = true
                asset.releaseSourceData()
            } else {
                invalidate()
            }
        }
        val signature = floatArrayOf(
            light.level,
            light.flash,
            light.core[0],
            light.core[1],
            light.core[2],
            pose.foldLeft,
            pose.foldRight,
            pose.framing,
            pose.yawDegrees,
            pose.pitchDegrees,
            pose.tiltYawDegrees,
            pose.tiltPitchDegrees,
            pose.shiftX,
            pose.shiftY,
            pose.slide,
            pose.idleYaw,
            pose.idlePitch,
            pose.idleRoll,
            pose.idleLift,
            pose.gestureYaw,
            pose.led,
            pose.viewYaw,
            pose.viewPitch,
            pose.innerLed,
            pose.button,
            if (model.loaded) 1f else 0f,
        )
        if (model.loaded && pose.variants == model.appliedVariants && signature.contentEqualsApprox(
                lastSignature
            )
        ) return
        lastSignature = signature

        if (pose.variants != model.appliedVariants) {
            val names = asset.instance.materialVariantNames
            pose.variants.firstNotNullOfOrNull { v -> names.indexOf(v).takeIf { it >= 0 } }
                ?.let(asset.instance::applyMaterialVariant)
            model.appliedVariants = pose.variants
            polishLenses(asset)
        }
        fold(asset)
        place(asset, model.frame)
        shine(model)
        if (!t.helper.isReadyToRender || t.width == 0) return
        val size = t.width.toLong() shl 32 or t.height.toLong()
        if (size != framedFor) frame(t.width, t.height)
        if (renderer.beginFrame(chain, frameTimeNanos)) {
            renderer.render(view)
            renderer.endFrame()
        } else {
            // Filament skipped this frame: draw it on the next vsync.
            lastSignature = FloatArray(0)
            invalidate()
        }
    }

    /** Lenses a little rough, so the key light's disc has no hard edge. */
    private fun polishLenses(asset: FilamentAsset) {
        val rm = engine.renderableManager
        for (e in asset.entities) {
            val r = rm.getInstance(e).takeIf { it != 0 } ?: continue
            for (p in 0 until rm.getPrimitiveCount(r)) {
                val mi = rm.getMaterialInstanceAt(r, p)
                if (mi.name.startsWith("lens") && mi.material.hasParameter("roughnessFactor")) mi.setParameter(
                    "roughnessFactor",
                    LENS_ROUGHNESS
                )
            }
        }
    }

    private fun fold(asset: FilamentAsset) {
        val animator = asset.instance.animator
        for (i in 0 until animator.animationCount) {
            val amount = when (animator.getAnimationName(i)) {
                "fold_l" -> pose.foldLeft
                "fold_r" -> pose.foldRight
                else -> continue
            }
            // The animator wraps time at the clip's end, so exactly 1 would spring the temple open again.
            animator.applyAnimation(i, amount.coerceIn(0f, 0.999f))
        }
        // A skinned model folds by its hinge bones, which move the temples only through the bone matrices.
        animator.updateBoneMatrices()
    }

    private fun place(asset: FilamentAsset, frame: FrameModel) {
        val m = FloatArray(16)
        Matrix.setIdentityM(m, 0)
        // Folded they are flatter, so they settle a little lower into the light.
        // A stage width is twice the radius the camera fits.
        Matrix.translateM(
            m,
            0,
            pose.shiftX + pose.slide * 2 * FIT_RADIUS.toFloat(),
            pose.shiftY + pose.idleLift - CLOSED_DROP * pose.framing,
            0f
        )
        Matrix.rotateM(m, 0, pose.idleRoll, 0f, 0f, 1f)
        Matrix.rotateM(
            m,
            0,
            pose.pitchDegrees + pose.tiltPitchDegrees + pose.idlePitch + pose.viewPitch,
            1f,
            0f,
            0f
        )
        Matrix.rotateM(
            m,
            0,
            REST_YAW + pose.yawDegrees + pose.tiltYawDegrees + pose.idleYaw + pose.gestureYaw + pose.viewYaw,
            0f,
            1f,
            0f
        )
        // The model is centred open; folded, its middle moves forward, so it slides back to stay on the spot.
        Matrix.translateM(m, 0, 0f, 0f, -frame.closedCentreZ * pose.framing)
        val tm = engine.transformManager
        tm.setTransform(tm.getInstance(asset.root), m)
    }

    private fun shine(model: Model) {
        val lm = engine.lightManager
        // The square root lifts the dim moods most, so the pair reads in every state; zero stays dark for the way in.
        val lit = sqrt(max(light.level, 0f))
        val level = lit + light.flash
        val (r, g, b) = light.flashedCore()
        lm.getInstance(key).let {
            lm.setColor(it, r, g, b)
            lm.setIntensity(it, KEY_LUX * level)
        }
        lm.getInstance(fill).let {
            lm.setColor(it, r, g, b)
            lm.setIntensity(it, FILL_LUX * level)
        }
        // The studio never goes fully dark, so a pair out of reach still shows its outline.
        ibl.intensity = IBL * (0.18f + 0.82f * lit.coerceAtMost(1.1f))
        model.led?.let {
            val e = LED_STRENGTH * pose.led
            it.emit(e, e, e)
        }
        glow(
            model.innerLed,
            ledLight,
            pose.innerLed,
            INNER_LED_COLOR,
            INNER_LED_STRENGTH,
            INNER_LED_LUMENS
        )
        glow(model.button, buttonLight, pose.button, BUTTON_COLOR, BUTTON_STRENGTH, BUTTON_LUMENS)
    }

    private fun MaterialInstance.emit(r: Float, g: Float, b: Float) {
        if (material.hasParameter("emissiveStrength")) setParameter("emissiveStrength", 1f)
        if (material.hasParameter("emissiveFactor")) setParameter("emissiveFactor", r, g, b)
    }

    private fun glow(
        mark: Mark?,
        lightEntity: Int,
        level: Float,
        colour: FloatArray,
        strength: Float,
        lumens: Float
    ) {
        mark ?: return
        mark.show(level > 0f)
        val e = strength * level
        mark.material.emit(colour[0] * e, colour[1] * e, colour[2] * e)
        val lm = engine.lightManager
        val li = lm.getInstance(lightEntity)
        lm.setIntensity(li, lumens * level)
        worldCentre(mark.entity)?.let { (x, y, z) -> lm.setPosition(li, x, y, z) }
    }

    /** The centre of a part's box, in the world, as the pose last placed it; [mirrorX] mirrors the box across the model first. */
    private fun worldCentre(entity: Int, mirrorX: Boolean = false): FloatArray? {
        val rm = engine.renderableManager
        val instance = rm.getInstance(entity).takeIf { it != 0 } ?: return null
        val box = Box()
        rm.getAxisAlignedBoundingBox(instance, box)
        val c = box.center
        val tm = engine.transformManager
        val world = FloatArray(16)
        tm.getWorldTransform(tm.getInstance(entity), world)
        val p = FloatArray(4)
        Matrix.multiplyMV(
            p,
            0,
            world,
            0,
            floatArrayOf(if (mirrorX) -c[0] else c[0], c[1], c[2], 1f),
            0
        )
        return floatArrayOf(p[0], p[1], p[2])
    }

    /** Where the named part's centre is in the view, as fractions of its width and height, for the current pose. */
    fun partOnScreen(name: String): Pair<Float, Float>? {
        poseForProjection()
        val entity = model?.asset?.getFirstEntityByName(name)?.takeIf { it != 0 } ?: return null
        val p = worldCentre(entity) ?: return null
        return project(p[0], p[1], p[2])
    }

    private fun project(x: Float, y: Float, z: Float): Pair<Float, Float>? {
        val view = DoubleArray(16).also { camera.getViewMatrix(it) }
        val projection = DoubleArray(16).also { camera.getProjectionMatrix(it) }
        val clip =
            mul(projection, mul(view, doubleArrayOf(x.toDouble(), y.toDouble(), z.toDouble(), 1.0)))
        if (clip[3] == 0.0) return null
        return ((clip[0] / clip[3] + 1) / 2).toFloat() to ((1 - clip[1] / clip[3]) / 2).toFloat()
    }

    /** Where the camera's glass is in the view: the capture LED's box, mirrored. */
    fun cameraOnScreen(): Pair<Float, Float>? {
        poseForProjection()
        return model?.asset?.getFirstEntityByName("led")?.takeIf { it != 0 }
            ?.let { worldCentre(it, mirrorX = true) }?.let { project(it[0], it[1], it[2]) }
    }

    /** Folds, places and frames the pair as a draw would, so a projection holds while nothing is drawn. */
    private fun poseForProjection() {
        val model = current() ?: return
        val asset = model.asset ?: return
        fold(asset)
        place(asset, model.frame)
        val t = target?.takeIf { it.width > 0 && it.height > 0 } ?: return
        if ((t.width.toLong() shl 32 or t.height.toLong()) != framedFor) frame(t.width, t.height)
    }

    private fun mul(m: DoubleArray, v: DoubleArray) =
        DoubleArray(4) { r -> (0 until 4).sumOf { k -> m[k * 4 + r] * v[k] } }

    private fun light(type: LightManager.Type, setup: LightManager.Builder.() -> Unit): Int {
        val e = EntityManager.get().create()
        LightManager.Builder(type).castShadows(false).color(1f, 1f, 1f).apply(setup)
            .build(engine, e)
        scene.addEntity(e)
        return e
    }

    private fun frame(width: Int, height: Int) {
        framedFor = width.toLong() shl 32 or height.toLong()
        view.viewport = Viewport(0, 0, width, height)
        val aspect = width.toDouble() / height
        camera.setProjection(FOV_DEGREES, aspect, 0.05, 5.0, Camera.Fov.VERTICAL)
        // The pair fills about nine tenths of the width; on a tall stage that is the limit, not the height.
        val halfWidth = Math.tan(Math.toRadians(FOV_DEGREES / 2)) * aspect
        val distance = FIT_RADIUS / halfWidth
        val elevation = Math.toRadians(ELEVATION_DEGREES)
        camera.lookAt(
            0.0, distance * Math.sin(elevation) + LOOK_Y, distance * Math.cos(elevation),
            0.0, LOOK_Y, 0.0,
            0.0, 1.0, 0.0,
        )
        lastSignature = FloatArray(0)
    }

    fun destroy() {
        if (destroyed) return
        destroyed = true
        choreographer.removeFrameCallback(onFrame)
        target?.release()
        target = null
        model?.destroy()
        model = null
        resources.destroy()
        loader.destroy()
        materials.destroyMaterials()
        materials.destroy()
        for (e in intArrayOf(key, fill, ledLight, buttonLight)) {
            engine.destroyEntity(e)
            EntityManager.get().destroy(e)
        }
        engine.destroyIndirectLight(ibl)
        engine.destroyTexture(reflections)
        engine.destroyRenderer(renderer)
        engine.destroyView(view)
        engine.destroyColorGrading(grading)
        engine.destroyScene(scene)
        engine.destroyCameraComponent(cameraEntity)
        EntityManager.get().destroy(cameraEntity)
        engine.destroy()
    }

    /** One view drawn into, with its own surface and size. */
    private inner class Target(val view: TextureView) : UiHelper.RendererCallback {
        val helper = UiHelper(UiHelper.ContextErrorPolicy.DONT_CHECK)
        var chain: SwapChain? = null
        var width = 0
        var height = 0

        init {
            helper.isOpaque = false
            helper.renderCallback = this
            helper.attachTo(view)
        }

        fun release() {
            helper.detach()
            dropChain()
        }

        override fun onNativeWindowChanged(surface: Surface) {
            chain?.let { engine.destroySwapChain(it) }
            chain = engine.createSwapChain(surface, helper.swapChainFlags)
            lastSignature = FloatArray(0)
            invalidate()
        }

        override fun onDetachedFromSurface() = dropChain()

        override fun onResized(width: Int, height: Int) {
            this.width = width
            this.height = height
            lastSignature = FloatArray(0)
            invalidate()
        }

        private fun dropChain() {
            chain?.let {
                engine.destroySwapChain(it)
                engine.flushAndWait()
            }
            chain = null
        }
    }

    private fun readModel(context: Context, model: String): ByteBuffer {
        val bytes = context.assets.open(model).use { it.readBytes() }
        return ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder()).put(bytes)
            .apply { rewind() }
    }

    private companion object {
        const val TAG = "Visor"
        const val FOV_DEGREES = 24.0
        const val ELEVATION_DEGREES = 15.0
        const val FIT_RADIUS = 0.128
        const val LOOK_Y = -0.004
        const val REST_YAW = -24f

        /** How far the folded pair settles below the open one. */
        const val CLOSED_DROP = 0.007f
        const val LENS_ROUGHNESS = 0.22f
        const val KEY_LUX = 6f
        const val FILL_LUX = 2.7f
        const val IBL = 2.6f
        const val LED_STRENGTH = 40f
        val INNER_LED_COLOR = floatArrayOf(0.12f, 0.42f, 1f)
        val BUTTON_COLOR = floatArrayOf(0.82f, 0.88f, 1f)
        const val INNER_LED_STRENGTH = 60f
        const val BUTTON_STRENGTH = 14f

        /** In lumens: the camera's long exposure makes a hundredth of a lumen read at a centimetre. */
        const val INNER_LED_LUMENS = 0.02f
        const val BUTTON_LUMENS = 0.012f
        const val MARK_FALLOFF = 0.035f
    }
}

private fun FloatArray.contentEqualsApprox(other: FloatArray) =
    size == other.size && indices.all { abs(this[it] - other[it]) < 1e-5f }
