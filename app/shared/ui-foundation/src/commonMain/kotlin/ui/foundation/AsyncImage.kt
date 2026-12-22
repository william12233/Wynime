package com.wynime.app.ui.foundation

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.DefaultAlpha
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import com.github.panpf.sketch.AsyncImageState
import com.github.panpf.sketch.Image
import com.github.panpf.sketch.LocalPlatformContext
import com.github.panpf.sketch.PlatformContext
import com.github.panpf.sketch.Sketch
import com.github.panpf.sketch.asBitmapOrNull
import com.github.panpf.sketch.cache.CachePolicy
import com.github.panpf.sketch.cache.DiskCache
import com.github.panpf.sketch.cache.MemoryCache
import com.github.panpf.sketch.cache.internal.LruMemoryCache
import com.github.panpf.sketch.decode.supportSvg
import com.github.panpf.sketch.painter.asEquitable
import com.github.panpf.sketch.rememberAsyncImagePainter
import com.github.panpf.sketch.rememberAsyncImageState
import com.github.panpf.sketch.request.ComposableImageRequest
import com.github.panpf.sketch.request.ImageOptions
import com.github.panpf.sketch.request.ImageRequest
import com.github.panpf.sketch.request.ImageResult
import com.github.panpf.sketch.request.LoadState
import com.github.panpf.sketch.request.RequestContext
import com.github.panpf.sketch.resize.Precision
import com.github.panpf.sketch.resize.Scale
import com.github.panpf.sketch.resize.ScaleDecider
import com.github.panpf.sketch.state.PainterStateImage
import com.github.panpf.sketch.state.StateImage
import com.github.panpf.sketch.target.Target
import com.github.panpf.sketch.transform.TransformResult
import com.github.panpf.sketch.transform.Transformation
import com.github.panpf.sketch.transition.Transition
import com.github.panpf.sketch.util.Size
import com.github.panpf.sketch.util.asComposeImageBitmap
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import com.wynime.app.platform.LocalContext
import com.wynime.app.platform.files
import com.wynime.utils.io.absolutePath
import com.wynime.utils.io.resolve
import com.wynime.utils.ktor.ScopedHttpClient
import com.wynime.utils.platform.isDesktop
import kotlin.math.roundToInt
import okio.Path
import okio.Path.Companion.toPath
import com.github.panpf.sketch.AsyncImage as SketchAsyncImage

private const val MEBIBYTE = 1024L * 1024L
private const val IMAGE_DOWNLOAD_CACHE_SIZE = 100L * MEBIBYTE

private const val ANI_IMAGE_CACHE_DIRECTORY = "image-cache"
private const val IMAGE_REQUEST_SIZE_DEBOUNCE_MILLIS = 150L

val LocalSketch = staticCompositionLocalOf<Sketch> {
    error("No Ani image loader provided")
}

@Immutable
data class WynimeImageLoadSuccess(
    val bitmap: ImageBitmap?,
    val width: Int,
    val height: Int,
)

internal fun ImageResult.Success.toWynimeImageLoadSuccess(): WynimeImageLoadSuccess = WynimeImageLoadSuccess(
    bitmap = image.asBitmapOrNull()?.asComposeImageBitmap(),
    width = imageInfo.width,
    height = imageInfo.height,
)

@Stable
inline val defaultFilterQuality: FilterQuality
    @Composable get() = if (LocalPlatform.current.isDesktop()) FilterQuality.High else FilterQuality.Low

@Composable
fun rememberWynimeSketchInstance(client: ScopedHttpClient): Sketch {
    val context = LocalPlatformContext.current
    val imageCacheDirectory = LocalContext.current.files.cacheDir
        .resolve(ANI_IMAGE_CACHE_DIRECTORY)
        .absolutePath
        .toPath()
    val sketch = remember(context, client, imageCacheDirectory) {
        createDefaultSketch(context, client, imageCacheDirectory)
    }
    DisposableEffect(sketch) {
        onDispose(sketch::shutdown)
    }
    return sketch
}

