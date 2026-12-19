package com.wynime.app.ui.subject

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.ContentScale
import com.wynime.app.ui.external.placeholder.placeholder
import com.wynime.app.ui.foundation.AsyncImage
import com.wynime.app.ui.foundation.layout.BasicCarouselItem
import com.wynime.app.ui.foundation.layout.CarouselItemDefaults

@Composable
fun SubjectCoverCard(
    name: String?,
    image: String?,
    isPlaceholder: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    shape: Shape = CarouselItemDefaults.shape,
    imageModifier: Modifier = Modifier,
    brushLayerModifier: Modifier = Modifier,
    sizeToDisplay: Boolean = false,
    cover: (@Composable () -> Unit)? = null,
) {
    BasicCarouselItem(
        label = { CarouselItemDefaults.Text(name ?: "", maxLines = 2) },
        modifier.placeholder(isPlaceholder, shape = shape),
        maskShape = shape,
        brushLayerModifier = brushLayerModifier,
    ) {
        if (!isPlaceholder) {
            val image = @Composable {
                if (cover != null) {
                    Box(imageModifier.aspectRatio(9f / 16).fillMaxWidth()) { cover() }
                } else AsyncImage(
                    image,
                    modifier = imageModifier.aspectRatio(9f / 16).fillMaxWidth(),
                    contentDescription = name,
                    contentScale = ContentScale.Crop,
                    sizeToDisplay = sizeToDisplay,
                )
            }

            Surface({ onClick() }, content = image)
        } else {
            Box(Modifier.aspectRatio(9f / 16).fillMaxWidth())
        }
    }
}
