package com.example.camerastamp

import android.content.Context
import android.graphics.Bitmap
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
                onResult(snapshot.bitmap)
            },
            {
                onResult(null)
            }
        )
    }
}