/**
 * With [sizeToDisplay], the layout must provide both dimensions independently of the bitmap.
 * The request starts after measurement and caps the cached bitmap at the size needed to fill the image bounds.
 */
@Composable
fun AsyncImage(
    model: String?,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    placeholder: Painter? = null,
    error: Painter? = null,
    fallback: Painter? = error,
    onLoading: (() -> Unit)? = null,
    onSuccess: ((WynimeImageLoadSuccess) -> Unit)? = null,
    onError: ((Throwable?) -> Unit)? = null,
    alignment: Alignment = Alignment.Center,
    contentScale: ContentScale = ContentScale.Fit,
    alpha: Float = DefaultAlpha,
    colorFilter: ColorFilter? = null,
    filterQuality: FilterQuality = defaultFilterQuality,
    clipToBounds: Boolean = true,
    crossfade: Boolean = false,
    crossfadeDurationMillis: Int? = null,
    sizeToDisplay: Boolean = false,
) {
    val state = rememberAsyncImageState()
    WynimeAsyncImage(
        model = model,
        contentDescription = contentDescription,
        state = state,
        modifier = modifier,
        placeholder = placeholder,
        error = error,
        fallback = fallback,
        onLoading = onLoading,
        onSuccess = onSuccess,
        onError = onError,
        alignment = alignment,
        contentScale = contentScale,
        alpha = alpha,
        colorFilter = colorFilter,
        filterQuality = filterQuality,
        clipToBounds = clipToBounds,
        crossfade = crossfade,
        crossfadeDurationMillis = crossfadeDurationMillis,
        sizeToDisplay = sizeToDisplay,
    )
}

@Composable
internal fun WynimeAsyncImage(
    model: String?,
    contentDescription: String?,
    state: AsyncImageState,
    modifier: Modifier = Modifier,
    placeholder: Painter? = null,
    error: Painter? = null,
    fallback: Painter? = error,
    onLoading: (() -> Unit)? = null,
    onSuccess: ((WynimeImageLoadSuccess) -> Unit)? = null,
    onError: ((Throwable?) -> Unit)? = null,
    alignment: Alignment = Alignment.Center,
    contentScale: ContentScale = ContentScale.Fit,
    alpha: Float = DefaultAlpha,
    colorFilter: ColorFilter? = null,
    filterQuality: FilterQuality = defaultFilterQuality,
    clipToBounds: Boolean = true,
    crossfade: Boolean = false,
    crossfadeDurationMillis: Int? = null,
    sizeToDisplay: Boolean = false,
) {
    var requestSize by remember { mutableStateOf<IntSize?>(null) }
    var pendingRequestSize by remember { mutableStateOf<IntSize?>(null) }
    // Bucketed sizes (toWynimeImageRequestSize) already collapse small changes;
    // debounce the rest so dragging a desktop window does not refetch per frame.
    // The first measurement applies immediately so sizeToDisplay can start loading.
    LaunchedEffect(pendingRequestSize) {
        val pending = pendingRequestSize ?: return@LaunchedEffect
        if (pending == requestSize) return@LaunchedEffect
        delay(IMAGE_REQUEST_SIZE_DEBOUNCE_MILLIS)
        requestSize = pending
    }
    val measuredModifier = modifier.onSizeChanged { size ->
        if (!sizeToDisplay || (size.width > 0 && size.height > 0)) {
            val bucketed = size.toWynimeImageRequestSize()
            if (requestSize == null) requestSize = bucketed else pendingRequestSize = bucketed
        }
    }
    if (sizeToDisplay && requestSize == null) {
        Box(measuredModifier)
        return
    }

    val placeholderStateImage = rememberStateImage(placeholder, "placeholder")
    val errorStateImage = rememberStateImage(error, "error")
    val fallbackStateImage = rememberStateImage(fallback, "fallback")

    val request = ComposableImageRequest(model) {
        if (placeholderStateImage != null) placeholder(placeholderStateImage)
        if (errorStateImage != null) error(errorStateImage)
        if (fallbackStateImage != null) fallback(fallbackStateImage)

        configureWynimeImageRequest(
            contentScale = contentScale,
            alignment = alignment,
            requestSize = requestSize,
            sizeToDisplay = sizeToDisplay,
        )

        configureWynimeImageCrossfade(crossfade, crossfadeDurationMillis)
    }

    ImageLoadStateEffect(state, onLoading, onSuccess, onError)
    SketchAsyncImage(
        request = request,
        sketch = LocalSketch.current,
        contentDescription = contentDescription,
        modifier = measuredModifier,
        state = state,
        alignment = alignment,
        contentScale = contentScale,
        alpha = alpha,
        colorFilter = colorFilter,
        filterQuality = filterQuality,
        clipToBounds = clipToBounds,
    )
}

