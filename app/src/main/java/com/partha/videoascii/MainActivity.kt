package com.partha.videoascii

import android.app.Activity
import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.MediaCodecList
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.view.Gravity
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Presentation
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import java.io.File
import java.io.FileInputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.roundToInt

@UnstableApi
class MainActivity : Activity() {

    companion object {
        private const val PICK_VIDEO = 4101
        private const val BACKGROUND = 0xFF090B0F.toInt()
        private const val CARD = 0xFF151A21.toInt()
        private const val ACCENT = 0xFFC7FF62.toInt()
        private const val MUTED = 0xFF9AA4B2.toInt()
        private const val WHITE = 0xFFF4F7F1.toInt()
    }

    private val handler = Handler(Looper.getMainLooper())
    private val ioExecutor = Executors.newSingleThreadExecutor()

    private var selectedVideo: Uri? = null
    private var lastOutput: Uri? = null
    private var transformer: Transformer? = null
    private var exporting = false
    private var inputWidth = 1920
    private var inputHeight = 1080

    private lateinit var videoLabel: TextView
    private lateinit var videoMetaLabel: TextView
    private lateinit var resolutionSpinner: Spinner
    private lateinit var renderModeSpinner: Spinner
    private lateinit var columnLabel: TextView
    private lateinit var columnSeek: SeekBar
    private lateinit var colorSwitch: Switch
    private lateinit var temporalSwitch: Switch
    private lateinit var exportButton: Button
    private lateinit var progressBar: ProgressBar
    private lateinit var statusLabel: TextView
    private lateinit var shareButton: Button
    private lateinit var openButton: Button

    private var progressTask: Runnable? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = BACKGROUND
        window.navigationBarColor = BACKGROUND
        window.decorView.systemUiVisibility = 0

