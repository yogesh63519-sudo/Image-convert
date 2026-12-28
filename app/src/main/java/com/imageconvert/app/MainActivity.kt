package com.imageconvert.app

import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.pdf.PdfRenderer
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.CRC32
import kotlin.math.max
import kotlin.math.roundToInt

class MainActivity : Activity() {

    private enum class OutFormat(val ext: String, val mime: String, val label: String) {
        JPG("jpg", "image/jpeg", "JPG"),
        PNG("png", "image/png", "PNG"),
        WEBP("webp", "image/webp", "WEBP"),
        PDF("pdf", "application/pdf", "PDF")
    }

    private data class SavedFile(
        val uri: Uri?,
        val name: String,
        val mime: String,
        val sizeBytes: Long,
        val pathText: String,
        val fallbackBytes: ByteArray? = null
    )

    private val prefs by lazy { getSharedPreferences("image_convert_prefs", Context.MODE_PRIVATE) }
    private lateinit var root: LinearLayout

    private var isDark = false
    private var selectedUris: List<Uri> = emptyList()
    private var previewBitmap: Bitmap? = null
    private var previewInfo = ""
    private var outFormat = OutFormat.JPG
    private var quality = 85
    private var targetText = ""
    private var targetUnit = "KB"
    private var isBusy = false
    private var statusText = ""
    private var statusIsError = false
    private var savedFiles: List<SavedFile> = emptyList()
    private var pendingCopy: SavedFile? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        isDark = prefs.getBoolean("dark_mode", false)
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            fitsSystemWindows = true
        }
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(28))
        }
        scroll.addView(root)
        setContentView(scroll)
        renderUi()
    }

    private fun bgColor() = if (isDark) Color.parseColor("#0F172A") else Color.parseColor("#F4F6F9")
    private fun cardColor() = if (isDark) Color.parseColor("#1E293B") else Color.WHITE
    private fun borderColor() = if (isDark) Color.parseColor("#334155") else Color.parseColor("#DDE3EA")
    private fun textColor() = if (isDark) Color.parseColor("#F8FAFC") else Color.parseColor("#0F172A")
    private fun mutedColor() = if (isDark) Color.parseColor("#94A3B8") else Color.parseColor("#64748B")
    private val accent = Color.parseColor("#DC2626")
    private val okGreen = Color.parseColor("#16A34A")

    @Suppress("DEPRECATION")
    private fun applyBars() {
        val bg = bgColor()
        window.statusBarColor = bg
        window.navigationBarColor = bg
        if (Build.VERSION.SDK_INT >= 23) {
            val d = window.decorView
            d.systemUiVisibility = if (isDark) {
                d.systemUiVisibility and View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR.inv()
            } else {
                d.systemUiVisibility or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
            }
        }
        (root.parent as? View)?.setBackgroundColor(bg)
    }

    private fun renderUi() {
        applyBars()
        root.removeAllViews()

        // Header
        val hdr = row().apply { setPadding(0, 0, 0, dp(12)) }
        val titleCol = col().apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleCol.addView(tv("Image Convert", 23f, textColor(), true))
        titleCol.addView(tv("Offline photo & PDF converter", 12f, mutedColor()))
        hdr.addView(titleCol)
        hdr.addView(chip(if (isDark) "Light" else "Dark", false) {
            isDark = !isDark
            prefs.edit().putBoolean("dark_mode", isDark).apply()
            renderUi()
        })
        root.addView(hdr)

        // Step 1: Pick files
        val c1 = card()
        c1.addView(tv("1. Photo ya PDF chuno", 15f, textColor(), true))
        c1.addView(space(8))
        c1.addView(bigBtn(if (selectedUris.isEmpty()) "Choose Photo / PDF" else "Change File(s)", accent, Color.WHITE) {
            if (!isBusy) pickFiles()
        })
        if (selectedUris.isNotEmpty()) {
            c1.addView(space(10))
            val prevRow = row()
            previewBitmap?.let { bmp ->
                prevRow.addView(ImageView(this).apply {
                    setImageBitmap(bmp)
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    layoutParams = LinearLayout.LayoutParams(dp(56), dp(56)).apply { marginEnd = dp(10) }
                })
            }
            prevRow.addView(tv(previewInfo, 13f, textColor()).apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            c1.addView(prevRow)
        }
        root.addView(c1)

        // Step 2: Format
        val c2 = card()
        c2.addView(tv("2. Kis format mein badalna hai?", 15f, textColor(), true))
        c2.addView(space(10))
        val fmtRow = row()
        OutFormat.values().forEachIndexed { idx, f ->
            fmtRow.addView(chip(f.label, outFormat == f) {
                outFormat = f
                renderUi()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (idx < OutFormat.values().lastIndex) marginEnd = dp(6)
                }
            })
        }
        c2.addView(fmtRow)
        root.addView(c2)

        // Step 3: Size & quality
        val c3 = card()
        c3.addView(tv("3. Size kam ya jyada (optional)", 15f, textColor(), true))
        c3.addView(space(6))
        c3.addView(tv("Jaise 20 KB JPG ke liye neeche 20 likho. Khali chhodo to quality use hogi.", 12f, mutedColor()))
        c3.addView(space(8))
        val sizeRow = row()
        val et = EditText(this).apply {
            hint = "e.g. 20"
            setText(targetText)
            setTextColor(textColor())
            setHintTextColor(mutedColor())
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            background = roundRect(bgColor(), 10, borderColor())
            setPadding(dp(12), dp(10), dp(12), dp(10))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(8) }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) { targetText = s?.toString() ?: "" }
                override fun afterTextChanged(s: Editable?) {}
            })
        }
        sizeRow.addView(et)
        sizeRow.addView(chip("KB", targetUnit == "KB") { targetUnit = "KB"; renderUi() }.apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(6) }
        })
        sizeRow.addView(chip("MB", targetUnit == "MB") { targetUnit = "MB"; renderUi() })
        c3.addView(sizeRow)

        c3.addView(space(12))
        val qLabel = tv("Quality: $quality%", 13f, textColor(), true)
        c3.addView(qLabel)
        c3.addView(SeekBar(this).apply {
            max = 90
            progress = (quality - 10).coerceIn(0, 90)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    quality = p + 10
                    qLabel.text = "Quality: $quality%"
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        })
        if (outFormat == OutFormat.PNG) {
            c3.addView(tv("Note: PNG size kam karne ke liye app photo resolution auto-adjust karta hai.", 11f, mutedColor()))
        }
        root.addView(c3)

        // Convert Button
        val btnLabel = if (isBusy) "Converting..." else "Convert & Save"
        root.addView(bigBtn(btnLabel, if (isBusy) mutedColor() else okGreen, Color.WHITE) {
            if (!isBusy) startConvert()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(12)
            }
        })

        if (statusText.isNotEmpty()) {
            root.addView(card().apply {
                addView(tv(statusText, 13f, if (statusIsError) accent else okGreen, true))
            })
        }

        // Saved Results
        if (savedFiles.isNotEmpty()) {
            val resCard = card()
            resCard.addView(tv("Saved Files (${savedFiles.size})", 15f, okGreen, true))
            savedFiles.forEach { sf ->
                resCard.addView(space(10))
                resCard.addView(tv("${sf.name}  •  ${fmtSize(sf.sizeBytes)}", 13f, textColor(), true))
                resCard.addView(tv(sf.pathText, 11f, mutedColor()))
                resCard.addView(space(6))
                val actRow = row()
                if (sf.uri != null) {
                    actRow.addView(chip("Open", false) { openFile(sf) }.apply {
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(6) }
                    })
                    actRow.addView(chip("Share", false) { shareFile(sf) }.apply {
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(6) }
                    })
                }
                actRow.addView(chip("Save Copy", true) { startSaveCopy(sf) }.apply {
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                })
                resCard.addView(actRow)
            }
            root.addView(resCard)
        }
    }

    private fun pickFiles() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("image/*", "application/pdf"))
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(intent, REQ_PICK)
        } catch (e: Exception) {
            toast("File picker nahi khul saka.")
        }
    }

    private fun startSaveCopy(sf: SavedFile) {
        pendingCopy = sf
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = sf.mime
            putExtra(Intent.EXTRA_TITLE, sf.name)
        }
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(intent, REQ_SAVE_COPY)
        } catch (e: Exception) {
            toast("Save dialog nahi khul saka.")
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK || data == null) return
        if (requestCode == REQ_PICK) {
            val list = mutableListOf<Uri>()
            val clip = data.clipData
            if (clip != null) {
                for (i in 0 until clip.itemCount) list.add(clip.getItemAt(i).uri)
            } else {
                data.data?.let { list.add(it) }
            }
            selectedUris = list
            savedFiles = emptyList()
            statusText = ""
            previewBitmap = null
            previewInfo = "Loading preview..."
            renderUi()
            loadPreview(list)
        } else if (requestCode == REQ_SAVE_COPY) {
            val dest = data.data ?: return
            val src = pendingCopy ?: return
            Thread {
                val ok = try {
                    contentResolver.openOutputStream(dest)?.use { out ->
                        when {
                            src.fallbackBytes != null -> out.write(src.fallbackBytes)
                            src.uri != null -> contentResolver.openInputStream(src.uri)?.use { it.copyTo(out) }
                        }
                    }
                    true
                } catch (e: Exception) { false }
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) toast(if (ok) "Copy saved!" else "Save failed.")
                }
            }.start()
        }
    }

    private fun loadPreview(uris: List<Uri>) {
        Thread {
            val first = uris.firstOrNull() ?: return@Thread
            val name = getDisplayName(first)
            val size = getUriSize(first)
            var thumb: Bitmap? = null
            var extra = ""
            if (isPdf(first)) {
                try {
                    contentResolver.openFileDescriptor(first, "r")?.use { pfd ->
                        PdfRenderer(pfd).use { r ->
                            extra = "${r.pageCount} page(s)"
                            if (r.pageCount > 0) r.openPage(0).use { p ->
                                val w = 240
                                val h = (240f * p.height / p.width.coerceAtLeast(1)).roundToInt().coerceIn(100, 340)
                                thumb = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also {
                                    Canvas(it).drawColor(Color.WHITE)
                                    p.render(it, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                                }
                            }
                        }
                    }
                } catch (e: Exception) { extra = "PDF" }
            } else {
                thumb = decodeBitmap(first, 320)
                val dims = thumb?.let { "${it.width}×${it.height} (preview)" } ?: ""
                extra = dims
            }
            val msg = if (uris.size == 1) {
                "$name\n${fmtSize(size)}  ${if (extra.isNotEmpty()) "• $extra" else ""}"
            } else {
                "${uris.size} files selected\nFirst: $name (${fmtSize(size)})"
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                previewBitmap = thumb
                previewInfo = msg
                renderUi()
            }
        }.start()
    }

    private fun startConvert() {
        if (selectedUris.isEmpty()) {
            toast("Pehle koi photo ya PDF chuno.")
            return
        }
        val num = targetText.trim().toDoubleOrNull()
        val rawTarget = if (num != null && num > 0.0) {
            (num * if (targetUnit == "MB") 1024.0 * 1024.0 else 1024.0).toLong()
        } else 0L
        if (rawTarget > 25L * 1024 * 1024) {
            statusText = "Target size max 25 MB rakh sakte ho."
            statusIsError = true
            renderUi()
            return
        }
        val uris = selectedUris
        val fmt = outFormat
        val q = quality
        isBusy = true
        statusText = ""
        savedFiles = emptyList()
        renderUi()

        Thread {
            val outList = mutableListOf<SavedFile>()
            var errMsg = ""
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            try {
                if (fmt == OutFormat.PDF) {
                    val pages = mutableListOf<Pair<ByteArray, Pair<Int, Int>>>()
                    var totalPages = 0
                    for (u in uris) {
                        totalPages += if (isPdf(u)) countPdfPages(u).coerceAtMost(20) else 1
                    }
                    val perPage = if (rawTarget > 0L) {
                        ((rawTarget - 800L - totalPages * 450L) / totalPages.coerceAtLeast(1)).coerceAtLeast(3072L)
                    } else 0L
                    for (u in uris) {
                        if (isPdf(u)) {
                            forEachPdfPage(u, 20) { bmp ->
                                pages.add(compressBitmap(bmp, OutFormat.JPG, q, perPage, false))
                            }
                        } else {
                            val bmp = decodeBitmap(u, 2000) ?: throw IllegalStateException("Photo read nahi ho saki.")
                            try {
                                pages.add(compressBitmap(bmp, OutFormat.JPG, q, perPage, false))
                            } finally { bmp.recycle() }
                        }
                    }
                    if (pages.isEmpty()) throw IllegalStateException("Koi photo ya PDF page nahi mila.")
                    var pdfBytes = if (rawTarget > 0L) padPdf(pages, rawTarget) else writePdf(pages, 0)
                    if (rawTarget > 0L && pages.size == 1 && pdfBytes.size > rawTarget && !isPdf(uris[0])) {
                        val overhead = pdfBytes.size - pages[0].first.size
                        val tight = (rawTarget - overhead - 80L).coerceAtLeast(2048L)
                        val bmp = decodeBitmap(uris[0], 2000)
                        if (bmp != null) try {
                            val p2 = compressBitmap(bmp, OutFormat.JPG, q, tight, false)
                            pdfBytes = padPdf(listOf(p2), rawTarget)
                        } finally { bmp.recycle() }
                    }
                    val sf = saveBytes("ImageConvert_$stamp.pdf", fmt.mime, pdfBytes)
                    if (sf != null) outList.add(sf)
                } else {
                    for (u in uris) {
                        val base = sanitize(getDisplayName(u).substringBeforeLast('.'))
                        if (isPdf(u)) {
                            var idx = 0
                            forEachPdfPage(u, 20) { bmp ->
                                idx++
                                val (bytes, _) = compressBitmap(bmp, fmt, q, rawTarget, true)
                                saveBytes("${base}_p${idx}_$stamp.${fmt.ext}", fmt.mime, bytes)?.let { outList.add(it) }
                            }
                        } else {
                            val bmp = decodeBitmap(u, 2200) ?: throw IllegalStateException("Photo read nahi ho saki.")
                            val bytes = try { compressBitmap(bmp, fmt, q, rawTarget, true).first } finally { bmp.recycle() }
                            saveBytes("${base}_$stamp.${fmt.ext}", fmt.mime, bytes)?.let { outList.add(it) }
                        }
                    }
                }
            } catch (e: SecurityException) {
                errMsg = "Password-protected PDF open nahi ho sakta."
            } catch (e: Exception) {
                errMsg = e.message ?: "Convert karne mein error aaya."
            }

            runOnUiThread {
                if (isFinishing || 