internal fun ImageRequest.Builder.configureWynimeImageCrossfade(
    crossfade: Boolean,
    crossfadeDurationMillis: Int? = null,
) {
    // Default off: lists/grids scrolling fast should not pay a fade per item.
    // Detail/hero callers opt in explicitly with crossfade = true.
    when {
        !crossfade -> transitionFactory(NoImageTransitionFactory)
        crossfadeDurationMillis != null -> crossfade(crossfadeDurationMillis)
        else -> crossfade(true)
    }
}

private data object NoImageTransitionFactory : Transition.Factory {
    override val key: String = "WynimeNoImageTransition"

    override fun create(sketch: Sketch, request: ImageRequest, target: Target, result: ImageResult): Transition? = null
}

@Composable
private fun ImageLoadStateEffect(
    state: AsyncImageState,
    onLoading: (() -> Unit)?,
    onSuccess: ((WynimeImageLoadSuccess) -> Unit)?,
    onError: ((Throwable?) -> Unit)?,
) {
    val currentOnLoading by rememberUpdatedState(onLoading)
    val currentOnSuccess by rememberUpdatedState(onSuccess)
    val currentOnError by rememberUpdatedState(onError)

    val loadState = state.loadState

    LaunchedEffect(loadState) {
        dispatchImageLoadState(
            loadState = loadState,
            onLoading = currentOnLoading,
            onSuccess = currentOnSuccess,
            onError = currentOnError,
        )
    }
}

internal fun dispatchImageLoadState(
    loadState: LoadState?,
    onLoading: (() -> Unit)?,
    onSuccess: ((WynimeImageLoadSuccess) -> Unit)?,
    onError: ((Throwable?) -> Unit)?,
) {
    if (loadState == null) return

    when (loadState) {
        is LoadState.Started -> onLoading?.invoke()
        is LoadState.Success -> onSuccess?.invoke(loadState.result.toWynimeImageLoadSuccess())
        is LoadState.Error -> onError?.invoke(loadState.result.throwable)
        is LoadState.Canceled -> Unit
    }
}

@Composable
private fun rememberStateImage(painter: Painter?, role: String): StateImage? =
    remember(painter, role) {
        painter?.let {
            PainterStateImage(it.asEquitable(role to it))
        }
    }

@Composable
internal fun rememberWynimeAsyncImagePainter(
    model: String?,
    contentScale: ContentScale,
    requestSize: IntSize?,
    filterQuality: FilterQuality = defaultFilterQuality,
    state: AsyncImageState? = null,
): Painter {
    val rememberedState = rememberAsyncImageState()
    val finalState = state ?: rememberedState
    val request = ComposableImageRequest(model) {
        configureWynimeImageRequest(
            contentScale = contentScale,
            alignment = Alignment.Center,
            requestSize = requestSize,
        )
    }
    return rememberAsyncImagePainter(
        request = request,
        sketch = LocalSketch.current,
        state = finalState,
        contentScale = contentScale,
        filterQuality = filterQuality,
    )
}