        val scroll = ScrollView(this).apply {
            setBackgroundColor(BACKGROUND)
            clipToPadding = false
            isFillViewport = true
        }
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(22), dp(22), dp(32))
            fitsSystemWindows = true
        }
        scroll.addView(page)
        setContentView(scroll)

        addText(page, "FRAME BY FRAME  /  ON-DEVICE RENDERER", 11, ACCENT, true, 0, 8)
        val title = addText(page, "VIDEOASCII", 34, WHITE, true, 0, 2)
        title.typeface = Typeface.create("sans-serif-black", Typeface.NORMAL)
        addText(
            page,
            "Turn any video into moving character art. Your video stays on this device.",
            14,
            MUTED,
            false,
            0,
            22
        )

        val sourceCard = card(page)
        addText(sourceCard, "01  SOURCE VIDEO", 12, ACCENT, true, 0, 12)
        val chooseButton = makeButton("Choose video", true)
        sourceCard.addView(chooseButton, matchWrap())
        chooseButton.setOnClickListener { chooseVideo() }

        videoLabel = addText(sourceCard, "No video selected", 15, WHITE, true, 14, 3)
        videoMetaLabel = addText(
            sourceCard,
            "MP4, MOV and other Android-supported video formats",
            12,
            MUTED,
            false,
            0,
            0
        )

        val renderCard = card(page)
        addText(renderCard, "02  RENDER SETTINGS", 12, ACCENT, true, 0, 12)
        addText(renderCard, "Output resolution", 14, WHITE, true, 0, 6)
        resolutionSpinner = Spinner(this)
        val resolutions = listOf(
            "Source resolution",
            "1080p Full HD",
            "1440p QHD",
            "4K UHD",
            "Maximum supported (up to 4K)"
        )
        val adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, resolutions)
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        resolutionSpinner.adapter = adapter
        resolutionSpinner.setSelection(3)
        renderCard.addView(resolutionSpinner, matchWrap())
        addText(
            renderCard,
            "4K is the default target. The phone's hardware encoder may impose a lower limit.",
            11,
            MUTED,
            false,
            5,
            14
        )

        addText(renderCard, "Rendering algorithm", 14, WHITE, true, 0, 6)
        renderModeSpinner = Spinner(this)
        val renderModes = listOf(
            "Shape-aware glyph matching",
            "Contour emphasis",
            "Classic density ramp",
            "Braille microdots (2×4 per character)"
        )
        val renderModeAdapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_item,
            renderModes
        )
        renderModeAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        renderModeSpinner.adapter = renderModeAdapter
        renderModeSpinner.setSelection(0)
        renderModeSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(
                parent: AdapterView<*>?,
                view: android.view.View?,
                position: Int,
                id: Long
            ) {
                // The spinner is created before the later settings controls.
                // Guard its initial callback, then update again after switch creation.
                if (::temporalSwitch.isInitialized) {
                    temporalSwitch.isEnabled = position < 2
                    temporalSwitch.alpha = if (position >= 2) 0.55f else 1f
                }
            }

            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
        renderCard.addView(renderModeSpinner, matchWrap())
        addText(
            renderCard,
            "Shape-aware compares six spatial regions with measured glyph shapes. Contour strengthens boundaries. Classic is the simple brightness ramp. Braille uses eight independent microdots per cell.",
            11,
            MUTED,
            false,
            5,
            16
        )

        val densityHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        columnLabel = TextView(this).apply {
            text = "Character columns: 480"
            textSize = 14f
            setTextColor(WHITE)
            typeface = Typeface.DEFAULT_BOLD
        }
        densityHeader.addView(columnLabel, linearWeight())
        val detailLabel = TextView(this).apply {
            text = "MORE DETAIL →"
            textSize = 10f
            setTextColor(MUTED)
            typeface = Typeface.DEFAULT_BOLD
        }
        densityHeader.addView(detailLabel, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        renderCard.addView(densityHeader, matchWrap())

        columnSeek = SeekBar(this).apply {
            max = 820
            progress = 100 // Initial value; set to source-aware density after video selection
            progressTintList = android.content.res.ColorStateList.valueOf(ACCENT)
            thumbTintList = android.content.res.ColorStateList.valueOf(ACCENT)
        }
        renderCard.addView(columnSeek, matchWrap())
        addText(
            renderCard,
            "Density is matched to the source pixels. More columns are not automatically more detail.",
            11,
            MUTED,
            false,
            0,
            14
        )
        columnSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                columnLabel.text = "Character columns: " + (progress + 80)
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })

        colorSwitch = Switch(this).apply {
            text = "Use original video colours"
            textSize = 14f
            setTextColor(WHITE)
            isChecked = false
            thumbTintList = android.content.res.ColorStateList.valueOf(ACCENT)
        }
        renderCard.addView(colorSwitch, matchWrap())

        temporalSwitch = Switch(this).apply {
            text = "Stabilize glyphs between frames"
            textSize = 14f
            setTextColor(WHITE)
            isChecked = true
            thumbTintList = android.content.res.ColorStateList.valueOf(ACCENT)
        }
        val temporalParams = matchWrap().apply { topMargin = dp(8) }
        temporalSwitch.isEnabled = renderModeSpinner.selectedItemPosition < 2
        temporalSwitch.alpha = if (temporalSwitch.isEnabled) 1f else 0.55f
        renderCard.addView(temporalSwitch, temporalParams)
        addText(
            renderCard,
            "Uses a small amount of previous-frame cell data to reduce shimmer. Large changes and scene cuts bypass smoothing.",
            11,
            MUTED,
            false,
            4,
            0
        )

        val exportCard = card(page)
        addText(exportCard, "03  EXPORT", 12, ACCENT, true, 0, 8)
        addText(
            exportCard,
            "GPU character rendering  ·  Hardware video encoding  ·  Original audio retained",
            12,
            MUTED,
            false,
            0,
            12
        )

        exportButton = makeButton("Render ASCII video", true)
        exportCard.addView(exportButton, matchWrap())
        exportButton.setOnClickListener { startExport() }

        progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
            progressTintList = android.content.res.ColorStateList.valueOf(ACCENT)
            progressBackgroundTintList = android.content.res.ColorStateList.valueOf(0xFF29313B.toInt())
        }
        val progressParams = matchWrap().apply { topMargin = dp(14) }
        exportCard.addView(progressBar, progressParams)
        statusLabel = addText(exportCard, "Ready. Choose a video to begin.", 12, MUTED, false, 8, 0)

        val outputCard = card(page)
        addText(outputCard, "04  YOUR ARTWORK", 12, ACCENT, true, 0, 8)
        addText(outputCard, "Finished videos are saved to Movies/VideoASCII.", 12, MUTED, false, 0, 12)
        shareButton = makeButton("Share rendered video", false).apply {
            isEnabled = false
            alpha = 0.45f
        }
        openButton = makeButton("Open rendered video", false).apply {
            isEnabled = false
            alpha = 0.45f
        }
        outputCard.addView(shareButton, matchWrap())
        val openParams = matchWrap().apply { topMargin = dp(8) }
        outputCard.addView(openButton, openParams)
        shareButton.setOnClickListener { shareOutput() }
        openButton.setOnClickListener { openOutput() }

        addText(
            page,
            "No cloud upload. No AI service. Rendering and export happen locally.",
            11,
            MUTED,
            false,
            0,
            8
        )
    }

    private fun chooseVideo() {
        if (exporting) return
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "video/*"
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        }
        startActivityForResult(intent, PICK_VIDEO)
    }

    @Deprecated("Using the platform document picker for broad Android compatibility")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != PICK_VIDEO || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        selectedVideo = uri
        try {
            val flags = data.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION
            contentResolver.takePersistableUriPermission(uri, flags)
        } catch (_: SecurityException) {
            // Some providers return a temporary grant; the current session can still read it.
        }
        readVideoInfo(uri)
    }

    private fun readVideoInfo(uri: Uri) {
        try {
            val retriever = MediaMetadataRetriever()
            try {
                var width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 1920
                var height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 1080
                // Metadata dimensions are encoded dimensions. Apply the video rotation
                // before deciding portrait/landscape geometry for the UI and render target.
                val rotation = ((retriever
                    .extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
                    ?.toIntOrNull() ?: 0) % 360 + 360) % 360
                if (rotation == 90 || rotation == 270) {
                    val swap = width
                    width = height
                    height = swap
                }
                inputWidth = width.coerceAtLeast(2)
                inputHeight = height.coerceAtLeast(2)
                val durationMs = retriever
                    .extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                    ?.toLongOrNull() ?: 0L

                val orientation = when {
                    inputHeight > inputWidth -> "PORTRAIT"
                    inputWidth > inputHeight -> "LANDSCAPE"
                    else -> "SQUARE"
                }

                // Keep about 4.5 source pixels per glyph cell as a starting point.
                // This works consistently for portrait and landscape because columns
                // follow the display width and rows are derived from the display aspect.
                val maxColumns = minOf(900, maxOf(80, inputWidth / 2))
                val suggestedColumns = (inputWidth * 0.18f).roundToInt().coerceIn(80, maxColumns)
                columnSeek.max = maxColumns - 80
                columnSeek.progress = suggestedColumns - 80
                columnLabel.text = "Character columns: " + suggestedColumns + " (recommended)"

                videoLabel.text = displayName(uri)
                videoMetaLabel.text = orientation + "  ·  " + inputWidth + " × " +
                    inputHeight + "  ·  " + formatDuration(durationMs)
            } finally {
                retriever.release()
            }
        } catch (_: Exception) {
            videoLabel.text = displayName(uri)
            videoMetaLabel.text = "Video selected. Metadata will be read during export."
        }
        statusLabel.text = "Source ready. 4K is selected by default."
    }

    private fun startExport() {
        val source = selectedVideo
        if (source == null) {
            statusLabel.text = "Choose a video first."
            return
        }
        if (exporting) return

        val longEdge = resolveLongEdge(resolutionSpinner.selectedItemPosition)
        val aspect = inputWidth.toFloat() / inputHeight.toFloat()
        val outputWidth: Int
        val outputHeight: Int
        if (aspect >= 1f) {
            outputWidth = longEdge
            outputHeight = evenDimension(longEdge / aspect)
        } else {
            outputHeight = longEdge
            outputWidth = evenDimension(longEdge * aspect)
        }

        val maxColumns = minOf(900, maxOf(80, inputWidth / 2))
        val columns = (columnSeek.progress + 80).coerceIn(80, maxColumns)
        val bitrate = when {
            longEdge >= 3800 -> 48_000_000
            longEdge >= 2500 -> 28_000_000
            longEdge >= 1900 -> 16_000_000
            else -> 9_000_000
        }

        val outputDirectory = getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: filesDir
        val temporaryOutput = File(outputDirectory, "videoascii_" + System.currentTimeMillis() + ".mp4")

        setExporting(true)
        progressBar.progress = 0
        statusLabel.text = "Building glyph codebook and analysing contrast for " + columns + " columns…"
        val toneRange = estimateToneRange(source)

        try {
            val videoEffects = listOf(
                Presentation.createForWidthAndHeight(
                    outputWidth,
                    outputHeight,
                    Presentation.LAYOUT_SCALE_TO_FIT
                ),
                AsciiArtEffect(
                    columns,
                    colorSwitch.isChecked,
                    toneRange.first,
                    toneRange.second,
                    inputWidth.toFloat() / inputHeight.toFloat(),
                    renderModeSpinner.selectedItemPosition,
                    temporalSwitch.isChecked
                )
            )
            val editedItem = EditedMediaItem.Builder(MediaItem.fromUri(source))
                .setEffects(Effects(emptyList(), videoEffects))
                .build()

            val encoderFactory = DefaultEncoderFactory.Builder(this)
                .setRequestedVideoEncoderSettings(
                    androidx.media3.transformer.VideoEncoderSettings.Builder()
                        .setBitrate(bitrate)
                        .build()
                )
                .build()

            val listener = object : Transformer.Listener {
                override fun onCompleted(
                    composition: androidx.media3.transformer.Composition,
                    exportResult: ExportResult
                ) {
                    handler.removeCallbacks(progressTask ?: Runnable {})
                    statusLabel.text = "Render complete. Saving to your Movies folder…"
                    progressBar.progress = 100
                    saveToGallery(temporaryOutput)
                }

                override fun onError(
                    composition: androidx.media3.transformer.Composition,
                    exportResult: ExportResult,
                    exportException: ExportException
                ) {
                    finishWithError("Export failed: " + (exportException.message ?: "unsupported video or encoder configuration"))
                    temporaryOutput.delete()
                }

                override fun onFallbackApplied(
                    composition: androidx.media3.transformer.Composition,
                    originalTransformationRequest: androidx.media3.transformer.TransformationRequest,
                    fallbackTransformationRequest: androidx.media3.transformer.TransformationRequest
                ) {
                    statusLabel.text = "The device adjusted an unsupported export setting. Continuing…"
                }
            }

            transformer = Transformer.Builder(this)
                .setVideoMimeType(MimeTypes.VIDEO_H264)
                .setEncoderFactory(encoderFactory)
                .addListener(listener)
                .build()
            transformer?.start(editedItem, temporaryOutput.absolutePath)
            beginProgressPolling()
        } catch (error: Exception) {
            temporaryOutput.delete()
            finishWithError("Could not start export: " + (error.message ?: error.javaClass.simpleName))
        }
    }


    private fun estimateToneRange(uri: Uri): Pair<Float, Float> {
        val retriever = MediaMetadataRetriever()
        val samples = ArrayList<Float>(100_000)
        try {
            retriever.setDataSource(this, uri)
            val durationMs = retriever
                .extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull() ?: 0L

            // Use the same fixed range for every frame to avoid contrast flicker.
            for (index in 0 until 10) {
                val timeMs = if (durationMs > 0L) {
                    durationMs * (index + 1) / 11
                } else {
                    index * 100L
                }
                val bitmap = retriever.getScaledFrameAtTime(
                    timeMs * 1000L,
                    MediaMetadataRetriever.OPTION_CLOSEST,
                    128,
                    128
                ) ?: continue

                try {
                    val pixels = IntArray(bitmap.width * bitmap.height)
                    bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
                    for (pixelIndex in pixels.indices step 3) {
                        val pixel = pixels[pixelIndex]
                        val luminance = (
                            0.2126f * Color.red(pixel) +
                            0.7152f * Color.green(pixel) +
                            0.0722f * Color.blue(pixel)
                        ) / 255f
                        samples.add(luminance)
                    }
                } finally {
                    bitmap.recycle()
                }
            }
        } catch (_: Exception) {
            return 0.22f to 0.94f
        } finally {
            retriever.release()
        }

        if (samples.size < 256) return 0.22f to 0.94f
        samples.sort()

        fun percentile(fraction: Float): Float {
            val index = (fraction * (samples.size - 1)).roundToInt()
                .coerceIn(0, samples.lastIndex)
            return samples[index]
        }

        var black = (percentile(0.02f) - 0.015f).coerceIn(0.02f, 0.82f)
        var white = (percentile(0.98f) + 0.015f).coerceIn(0.18f, 1.0f)
        if (white - black < 0.25f) {
            val centre = (white + black) * 0.5f
            black = (centre - 0.125f).coerceAtLeast(0f)
            white = (centre + 0.125f).coerceAtMost(1f)
        }
        return black to white
    }

    private fun resolveLongEdge(selection: Int): Int {
        return when (selection) {
            0 -> max(inputWidth, inputHeight)
            1 -> 1920
            2 -> 2560
            3 -> 3840
            else -> DeviceEncoderLimit.maxSafeLongEdge(inputWidth.toFloat() / inputHeight.toFloat())
        }.coerceIn(720, 3840)
    }

    private fun evenDimension(value: Float): Int {
        val rounded = value.roundToInt().coerceAtLeast(2)
        return if (rounded % 2 == 0) rounded else rounded - 1
    }

    private fun beginProgressPolling() {
        val task = object : Runnable {
            override fun run() {
                if (!exporting) return
                try {
                    val holder = ProgressHolder()
                    val state = transformer?.getProgress(holder)
                    if (state == Transformer.PROGRESS_STATE_AVAILABLE) {
                        progressBar.progress = holder.progress.coerceIn(0, 99)
                        statusLabel.text = "Rendering character frames… " + holder.progress + "%"
                    }
                } catch (_: Exception) {
                    // Progress can be temporarily unavailable while the encoder initialises.
                }
                handler.postDelayed(this, 500)
            }
        }
        progressTask = task
        handler.postDelayed(task, 400)
    }

    private fun saveToGallery(file: File) {
        ioExecutor.execute {
            var insertedUri: Uri? = null
            try {
                val displayName = "VideoASCII_" +
                    SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".mp4"
                val values = ContentValues().apply {
                    put(MediaStore.Video.Media.DISPLAY_NAME, displayName)
                    put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                    put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/VideoASCII")
                    put(MediaStore.Video.Media.IS_PENDING, 1)
                }
                val outputUri = contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                    ?: throw IllegalStateException("Android could not create the output video.")
                insertedUri = outputUri
                val destination = contentResolver.openOutputStream(outputUri, "w")
                    ?: throw IllegalStateException("Could not open the gallery output stream.")
                destination.use { output ->
                    FileInputStream(file).use { input -> input.copyTo(output) }
                }
                val ready = ContentValues().apply {
                    put(MediaStore.Video.Media.IS_PENDING, 0)
                }
                contentResolver.update(outputUri, ready, null, null)
                file.delete()
                runOnUiThread {
                    lastOutput = outputUri
                    finishExportSuccess(displayName)
                }
            } catch (error: Exception) {
                insertedUri?.let { contentResolver.delete(it, null, null) }
                runOnUiThread {
                    finishWithError("Video rendered, but saving failed: " + (error.message ?: "storage error"))
                }
            }
        }
    }

    private fun finishExportSuccess(displayName: String) {
        setExporting(false)
        progressBar.progress = 100
        statusLabel.text = "Saved: " + displayName
        shareButton.isEnabled = true
        shareButton.alpha = 1f
        openButton.isEnabled = true
        openButton.alpha = 1f
        transformer = null
    }

    private fun finishWithError(message: String) {
        setExporting(false)
        statusLabel.text = message
        transformer = null
    }

    private fun setExporting(value: Boolean) {
        exporting = value
        exportButton.isEnabled = !value
        exportButton.alpha = if (value) 0.55f else 1f
        exportButton.text = if (value) "Rendering…" else "Render ASCII video"
    }

    private fun shareOutput() {
        val uri = lastOutput ?: return
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "video/mp4"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(intent, "Share your VideoASCII artwork"))
    }

    private fun openOutput() {
        val uri = lastOutput ?: return
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "video/mp4")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try {
            startActivity(intent)
        } catch (_: Exception) {
            statusLabel.text = "No video player is installed. Use Share instead."
        }
    }

    private fun displayName(uri: Uri): String {
        val cursor = contentResolver.query(
            uri,
            arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),
            null,
            null,
            null
        )
        cursor?.use {
            if (it.moveToFirst()) {
                val index = it.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                if (index >= 0) return it.getString(index)
            }
        }
        return uri.lastPathSegment ?: "Selected video"
    }

    private fun formatDuration(durationMs: Long): String {
        val totalSeconds = durationMs / 1000
        return String.format(Locale.US, "%d:%02d", totalSeconds / 60, totalSeconds % 60)
    }

    private fun card(parent: LinearLayout): LinearLayout {
        val result = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
            background = rounded(CARD, 18)
        }
        val params = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            topMargin = dp(12)
            bottomMargin = dp(3)
        }
        parent.addView(result, params)
        return result
    }

    private fun addText(
        parent: LinearLayout,
        value: String,
        size: Int,
        color: Int,
        bold: Boolean,
        top: Int,
        bottom: Int
    ): TextView {
        val text = TextView(this).apply {
            this.text = value
            textSize = size.toFloat()
            setTextColor(color)
            if (bold) typeface = Typeface.DEFAULT_BOLD
            setPadding(0, dp(top), 0, dp(bottom))
            includeFontPadding = true
        }
        parent.addView(text, matchWrap())
        return text
    }

    private fun makeButton(label: String, primary: Boolean): Button {
        return Button(this).apply {
            text = label
            isAllCaps = false
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(if (primary) 0xFF10150B.toInt() else WHITE)
            background = rounded(if (primary) ACCENT else 0xFF252D37.toInt(), 13)
            minHeight = dp(52)
            stateListAnimator = null
        }
    }

    private fun rounded(color: Int, radius: Int): GradientDrawable {
        return GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radius).toFloat()
        }
    }

    private fun matchWrap(): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )

    private fun linearWeight(): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).roundToInt()

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        ioExecutor.shutdown()
        super.onDestroy()
    }

    private object DeviceEncoderLimit {
        fun maxSafeLongEdge(displayAspect: Float): Int {
            val candidates = listOf(3840, 2560, 1920, 1280)
            val safeAspect = displayAspect.takeIf { it.isFinite() && it > 0f } ?: (9f / 16f)
            // Media3 rotates portrait frames for broadly-supported landscape encoding
            // by default, then records the display rotation in the MP4 metadata.
            // Probe the encoder-oriented dimensions (long edge first), not a hard-coded
            // 16:9 rectangle. This also handles 4:3, 3:4, square and ultrawide sources.
            val shortToLongRatio = minOf(safeAspect, 1f / safeAspect)
            return try {
                val codecs = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
                    .filter { it.isEncoder && it.isHardwareAccelerated }
                for (longEdge in candidates) {
                    val shortEdge = (longEdge * shortToLongRatio).roundToInt().let {
                        if (it % 2 == 0) it else it - 1
                    }.coerceAtLeast(2)
                    val supported = codecs.any { codec ->
                        try {
                            val type = codec.supportedTypes.firstOrNull {
                                it.equals("video/avc", ignoreCase = true)
                            } ?: return@any false
                            codec.getCapabilitiesForType(type).videoCapabilities
                                .areSizeAndRateSupported(longEdge, shortEdge, 30.0)
                        } catch (_: Exception) {
                            false
                        }
                    }
                    if (supported) return longEdge
                }
                1280
            } catch (_: Exception) {
                1920
            }
        }
    }
}
