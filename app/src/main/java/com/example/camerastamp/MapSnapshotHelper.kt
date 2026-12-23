package com.example.camerastamp

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.snapshotter.MapSnapshotter
import org.maplibre.android.maps.Style

object MapSnapshotHelper {

    fun createSnapshot(
        context: Context,
        latitude: Double,
        longitude: Double,
        sizePx: Int = 512,
        onResult: (Bitmap?) -> Unit
    ) {
        val options = MapSnapshotter.Options(sizePx, sizePx)
            .withStyleBuilder(
                Style.Builder().fromUri(
                    "https://tiles.openfreemap.org/styles/liberty"
                )
            )
            .withCameraPosition(
                CameraPosition.Builder()
                    .target(LatLng(latitude, longitude))
                    .zoom(15.0)
                    .build()
            )

        val snapshotter = MapSnapshotter(context, options)

        snapshotter.start(
            { snapshot ->
                val source = snapshot.bitmap

                val result = Bitmap.createBitmap(
                    sizePx,
                    sizePx,
                    Bitmap.Config.ARGB_8888
                )

                val canvas = Canvas(result)

                val path = Path().apply {
                    addRoundRect(
                        0f,
                        0f,
                        sizePx.toFloat(),
                        sizePx.toFloat(),
                        sizePx * 0.08f,
                        sizePx * 0.08f,
                        Path.Direction.CW
                    )
                }

                canvas.save()
                canvas.clipPath(path)

                canvas.drawBitmap(source, 0f, 0f, null)

                canvas.restore()

                val markerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.RED
                }

                val center = sizePx / 2f

                canvas.drawCircle(
                    center,
                    center,
                    sizePx * 0.035f,
                    markerPaint
                )

                val markerBorder = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.WHITE
                    style = Paint.Style.STROKE
                    strokeWidth = sizePx * 0.012f
                }

                canvas.drawCircle(
                    center,
                    center,
                    sizePx * 0.035f,
                    markerBorder
                )

                onResult(result)
            },
            {
                onResult(null)
            }
        )
    }
}