internal fun ImageRequest.Builder.configureWynimeImageRequest(
    contentScale: ContentScale,
    alignment: Alignment,
    requestSize: IntSize? = null,
    sizeToDisplay: Boolean = false,
) {
    if (requestSize != null && requestSize.width > 0 && requestSize.height > 0) {
        size(requestSize.width * 2, requestSize.height * 2)
        if (sizeToDisplay) addTransformations(DisplaySizeTransformation(requestSize))
    }
    scale(wynimeScaleDecider(contentScale, alignment))
    when (contentScale) {
        ContentScale.Crop -> precision(

            if (alignment in listOf(
                    Alignment.TopStart, Alignment.TopCenter, Alignment.TopEnd,
                    Alignment.CenterStart, Alignment.Center, Alignment.CenterEnd,
                    Alignment.BottomStart, Alignment.BottomCenter, Alignment.BottomEnd,
                )) Precision.SAME_ASPECT_RATIO else Precision.LESS_PIXELS,
        )
        ContentScale.FillBounds -> precision(Precision.EXACTLY)
    }
}

private data class DisplaySizeTransformation(val size: IntSize) : Transformation {
    override val key: String = "WynimeDisplaySize(${size.width},${size.height})"

    override fun transform(requestContext: RequestContext, input: Image): TransformResult? {
        // Sketch samples in powers of two. Keep that headroom for decoding and trim surplus pixels before caching.
        val scale = maxOf(size.width.toDouble() / input.width, size.height.toDouble() / input.height)
        if (scale >= 1.0) return null
        val source = input.asBitmapOrNull()?.asComposeImageBitmap() ?: return null
        val outputSize = IntSize((input.width * scale).roundToInt(), (input.height * scale).roundToInt())
        val output = ImageBitmap(outputSize.width, outputSize.height, colorSpace = source.colorSpace)
        Canvas(output).drawImageRect(
            source,
            dstSize = outputSize,
            paint = Paint().apply { filterQuality = FilterQuality.Low },
        )
        return TransformResult(output.asSketchImage(), transformed = key)
    }
}

private fun wynimeScaleDecider(contentScale: ContentScale, alignment: Alignment): ScaleDecider {
    if (
        contentScale == ContentScale.FillBounds ||
        contentScale == ContentScale.FillWidth ||
        contentScale == ContentScale.FillHeight
    ) {
        return ScaleDecider(Scale.FILL)
    }

    val (horizontalScale, verticalScale) = when (alignment) {
        Alignment.TopStart -> Scale.START_CROP to Scale.START_CROP
        Alignment.TopCenter -> Scale.CENTER_CROP to Scale.START_CROP
        Alignment.TopEnd -> Scale.END_CROP to Scale.START_CROP
        Alignment.CenterStart -> Scale.START_CROP to Scale.CENTER_CROP
        Alignment.Center -> Scale.CENTER_CROP to Scale.CENTER_CROP
        Alignment.CenterEnd -> Scale.END_CROP to Scale.CENTER_CROP
        Alignment.BottomStart -> Scale.START_CROP to Scale.END_CROP
        Alignment.BottomCenter -> Scale.CENTER_CROP to Scale.END_CROP
        Alignment.BottomEnd -> Scale.END_CROP to Scale.END_CROP
        else -> Scale.CENTER_CROP to Scale.CENTER_CROP
    }
    return WynimeAlignmentScaleDecider(horizontalScale, verticalScale)
}

private data class WynimeAlignmentScaleDecider(
    val horizontalScale: Scale,
    val verticalScale: Scale,
) : ScaleDecider {
    override val key: String = "WynimeAlignment($horizontalScale,$verticalScale)"

    override fun get(imageSize: Size, targetSize: Size): Scale {
        if (
            imageSize.width <= 0 || imageSize.height <= 0 ||
            targetSize.width <= 0 || targetSize.height <= 0
        ) {
            return Scale.CENTER_CROP
        }

        val imageAspectProduct = imageSize.width.toLong() * targetSize.height
        val targetAspectProduct = targetSize.width.toLong() * imageSize.height
        return when {
            imageAspectProduct > targetAspectProduct -> horizontalScale
            imageAspectProduct < targetAspectProduct -> verticalScale
            else -> Scale.CENTER_CROP
        }
    }
}

