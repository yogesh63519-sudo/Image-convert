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
                if (isFinishing || isDestroyed) return@runOnUiThread
                isBusy = false
                savedFiles = outList
                if (errMsg.isNotEmpty()) {
                    statusText = errMsg
                    statusIsError = true
                } else if (outList.isEmpty()) {
                    statusText = "File save nahi ho saki."
                    statusIsError = true
                } else {
                    val loc = if (Build.VERSION.SDK_INT >= 29) "Downloads/ImageConvert folder mein save ho gaya!" else "Ready — neeche Save Copy tap karke save karo."
                    statusText = "Done! $loc"
                    statusIsError = false
                }
                renderUi()
            }
        }.start()
    }

    private fun countPdfPages(uri: Uri): Int = try {
        contentResolver.openFileDescriptor(uri, "r")?.use { pfd -> PdfRenderer(pfd).use { it.pageCount } } ?: 0
    } catch (e: SecurityException) { throw e } catch (e: Exception) { 0 }

    private fun forEachPdfPage(uri: Uri, maxPages: Int, onPage: (Bitmap) -> Unit) {
        contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
            PdfRenderer(pfd).use { r ->
                val n = r.pageCount.coerceAtMost(maxPages)
                for (i in 0 until n) r.openPage(i).use { p ->
                    val scale = (1500f / p.width.coerceAtLeast(1)).coerceIn(0.6f, 2.2f)
                    val w = (p.width * scale).roundToInt().coerceIn(100, 2000)
                    val h = (p.height * scale).roundToInt().coerceIn(100, 2800)
                    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                    Canvas(bmp).drawColor(Color.WHITE)
                    p.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    try { onPage(bmp) } finally { bmp.recycle() }
                }
            }
        }
    }

    private fun compressBitmap(src: Bitmap, fmt: OutFormat, defaultQ: Int, targetBytes: Long, allowPad: Boolean): Pair<ByteArray, Pair<Int, Int>> {
        val work = if (fmt == OutFormat.JPG) flattenWhite(src) else src
        val ownsWork = work !== src
        try {
            if (targetBytes <= 0L) return Pair(encode(work, fmt, defaultQ), Pair(work.width, work.height))
            if (fmt == OutFormat.PNG) {
                var data = encode(work, fmt, 100)
                if (data.size.toLong() > targetBytes) {
                    var sc = 0.80f; var lastDims = Pair(0, 0)
                    while (sc >= 0.05f) {
                        val nw = (work.width * sc).roundToInt().coerceAtLeast(32)
                        val nh = (work.height * sc).roundToInt().coerceAtLeast(32)
                        if (nw == lastDims.first && nh == lastDims.second) break
                        val sb = Bitmap.createScaledBitmap(work, nw, nh, true)
                        data = encode(sb, fmt, 100)
                        if (sb !== work) sb.recycle()
                        lastDims = Pair(nw, nh)
                        if (data.size.toLong() <= targetBytes) return Pair(data, lastDims)
                        sc *= 0.80f
                    }
                    return Pair(data, lastDims)
                }
                return Pair(if (allowPad) padPng(data, targetBytes) else data, Pair(work.width, work.height))
            }
            val q95 = encode(work, fmt, 95)
            if (q95.size.toLong() <= targetBytes) {
                var best = encode(work, fmt, 100); var dims = Pair(work.width, work.height)
                if (best.size.toLong() > targetBytes) {
                    var lo = 95; var hi = 100; best = q95
                    while (lo <= hi) {
                        val mid = (lo + hi) / 2; val b = encode(work, fmt, mid)
                        if (b.size.toLong() <= targetBytes) { best = b; lo = mid + 1 } else hi = mid - 1
                    }
                    return Pair(best, dims)
                }
                if (fmt == OutFormat.WEBP && best.size.toLong() < targetBytes && Build.VERSION.SDK_INT >= 30) {
                    val ll = encodeWebpLossless(work)
                    if (ll.size.toLong() <= targetBytes && ll.size > best.size) best = ll
                }
                val factor = (2400f / max(work.width, work.height)).coerceAtMost(2.0f)
                if (best.size.toLong() < targetBytes && factor > 1.08f) {
                    val uw = (work.width * factor).roundToInt(); val uh = (work.height * factor).roundToInt()
                    val up = Bitmap.createScaledBitmap(work, uw, uh, true); val up100 = encode(up, fmt, 100)
                    if (up100.size.toLong() <= targetBytes && up100.size > best.size) { best = up100; dims = Pair(uw, uh) }
                    else if (up100.size.toLong() > targetBytes) {
                        var lo = 60; var hi = 99
                        while (lo <= hi) {
                            val mid = (lo + hi) / 2; val b = encode(up, fmt, mid)
                            if (b.size.toLong() <= targetBytes) { best = b; dims = Pair(uw, uh); lo = mid + 1 } else hi = mid - 1
                        }
                    }
                    if (up !== work) up.recycle()
                }
                if (allowPad && fmt == OutFormat.JPG && best.size.toLong() < targetBytes) best = padJpeg(best, targetBytes)
                return Pair(best, dims)
            }
            var lo = 5; var hi = 95; var best: ByteArray? = null
            while (lo <= hi) {
                val mid = (lo + hi) / 2; val b = encode(work, fmt, mid)
                if (b.size.toLong() <= targetBytes) { best = b; lo = mid + 1 } else hi = mid - 1
            }
            if (best != null) return Pair(best, Pair(work.width, work.height))
            var sc = 0.80f; var lastEnc = encode(work, fmt, 5); var lastDims = Pair(0, 0)
            while (sc >= 0.04f) {
                val nw = (work.width * sc).roundToInt().coerceAtLeast(32); val nh = (work.height * sc).roundToInt().coerceAtLeast(32)
                if (nw == lastDims.first && nh == lastDims.second) break
                val sb = Bitmap.createScaledBitmap(work, nw, nh, true); val minEnc = encode(sb, fmt, 10)
                if (minEnc.size.toLong() <= targetBytes) {
                    var sLo = 10; var sHi = 90; var sBest = minEnc
                    while (sLo <= sHi) {
                        val mid = (sLo + sHi) / 2; val b = encode(sb, fmt, mid)
                        if (b.size.toLong() <= targetBytes) { sBest = b; sLo = mid + 1 } else sHi = mid - 1
                    }
                    if (sb !== work) sb.recycle()
                    return Pair(sBest, Pair(nw, nh))
                }
                lastEnc = minEnc; lastDims = Pair(nw, nh)
                if (sb !== work) sb.recycle()
                sc *= 0.80f
            }
            return Pair(lastEnc, Pair(lastDims.first.coerceAtLeast(32), lastDims.second.coerceAtLeast(32)))
        } finally { if (ownsWork) work.recycle() }
    }

    @Suppress("DEPRECATION")
    private fun encode(bmp: Bitmap, fmt: OutFormat, q: Int): ByteArray {
        val cf = when (fmt) {
            OutFormat.PNG -> Bitmap.CompressFormat.PNG
            OutFormat.WEBP -> if (Build.VERSION.SDK_INT >= 30) Bitmap.CompressFormat.WEBP_LOSSY else Bitmap.CompressFormat.WEBP
            else -> Bitmap.CompressFormat.JPEG
        }
        return ByteArrayOutputStream().also { bmp.compress(cf, q.coerceIn(1, 100), it) }.toByteArray()
    }

    private fun encodeWebpLossless(bmp: Bitmap): ByteArray = ByteArrayOutputStream().also {
        if (Build.VERSION.SDK_INT >= 30) bmp.compress(Bitmap.CompressFormat.WEBP_LOSSLESS, 100, it)
    }.toByteArray()

    private fun padJpeg(data: ByteArray, targetBytes: Long): ByteArray {
        var rem = (targetBytes - data.size).toInt()
        if (rem < 4 || data.size < 4 || (data[0].toInt() and 0xFF) != 0xFF || (data[1].toInt() and 0xFF) != 0xD8) return data
        var pos = 2
        while (pos + 4 <= data.size && (data[pos].toInt() and 0xFF) == 0xFF) {
            val m = data[pos + 1].toInt() and 0xFF
            if (m in 0xE0..0xEF) {
                val len = ((data[pos + 2].toInt() and 0xFF) shl 8) or (data[pos + 3].toInt() and 0xFF)
                if (len < 2 || pos + 2 + len > data.size) break
                pos += 2 + len
            } else break
        }
        val out = ByteArrayOutputStream(targetBytes.toInt().coerceAtLeast(data.size))
        out.write(data, 0, pos)
        while (rem >= 4) {
            val payload = if (rem > 65537) 65500 else rem - 4; val segLen = payload + 2
            out.write(0xFF); out.write(0xFE); out.write((segLen ushr 8) and 0xFF); out.write(segLen and 0xFF)
            out.write(ByteArray(payload) { 0x20 }); rem -= (payload + 4)
        }
        out.write(data, pos, data.size - pos)
        return out.toByteArray()
    }

    private fun padPng(data: ByteArray, targetBytes: Long): ByteArray {
        val diff = (targetBytes - data.size).toInt()
        if (diff < 20 || data.size < 20) return data
        val pos = data.size - 12
        val type = byteArrayOf('t'.code.toByte(), 'E'.code.toByte(), 'X'.code.toByte(), 't'.code.toByte())
        val prefix = "Comment\u0000".toByteArray(Charsets.US_ASCII)
        val payload = ByteArray(diff - 12) { 0x20 }
        System.arraycopy(prefix, 0, payload, 0, prefix.size)
        val crcVal = CRC32().apply { update(type); update(payload) }.value.toInt()
        return ByteArrayOutputStream(data.size + diff).apply {
            write(data, 0, pos); writeIntBE(this, payload.size); write(type); write(payload); writeIntBE(this, crcVal); write(data, pos, 12)
        }.toByteArray()
    }

    private fun writeIntBE(out: ByteArrayOutputStream, v: Int) {
        out.write((v ushr 24) and 0xFF); out.write((v ushr 16) and 0xFF); out.write((v ushr 8) and 0xFF); out.write(v and 0xFF)
    }

    private fun padPdf(jpegs: List<Pair<ByteArray, Pair<Int, Int>>>, targetBytes: Long): ByteArray {
        var pdf = writePdf(jpegs, 0); if (targetBytes <= pdf.size + 4) return pdf
        var extra = (targetBytes - pdf.size - 3).toInt()
        repeat(3) {
            if (extra <= 0) return pdf
            pdf = writePdf(jpegs, extra); val diff = (targetBytes - pdf.size).toInt()
            if (diff == 0) return pdf; extra += diff
        }
        return pdf
    }

    private fun writePdf(jpegs: List<Pair<ByteArray, Pair<Int, Int>>>, padSpaces: Int): ByteArray {
        val n = jpegs.size; val total = 2 + n * 3; val off = IntArray(total + 1); val out = ByteArrayOutputStream()
        fun s(t: String) = out.write(t.toByteArray(Charsets.US_ASCII))
        fun obj(id: Int, fn: () -> Unit) { off[id] = out.size(); s("$id 0 obj\n"); fn(); s("\nendobj\n") }
        s("%PDF-1.4\n"); obj(1) { s("<< /Type /Catalog /Pages 2 0 R >>") }
        obj(2) { s("<< /Type /Pages /Kids [ ${(0 until n).joinToString(" ") { "${5 + it * 3} 0 R" }} ] /Count $n >>") }
        for (i in 0 until n) {
            val (jpg, d) = jpegs[i]; val imgId = 3 + i * 3; val cId = 4 + i * 3; val pId = 5 + i * 3
            val pw = d.first.coerceAtLeast(1); val ph = d.second.coerceAtLeast(1)
            val pageW = 595; val pageH = (595f * ph / pw).roundToInt().coerceAtLeast(100)
            obj(imgId) { s("<< /Type /XObject /Subtype /Image /Width $pw /Height $ph /ColorSpace /DeviceRGB /BitsPerComponent 8 /Filter /DCTDecode /Length ${jpg.size} >>\nstream\n"); out.write(jpg); s("\nendstream") }
            val cmd = "q $pageW 0 0 $pageH 0 0 cm /Im0 Do Q"
            obj(cId) { s("<< /Length ${cmd.length} >>\nstream\n$cmd\nendstream") }
            obj(pId) { s("<< /Type /Page /Parent 2 0 R /MediaBox [ 0 0 $pageW $pageH ] /Resources << /XObject << /Im0 $imgId 0 R >> >> /Contents $cId 0 R >>") }
        }
        if (padSpaces > 0) { s("\n%"); out.write(ByteArray(padSpaces) { 0x20 }); s("\n") }
        val xp = out.size(); s("xref\n0 ${total + 1}\n0000000000 65535 f \n")
        for (id in 1..total) s(String.format(Locale.US, "%010d 00000 n \n", off[id]))
        s("trailer\n<< /Size ${total + 1} /Root 1 0 R >>\nstartxref\n$xp\n%%EOF\n")
        return out.toByteArray()
    }

    private fun saveBytes(fileName: String, mime: String, bytes: ByteArray): SavedFile? {
        if (Build.VERSION.SDK_INT >= 29) {
            val cv = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, fileName); put(MediaStore.Downloads.MIME_TYPE, mime)
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/ImageConvert"); put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv) ?: return null
            val ok = try { contentResolver.openOutputStream(uri)?.use { it.write(bytes); true } ?: false } catch (e: Exception) { false }
            if (!ok) { contentResolver.delete(uri, null, null); return null }
            cv.clear(); cv.put(MediaStore.Downloads.IS_PENDING, 0); contentResolver.update(uri, cv, null, null)
            return SavedFile(uri, fileName, mime, bytes.size.toLong(), "Downloads/ImageConvert/$fileName")
        }
        return SavedFile(null, fileName, mime, bytes.size.toLong(), "Tap 'Save Copy' to save", bytes)
    }

    private fun openFile(sf: SavedFile) {
        val u = sf.uri ?: return
        try { startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(u, sf.mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) } catch (e: Exception) { toast("Is file type ke liye viewer app nahi mila.") }
    }

    private fun shareFile(sf: SavedFile) {
        val u = sf.uri ?: return
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply { type = sf.mime; putExtra(Intent.EXTRA_STREAM, u); addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION) }, "Share ${sf.name}"))
    }

    private fun decodeBitmap(uri: Uri, maxSide: Int): Bitmap? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, o) }
        if (o.outWidth <= 0 || o.outHeight <= 0) return null
        var s = 1; while (o.outWidth / s > maxSide || o.outHeight / s > maxSide) s *= 2
        val raw = contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = s; inPreferredConfig = Bitmap.Config.ARGB_8888 }) } ?: return null
        val deg = try { contentResolver.openInputStream(uri)?.use { when (ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) { ExifInterface.ORIENTATION_ROTATE_90 -> 90f; ExifInterface.ORIENTATION_ROTATE_180 -> 180f; ExifInterface.ORIENTATION_ROTATE_270 -> 270f; else -> 0f } } ?: 0f } catch (e: Exception) { 0f }
        if (deg == 0f) return raw
        val rot = Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, Matrix().apply { postRotate(deg) }, true)
        if (rot !== raw) raw.recycle(); return rot
    }

    private fun flattenWhite(src: Bitmap): Bitmap = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888).also { Canvas(it).apply { drawColor(Color.WHITE); drawBitmap(src, 0f, 0f, null) } }
    private fun isPdf(uri: Uri) = (contentResolver.getType(uri)?.contains("pdf", true) == true) || getDisplayName(uri).lowercase(Locale.US).endsWith(".pdf")
    private fun getDisplayName(uri: Uri) = try { contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } ?: "file" } catch (e: Exception) { "file" }
    private fun getUriSize(uri: Uri) = try { contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { if (it.moveToFirst()) it.getLong(0) else 0L } ?: 0L } catch (e: Exception) { 0L }
    private fun sanitize(s: String) = s.replace(Regex("[^a-zA-Z0-9_-]"), "_").take(24).ifEmpty { "image" }
    private fun fmtSize(b: Long) = if (b >= 1024L * 1024L) String.format(Locale.US, "%.2f MB", b / 1048576.0) else String.format(Locale.US, "%.1f KB", b / 1024.0)
    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_SHORT).show()
    private fun dp(v: Int) = (v * resources.displayMetrics.density).roundToInt()
    private fun row() = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    private fun col() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    private fun space(h: Int) = View(this).apply { layoutParams = LinearLayout.LayoutParams(1, dp(h)) }
    private fun card() = col().apply { background = roundRect(cardColor(), 14, borderColor()); setPadding(dp(14), dp(14), dp(14), dp(14)); layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(12) } }
    private fun tv(t: String, sp: Float, c: Int, bold: Boolean = false) = TextView(this).apply { text = t; setTextSize(TypedValue.COMPLEX_UNIT_SP, sp); setTextColor(c); if (bold) typeface = Typeface.DEFAULT_BOLD }
    private fun chip(label: String, active: Boolean, fn: () -> Unit) = tv(label, 13f, if (active) Color.WHITE else textColor(), true).apply { gravity = Gravity.CENTER; background = roundRect(if (active) accent else bgColor(), 10, if (active) 0 else borderColor()); setPadding(dp(12), dp(9), dp(12), dp(9)); setOnClickListener { fn() } }
    private fun bigBtn(label: String, bg: Int, fg: Int, fn: () -> Unit) = tv(label, 15f, fg, true).apply { gravity = Gravity.CENTER; background = roundRect(bg, 12, 0); setPadding(dp(16), dp(14), dp(16), dp(14)); setOnClickListener { fn() } }
    private fun roundRect(fill: Int, r: Int, stroke: Int) = GradientDrawable().apply { setColor(fill); cornerRadius = dp(r).toFloat(); if (stroke != 0) setStroke(1, stroke) }

    companion object {
        private const val REQ_PICK = 101
        private const val REQ_SAVE_COPY = 102
    }
                   }
                   
