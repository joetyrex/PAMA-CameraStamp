package com.example.camerastamp

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sinh
import kotlin.math.tan

object MapSnapshotHelper {

    private const val ZOOM = 15
    private const val TILE_SIZE = 256
    private const val CACHE_DAYS = 7L

    private val mainHandler = Handler(Looper.getMainLooper())

    fun createSnapshot(
        context: Context,
        latitude: Double,
        longitude: Double,
        sizePx: Int = 512,
        onResult: (Bitmap?) -> Unit
    ) {
        Thread {
            val result = try {
                buildMap(
                    context.applicationContext,
                    latitude,
                    longitude,
                    sizePx
                )
            } catch (e: Exception) {
                null
            }

            mainHandler.post {
                onResult(result)
            }
        }.start()
    }

    private fun buildMap(
        context: Context,
        latitude: Double,
        longitude: Double,
        sizePx: Int
    ): Bitmap? {

        if (!latitude.isFinite() || !longitude.isFinite()) return null
        if (latitude !in -90.0..90.0 || longitude !in -180.0..180.0) return null
        if (sizePx !in 64..1024) return null

        val safeLat = latitude.coerceIn(-85.05112878, 85.05112878)
        val zoomScale = 2.0.pow(ZOOM)

        val latRad = Math.toRadians(safeLat)

        val worldX =
            (longitude + 180.0) / 360.0 * zoomScale * TILE_SIZE

        val worldY =
            (1.0 - ln(tan(latRad) + 1.0 / cos(latRad)) / PI) /
                2.0 * zoomScale * TILE_SIZE

        val result = Bitmap.createBitmap(
            sizePx,
            sizePx,
            Bitmap.Config.ARGB_8888
        )

        val canvas = Canvas(result)
        canvas.drawColor(Color.rgb(235, 235, 235))

        val leftWorld = worldX - sizePx / 2.0
        val topWorld = worldY - sizePx / 2.0

        val startTileX = floor(leftWorld / TILE_SIZE).toInt()
        val startTileY = floor(topWorld / TILE_SIZE).toInt()

        val endTileX =
            floor((leftWorld + sizePx - 1) / TILE_SIZE).toInt()

        val endTileY =
            floor((topWorld + sizePx - 1) / TILE_SIZE).toInt()

        val paint = Paint(
            Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG
        )

        val maxTile = 1 shl ZOOM
        var loadedTiles = 0

        for (tileX in startTileX..endTileX) {
            for (tileY in startTileY..endTileY) {

                if (tileY !in 0 until maxTile) continue

                val wrappedX = ((tileX % maxTile) + maxTile) % maxTile

                val tile = loadTile(
                    context,
                    ZOOM,
                    wrappedX,
                    tileY
                ) ?: continue

                val drawX =
                    (tileX * TILE_SIZE - leftWorld).toFloat()

                val drawY =
                    (tileY * TILE_SIZE - topWorld).toFloat()

                canvas.drawBitmap(
                    tile,
                    null,
                    RectF(
                        drawX,
                        drawY,
                        drawX + TILE_SIZE,
                        drawY + TILE_SIZE
                    ),
                    paint
                )

                loadedTiles++
                tile.recycle()
            }
        }

        if (loadedTiles == 0) {
            result.recycle()
            return null
        }

        // Marker GPS di tengah peta
        val center = sizePx / 2f

        val markerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.RED
            style = Paint.Style.FILL
        }

        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = sizePx * 0.012f
        }

        val markerRadius = sizePx * 0.035f

        canvas.drawCircle(
            center,
            center,
            markerRadius,
            markerPaint
        )

        canvas.drawCircle(
            center,
            center,
            markerRadius,
            borderPaint
        )

        // Atribusi OpenStreetMap
        val attributionPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            textSize = sizePx * 0.028f
            setShadowLayer(2f, 0f, 0f, Color.WHITE)
        }

        canvas.drawText(
            "© OpenStreetMap contributors",
            sizePx * 0.025f,
            sizePx * 0.965f,
            attributionPaint
        )

        // Potong sudut agar melengkung
        val rounded = Bitmap.createBitmap(
            sizePx,
            sizePx,
            Bitmap.Config.ARGB_8888
        )

        val roundedCanvas = Canvas(rounded)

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

        roundedCanvas.save()
        roundedCanvas.clipPath(path)
        roundedCanvas.drawBitmap(result, 0f, 0f, null)
        roundedCanvas.restore()

        result.recycle()

        return rounded
    }

    private fun loadTile(
        context: Context,
        zoom: Int,
        x: Int,
        y: Int
    ): Bitmap? {

        val cacheDirectory = File(
            context.cacheDir,
            "osm_tiles"
        )

        if (!cacheDirectory.exists()) {
            cacheDirectory.mkdirs()
        }

        val cacheFile = File(
            cacheDirectory,
            "${zoom}_${x}_${y}.png"
        )

        val maxAge =
            CACHE_DAYS * 24L * 60L * 60L * 1000L

        if (
            cacheFile.exists() &&
            System.currentTimeMillis() - cacheFile.lastModified() < maxAge
        ) {
            val cached = BitmapFactory.decodeFile(
                cacheFile.absolutePath
            )
            if (cached != null) return cached
        }

        var connection: HttpURLConnection? = null

        return try {
            val url = URL(
                "https://basemaps.cartocdn.com/rastertiles/voyager/$zoom/$x/$y.png"
            )

            connection = url.openConnection() as HttpURLConnection

            connection.requestMethod = "GET"
            connection.connectTimeout = 8000
            connection.readTimeout = 8000

            connection.setRequestProperty(
                "User-Agent",
                "PAMA-CameraStamp/1.0 (com.pama.camerastamp)"
            )

            connection.setRequestProperty(
                "Accept",
                "image/png"
            )

            if (connection.responseCode != 200) {
                return if (cacheFile.exists()) {
                    BitmapFactory.decodeFile(cacheFile.absolutePath)
                } else {
                    null
                }
            }

            val bytes = connection.inputStream.use {
                it.readBytes()
            }

            val bitmap = BitmapFactory.decodeByteArray(
                bytes,
                0,
                bytes.size
            ) ?: return null

            try {
                cacheFile.writeBytes(bytes)
            } catch (e: Exception) {
                // Cache gagal tidak menghalangi penggunaan peta
            }

            bitmap

        } catch (e: Exception) {
            if (cacheFile.exists()) {
                BitmapFactory.decodeFile(cacheFile.absolutePath)
            } else {
                null
            }
        } finally {
            connection?.disconnect()
        }
    }
}