/**
 * Image memory cache budget as a fraction of the process heap limit, clamped so
 * low-RAM phones stay lean and desktops can actually use their RAM.
 * Android: heap/8 within 32..128 MiB. Desktop: heap/8 within 64..256 MiB.
 */
internal fun imageMemoryCacheSizeBytes(maxMemoryBytes: Long, isDesktop: Boolean): Long {
    val min = (if (isDesktop) 64L else 32L) * MEBIBYTE
    val max = (if (isDesktop) 256L else 128L) * MEBIBYTE
    if (maxMemoryBytes <= 0L) return min
    return (maxMemoryBytes / 8L).coerceIn(min, max)
}

internal expect fun platformImageMemoryCacheSizeBytes(): Long

internal fun IntSize.toWynimeImageRequestSize(): IntSize = IntSize(
    width = width.roundUpImageRequestDimension(),
    height = height.roundUpImageRequestDimension(),
)

private fun Int.roundUpImageRequestDimension(): Int {
    if (this <= 0) return this
    val step = when {
        this <= 64 -> 8
        this <= 256 -> 16
        else -> 64
    }
    return ((this + step - 1) / step) * step
}

internal fun createDefaultSketch(
    context: PlatformContext,
    client: ScopedHttpClient,
    cacheDirectory: Path? = null,
): Sketch = Sketch.Builder(context).apply {
    componentLoaderEnabled(false)

    memoryCache(LruMemoryCache(platformImageMemoryCacheSizeBytes()))
    downloadCacheOptions(
        DiskCache.Options(
            directory = cacheDirectory?.resolve("download"),
            maxSize = IMAGE_DOWNLOAD_CACHE_SIZE,
        ),
    )
    resultCacheOptions(
        DiskCache.Options(
            directory = cacheDirectory?.resolve("result"),
        ),
    )
    globalImageOptions(
        ImageOptions {
            downloadCachePolicy(CachePolicy.ENABLED)
            memoryCachePolicy(CachePolicy.ENABLED)

            resultCachePolicy(CachePolicy.DISABLED)
            crossfade(false)
        },
    )
    addComponents {
        add(ScopedHttpClientHttpUriFetcherFactory(ScopedHttpClientHttpStack(client)))
        supportSvg()
    }
}.build()

private data object DisabledMemoryCache : MemoryCache {
    private val mutex = Mutex()

    override val maxSize: Long = 0L
    override val size: Long = 0L

    override fun put(key: String, value: MemoryCache.Value): Int = -3

    override fun remove(key: String): MemoryCache.Value? = null

    override fun get(key: String): MemoryCache.Value? = null

    override fun exist(key: String): Boolean = false

    override fun trim(targetSize: Long) = Unit

    override fun keys(): Set<String> = emptySet()

    override fun entries(): Set<Map.Entry<String, MemoryCache.Value>> = emptySet()

    override fun clear() = Unit

    override suspend fun <R> withLock(
        key: String,
        action: suspend MemoryCache.() -> R,
    ): R = mutex.withLock { action(this) }
}

@PublishedApi
@Composable
internal fun rememberWynimePreviewSketch(previewPainter: Painter): Sketch {
    val context = LocalPlatformContext.current
    val sketch = remember(context, previewPainter) {
        val previewStateImage = PainterStateImage(
            previewPainter.asEquitable("ani-preview-image"),
        )
        Sketch.Builder(context)
            .componentLoaderEnabled(false)
            .memoryCache(DisabledMemoryCache)
            .globalImageOptions(
                ImageOptions {
                    placeholder(previewStateImage)
                    error(previewStateImage)
                    fallback(previewStateImage)
                    downloadCachePolicy(CachePolicy.DISABLED)
                    memoryCachePolicy(CachePolicy.DISABLED)
                    resultCachePolicy(CachePolicy.DISABLED)
                    crossfade(false)
                },
            )
            .build()
    }
    DisposableEffect(sketch) {
        onDispose(sketch::shutdown)
    }
    return sketch
}
