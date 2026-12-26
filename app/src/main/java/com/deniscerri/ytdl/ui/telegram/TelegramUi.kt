package com.deniscerri.ytdl.ui.telegram

import android.app.Activity
import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.text.InputType
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.webkit.MimeTypeMap
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.database.enums.DownloadType
import com.deniscerri.ytdl.database.models.HistoryItem
import com.deniscerri.ytdl.telegram.TdTelegram
import com.deniscerri.ytdl.telegram.TelegramEntry
import com.deniscerri.ytdl.telegram.TelegramIndex
import com.deniscerri.ytdl.telegram.TelegramService
import com.deniscerri.ytdl.telegram.TelegramSettings
import com.deniscerri.ytdl.telegram.TgUploadFile
import com.deniscerri.ytdl.telegram.Wdf2DataSource
import com.deniscerri.ytdl.telegram.Wdf2StreamReader
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.ui.PlayerView
import com.deniscerri.ytdl.telegram.WdFotosBackup
import com.deniscerri.ytdl.telegram.WdcatPlaylist
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.io.File

// Interfaz Telegram compatible con wdFotos: pestaña con vistas
// Lista/Galería/Tarjeta y botón «Subir» con selector de archivos,
// búsqueda por nombre original y etiquetas locales, y ajustes completos
// con exportar/importar la copia .wdfotos. Las etiquetas y el texto del
// usuario viven solo en el índice local, nunca en el pie de Telegram.
// El vídeo/audio se reproduce en streaming con Media3 sin descargar
// el archivo entero: cifrado WDF2 descifrando bloques de 1 MiB, o en
// claro pidiendo rangos de 1 MiB a TDLib. El WDF1 antiguo se descarga
// completo como hasta ahora, y descargar/compartir/borrar siguen igual.
// Botón ovalado tipo píldora (1.9.2.8): forma redondeada, buen
// contraste y un poco de aire, para que la sección Telegram no se
// vea tan básica. Mismo comportamiento que el botón de siempre.
fun pillButton(
    ctx: android.content.Context,
    label: String,
    background: Int = Color.rgb(42, 171, 238),
    action: () -> Unit
): Button = Button(ctx).apply {
    text = label
    isAllCaps = false
    setTextColor(Color.WHITE)
    textSize = 14f
    setPadding(36, 18, 36, 18)
    stateListAnimator = null
    background = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = 999f
        setColor(background)
    }
    layoutParams = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT,
        ViewGroup.LayoutParams.WRAP_CONTENT
    ).apply { setMargins(6, 6, 6, 6) }
    setOnClickListener { action() }
}

object TelegramActions {

    fun mimeFor(file: File, type: DownloadType?): String? {
        val ext = file.extension.lowercase()
        val mapped = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
        // Si la extensión no dice nada, manda el tipo de descarga: así
        // un vídeo con extensión rara sigue subiendo troceado en WDF2.
        if (mapped != null && mapped != "application/octet-stream") return mapped
        return when (type) {
            DownloadType.video -> "video/mp4"
            DownloadType.audio -> "audio/mpeg"
            else -> "application/octet-stream"
        }
    }

    fun uploadHistoryItem(activity: Activity, item: HistoryItem) {
        val files = item.downloadPath.map { File(it) }.filter { it.isFile }
        if (files.isEmpty()) {
            Toast.makeText(activity, "El archivo ya no está en el dispositivo", Toast.LENGTH_LONG).show()
            return
        }
        if (!TelegramSettings.configured(activity)) {
            Toast.makeText(
                activity,
                "Configura Telegram en Más → Ajustes de Telegram",
                Toast.LENGTH_LONG
            ).show()
            activity.startActivity(Intent(activity, TelegramSettingsActivity::class.java))
            return
        }
        val duplicates = TelegramService.findDuplicates(
            activity, files.map { it.name to it.length() }
        )
        if (duplicates.isNotEmpty()) {
            MaterialAlertDialogBuilder(activity)
                .setTitle("Puede que ya esté en Telegram")
                .setMessage(
                    "Ya hay en el catálogo: " +
                        duplicates.joinToString(", ") +
                        " (mismo nombre y tamaño). ¿Subir igualmente?"
                )
                .setNegativeButton("Cancelar", null)
                .setPositiveButton("Subir igualmente") { _, _ ->
                    doUploadHistoryItem(activity, item, files)
                }
                .show()
            return
        }
        doUploadHistoryItem(activity, item, files)
    }

    private fun doUploadHistoryItem(
        activity: Activity, item: HistoryItem, files: List<File>
    ) {
        Toast.makeText(activity, "Subiendo a Telegram…", Toast.LENGTH_SHORT).show()
        Thread {
            try {
                val uploads = files.map {
                    TgUploadFile(it, it.name, mimeFor(it, item.type), item.time)
                }
                val result = TelegramService.uploadItems(activity, uploads, false) { _, _, _ -> }
                activity.runOnUiThread {
                    val base = when {
                        result.failed > 0 -> "Error al subir: ${result.errors.firstOrNull() ?: ""}"
                        result.uploaded > 0 -> "Subido a Telegram"
                        else -> "Ya estaba subido a Telegram"
                    }
                    val msg = if (result.warnings.isNotEmpty()) {
                        base + ". " + result.warnings.first()
                    } else {
                        base
                    }
                    Toast.makeText(activity, msg, Toast.LENGTH_LONG).show()
                }
            } catch (e: Exception) {
                activity.runOnUiThread {
                    Toast.makeText(activity, "Error al subir: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    fun shareDownloaded(activity: Activity, file: File, mime: String?) {
        try {
            val uri = FileProvider.getUriForFile(
                activity, activity.packageName + ".fileprovider", file
            )
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = mime ?: "*/*"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            activity.startActivity(Intent.createChooser(intent, "Compartir"))
        } catch (e: Exception) {
            Toast.makeText(activity, "No se pudo compartir: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    fun openDownloaded(activity: Activity, file: File, mime: String?) {
        try {
            val uri = FileProvider.getUriForFile(
                activity, activity.packageName + ".fileprovider", file
            )
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, mime ?: "*/*")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            activity.startActivity(intent)
        } catch (e: Exception) {
            Toast.makeText(activity, "Sin aplicación para abrirlo: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }
}

class TelegramFragment : Fragment() {

    private var filter = "todo"
    private var query = ""
    // Modos de vista (1.9.2.7): Lista = filas como la antigua
    // «Galería»; Galería = rejilla como las antiguas «Tarjetas»;
    // Tarjeta = una ficha por fila con la portada a todo el ancho,
    // como las viñetas de YouTube en el móvil.
    private var viewMode = MODE_GALERIA
    private lateinit var viewButton: Button
    private lateinit var uploadButton: Button

    companion object {
        const val MODE_LISTA = 0
        const val MODE_GALERIA = 1
        const val MODE_TARJETA = 2
        val MODE_NAMES = listOf("Lista", "Galería", "Tarjeta")
    }

    // Botón «Subir»: selector del sistema, cualquier tipo de
    // archivo y varios a la vez si el selector lo permite.
    private val uploadLauncher = registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) uploadPicked(uris)
    }
    private lateinit var recycler: RecyclerView
    private lateinit var emptyText: TextView
    private var shown: List<TelegramEntry> = emptyList()
    private var lastWdcatSync = 0L
    // Multiselección para borrar varios a la vez (vídeos, audios o
    // archivos): tocar marca/desmarca, con contador y confirmación.
    private var selectionMode = false
    private val selectedKeys = mutableSetOf<String>()
    private lateinit var selectButton: Button
    private lateinit var deleteSelectedButton: Button
    private lateinit var cancelSelectionButton: Button
    private lateinit var selectionCount: TextView
    private lateinit var bottomBar: LinearLayout
    private lateinit var syncButton: Button
    private lateinit var channelButton: Button
    private lateinit var playlistSelectedButton: Button
    // Orden y lista activa (1.9.2.7).
    private var sortKey = "fecha"
    private var sortAsc = false
    private var activePlaylistId: String? = null
    private var activePlaylistName: String = ""

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View {
        val ctx = requireContext()
        val prefs = ctx.getSharedPreferences("ytdltel_telegram", 0)
        // Migración: «Galería» antigua (tg_grid_mode=false) pasa a
        // Lista y «Tarjetas» antigua (true) pasa a Galería, para
        // seguir viendo lo mismo con el nombre nuevo.
        viewMode = if (prefs.contains("tg_view_mode")) {
            prefs.getInt("tg_view_mode", MODE_GALERIA)
                .coerceIn(MODE_LISTA, MODE_TARJETA)
        } else if (prefs.getBoolean("tg_grid_mode", true)) {
            MODE_GALERIA
        } else {
            MODE_LISTA
        }
        sortKey = prefs.getString("tg_sort_key", "fecha") ?: "fecha"
        sortAsc = prefs.getBoolean("tg_sort_asc", false)
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 16, 24, 0)
        }
        // Parte superior: solo el buscador, a todo el ancho. Los
        // botones van en la barra inferior.
        val search = EditText(ctx).apply {
            hint = "Buscar por nombre, etiqueta o texto"
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            doAfterTextChanged {
                query = it?.toString()?.trim()?.lowercase() ?: ""
                refresh()
            }
        }
        root.addView(search)

        val chips = ChipGroup(ctx).apply { isSingleSelection = true }
        listOf(
            "todo" to "Todo", "imagen" to "Imágenes",
            "video" to "Vídeos", "audio" to "Audio",
            "favoritos" to "★ Favoritos"
        ).forEach { (key, label) ->
            val chip = Chip(ctx).apply {
                text = label
                isCheckable = true
                isChecked = key == filter
                setOnClickListener {
                    filter = key
                    refresh()
                }
            }
            chips.addView(chip)
        }
        root.addView(chips)

        // Ordenar, listas y completar portadas.
        val toolsRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        fun toolButton(label: String, action: () -> Unit): Button =
            pillButton(ctx, label, Color.rgb(70, 110, 140), action).apply {
                layoutParams = LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
                ).apply { setMargins(6, 6, 6, 6) }
            }
        toolsRow.addView(toolButton("Ordenar") { chooseSort(prefs) })
        toolsRow.addView(toolButton("Listas") { showPlaylists() })
        toolsRow.addView(
            toolButton("Completar portadas") { completeCovers() }
        )
        root.addView(toolsRow)

        emptyText = TextView(ctx).apply {
            text = "Sin archivos de Telegram todavía. Sube uno con " +
                "«Subir», desde Descargas, o importa tu copia " +
                ".wdfotos en Más → Ajustes de Telegram."
            setPadding(8, 32, 8, 8)
        }
        root.addView(emptyText)

        recycler = RecyclerView(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
            // Hueco inferior para que la barra no tape contenido.
            setPadding(0, 0, 0, 24)
            clipToPadding = false
        }
        root.addView(recycler)

        // Barra inferior: Subir, Seleccionar, Vista y Sincronizar;
        // en multiselección, contador, lista, borrar y cancelar.
        bottomBar = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 8, 0, 16)
        }
        val actionsRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        fun barButton(label: String, action: () -> Unit): Button =
            pillButton(ctx, label, action = action).apply {
                layoutParams = LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
                ).apply { setMargins(6, 6, 6, 6) }
            }
        // Canal activo: se cambia entre los guardados en ajustes;
        // por defecto el primero. Cada canal muestra su galería y
        // su wdcat, y las subidas van a ese canal.
        channelButton = pillButton(
            ctx, channelLabel(), Color.rgb(70, 110, 140)
        ) { chooseChannel() }.apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(6, 6, 6, 6) }
        }
        bottomBar.addView(channelButton)
        uploadButton = barButton("Subir") { startUpload() }
        selectButton = barButton("Seleccionar") {
            selectionMode = true
            selectedKeys.clear()
            refresh()
        }
        viewButton = barButton("Vista: ${MODE_NAMES[viewMode]}") {
            MaterialAlertDialogBuilder(ctx)
                .setTitle("Modo de vista")
                .setSingleChoiceItems(
                    MODE_NAMES.toTypedArray(), viewMode
                ) { dialog, which ->
                    viewMode = which
                    prefs.edit().putInt("tg_view_mode", viewMode).apply()
                    viewButton.text = "Vista: ${MODE_NAMES[viewMode]}"
                    dialog.dismiss()
                    refresh()
                }
                .setNegativeButton("Cancelar", null)
                .show()
        }
        syncButton = barButton("Sincronizar") { confirmSyncOpen() }
        actionsRow.addView(uploadButton)
        actionsRow.addView(selectButton)
        actionsRow.addView(viewButton)
        actionsRow.addView(syncButton)
        bottomBar.addView(actionsRow)

        val selectionRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        selectionCount = TextView(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
            )
            setPadding(8, 0, 8, 0)
        }
        playlistSelectedButton = pillButton(ctx, "A lista") {
            addToPlaylist(selectedKeys.toList())
        }
        deleteSelectedButton = pillButton(
            ctx, "Borrar seleccionados", Color.rgb(200, 70, 60)
        ) { confirmDeleteSelected() }
        cancelSelectionButton = pillButton(
            ctx, "Cancelar", Color.rgb(120, 130, 140)
        ) {
            selectionMode = false
            selectedKeys.clear()
            refresh()
        }
        selectionRow.addView(selectionCount)
        selectionRow.addView(playlistSelectedButton)
        selectionRow.addView(deleteSelectedButton)
        selectionRow.addView(cancelSelectionButton)
        bottomBar.addView(selectionRow)
        root.addView(bottomBar)
        return root
    }

    override fun onResume() {
        super.onResume()
        refresh()
        syncWdcatNow(force = false)
    }

    private fun channelLabel(): String {
        val ctx = context ?: return "Canal"
        val title = TelegramSettings.targetChatTitle(ctx)
        return if (title.isNotEmpty()) {
            "Canal: $title ▾"
        } else {
            "Canal: Mensajes guardados ▾"
        }
    }

    // Cambiar de canal entre los guardados en ajustes: se carga
    // su wdcat y su galería, y las subidas van a ese canal.
    private fun chooseChannel() {
        val ctx = requireContext()
        val channels = TelegramSettings.savedChannels(ctx)
        if (channels.isEmpty()) {
            MaterialAlertDialogBuilder(ctx)
                .setTitle("Canales de destino")
                .setMessage(
                    "Aún no hay canales guardados. Añade el primero " +
                        "en Más → Ajustes de Telegram → Canales de " +
                        "destino."
                )
                .setPositiveButton("Entendido", null)
                .show()
            return
        }
        val active = TelegramSettings.targetChatId(ctx)
        val labels = channels.mapIndexed { index, channel ->
            val marks = mutableListOf<String>()
            if (index == 0) marks.add("por defecto")
            if (channel.chatId == active) marks.add("activo")
            val suffix = if (marks.isEmpty()) {
                ""
            } else {
                " (${marks.joinToString(", ")})"
            }
            "${index + 1}. ${channel.title}$suffix"
        }.toTypedArray()
        MaterialAlertDialogBuilder(ctx)
            .setTitle("Canal de destino")
            .setItems(labels) { _, which ->
                val channel = channels[which]
                TelegramSettings.saveTarget(
                    ctx, channel.chatId, channel.title
                )
                selectionMode = false
                selectedKeys.clear()
                activePlaylistId = null
                activePlaylistName = ""
                refresh()
                syncWdcatNow(force = true)
                Toast.makeText(
                    ctx, "Canal: ${channel.title}", Toast.LENGTH_SHORT
                ).show()
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    // Al conectar con la pestaña (o al cambiar de canal): lee
    // wdcat.bin del canal activo y reconstruye/completa su
    // galería aunque el índice local esté vacío.
    private fun syncWdcatNow(force: Boolean) {
        val now = System.currentTimeMillis()
        if (!force && now - lastWdcatSync <= 60_000) return
        if (!TelegramSettings.clientConfigured(requireContext())) return
        lastWdcatSync = now
        val activity = activity ?: return
        Thread {
            try {
                val changed = TelegramService.syncWdcatFromTelegram(activity)
                if (changed > 0) {
                    activity.runOnUiThread { if (isAdded) refresh() }
                }
            } catch (e: Exception) {
                // Sin wdcat o sin sesión: galería local como siempre.
            }
        }.start()
    }

    private fun refresh() {
        if (!::recycler.isInitialized) return
        val ctx = requireContext()
        val all = TelegramIndex.load(ctx).filter { entry ->
            TelegramSettings.isActiveChannelEntry(ctx, entry.chatId)
        }
        val filtered = all.filter { entry ->
            val typeOk = when (filter) {
                "imagen" -> entry.isImage
                "video" -> entry.isVideo
                "audio" -> entry.isAudio
                "favoritos" -> entry.favorite
                else -> true
            }
            val listOk = activePlaylistId == null ||
                activePlaylistId in entry.playlists
            val queryOk = query.isEmpty() ||
                entry.name.lowercase().contains(query) ||
                entry.tags.lowercase().contains(query) ||
                entry.userText.lowercase().contains(query) ||
                (entry.groupTitle ?: "").lowercase().contains(query)
            typeOk && listOk && queryOk
        }
        shown = when (sortKey) {
            "titulo" -> filtered.sortedBy { it.name.lowercase() }
            "duracion" -> filtered.sortedBy { it.durationSec ?: 0L }
            "tamano" -> filtered.sortedBy { it.size }
            else -> filtered.sortedBy { it.uploadedAt }
        }.let { if (sortAsc) it else it.reversed() }
        if (activePlaylistId != null) {
            // En una lista manda su orden guardado en wdcat si consta.
            val order = TelegramService.playlists(ctx)
                .firstOrNull { it.id == activePlaylistId }?.entryIds
            if (!order.isNullOrEmpty()) {
                shown = shown.sortedBy {
                    order.indexOf(it.key).takeIf { i -> i >= 0 }
                        ?: Int.MAX_VALUE
                }
            }
        }
        emptyText.visibility = if (shown.isEmpty()) View.VISIBLE else View.GONE
        if (::selectButton.isInitialized) {
            val actionsVisibility =
                if (selectionMode) View.GONE else View.VISIBLE
            selectButton.visibility = actionsVisibility
            uploadButton.visibility = actionsVisibility
            viewButton.visibility = actionsVisibility
            syncButton.visibility = actionsVisibility
            channelButton.visibility = actionsVisibility
            channelButton.text = channelLabel()
            val selectionVisibility =
                if (selectionMode) View.VISIBLE else View.GONE
            selectionCount.visibility = selectionVisibility
            playlistSelectedButton.visibility = selectionVisibility
            deleteSelectedButton.visibility = selectionVisibility
            cancelSelectionButton.visibility = selectionVisibility
            selectionCount.text = "${selectedKeys.size} seleccionados"
            deleteSelectedButton.isEnabled = selectedKeys.isNotEmpty()
            playlistSelectedButton.isEnabled = selectedKeys.isNotEmpty()
        }
        recycler.layoutManager = if (viewMode == MODE_GALERIA) {
            GridLayoutManager(ctx, 3)
        } else {
            LinearLayoutManager(ctx)
        }
        recycler.adapter = EntryAdapter(shown, viewMode, selectionMode, selectedKeys,
            onClick = { entry ->
                if (selectionMode) {
                    if (!selectedKeys.remove(entry.key)) selectedKeys.add(entry.key)
                    refresh()
                } else {
                    openEntry(entry)
                }
            },
            onLongClick = { entry ->
                if (!selectionMode) entryOptions(entry)
            })
    }


    private fun chooseSort(prefs: android.content.SharedPreferences) {
        val options = listOf(
            "fecha" to "Fecha", "titulo" to "Título",
            "duracion" to "Duración", "tamano" to "Tamaño"
        )
        val labels = options.flatMap { (key, label) ->
            listOf("$label ↑", "$label ↓")
        }.toTypedArray()
        val current = options.indexOfFirst { it.first == sortKey }
            .coerceAtLeast(0) * 2 + if (sortAsc) 0 else 1
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("Ordenar por")
            .setSingleChoiceItems(labels, current) { dialog, which ->
                sortKey = options[which / 2].first
                sortAsc = which % 2 == 0
                prefs.edit().putString("tg_sort_key", sortKey)
                    .putBoolean("tg_sort_asc", sortAsc).apply()
                dialog.dismiss()
                refresh()
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun showPlaylists() {
        val ctx = requireContext()
        val lists = TelegramService.playlists(ctx)
        val labels = mutableListOf("Todas", "★ Favoritos")
        labels.addAll(lists.map { "${it.name} (${it.entryIds.size})" })
        labels.add("＋ Nueva lista")
        MaterialAlertDialogBuilder(ctx)
            .setTitle("Listas de reproducción")
            .setItems(labels.toTypedArray()) { _, which ->
                when {
                    which == 0 -> {
                        activePlaylistId = null
                        filter = "todo"
                        refresh()
                    }
                    which == 1 -> {
                        activePlaylistId = null
                        filter = "favoritos"
                        refresh()
                    }
                    which == labels.lastIndex -> createPlaylist()
                    else -> playlistOptions(lists[which - 2])
                }
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun createPlaylist() {
        val ctx = requireContext()
        val input = EditText(ctx).apply { hint = "Nombre de la lista" }
        MaterialAlertDialogBuilder(ctx)
            .setTitle("Nueva lista")
            .setView(input)
            .setNegativeButton("Cancelar", null)
            .setPositiveButton("Crear") { _, _ ->
                val name = input.text.toString().trim()
                if (name.isNotEmpty()) {
                    Thread {
                        try {
                            TelegramService.savePlaylist(
                                ctx, null, name, emptyList()
                            )
                        } catch (e: Exception) {
                        }
                        activity?.runOnUiThread { refresh() }
                    }.start()
                }
            }
            .show()
    }

    private fun playlistOptions(playlist: WdcatPlaylist) {
        val ctx = requireContext()
        val options = arrayOf(
            "Ver lista", "Reproducir en orden", "Renombrar", "Borrar lista"
        )
        MaterialAlertDialogBuilder(ctx)
            .setTitle(playlist.name)
            .setItems(options) { _, which ->
                when (which) {
                    0 -> {
                        activePlaylistId = playlist.id
                        activePlaylistName = playlist.name
                        filter = "todo"
                        refresh()
                        Toast.makeText(
                            ctx, "Lista: ${playlist.name}", Toast.LENGTH_SHORT
                        ).show()
                    }
                    1 -> playPlaylist(playlist)
                    2 -> {
                        val input = EditText(ctx).apply {
                            setText(playlist.name)
                        }
                        MaterialAlertDialogBuilder(ctx)
                            .setTitle("Renombrar lista")
                            .setView(input)
                            .setNegativeButton("Cancelar", null)
                            .setPositiveButton("Guardar") { _, _ ->
                                val name = input.text.toString().trim()
                                if (name.isNotEmpty()) {
                                    Thread {
                                        try {
                                            TelegramService.savePlaylist(
                                                ctx, playlist, name,
                                                playlist.entryIds
                                            )
                                        } catch (e: Exception) {
                                        }
                                        activity?.runOnUiThread { refresh() }
                                    }.start()
                                }
                            }
                            .show()
                    }
                    3 -> {
                        MaterialAlertDialogBuilder(ctx)
                            .setTitle("Borrar lista")
                            .setMessage(
                                "Se borra la lista «${playlist.name}»; " +
                                    "los archivos no se borran."
                            )
                            .setNegativeButton("Cancelar", null)
                            .setPositiveButton("Borrar") { _, _ ->
                                if (activePlaylistId == playlist.id) {
                                    activePlaylistId = null
                                }
                                Thread {
                                    try {
                                        TelegramService.deletePlaylist(
                                            ctx, playlist
                                        )
                                    } catch (e: Exception) {
                                    }
                                    activity?.runOnUiThread { refresh() }
                                }.start()
                            }
                            .show()
                    }
                }
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun playPlaylist(playlist: WdcatPlaylist) {
        val all = TelegramIndex.load(requireContext())
        val queue = playlist.entryIds.mapNotNull { id ->
            all.firstOrNull { it.key == id && (it.isVideo || it.isAudio) }
        }
        if (queue.isEmpty()) {
            Toast.makeText(
                requireContext(), "La lista no tiene vídeo/audio",
                Toast.LENGTH_SHORT
            ).show()
            return
        }
        val intent = Intent(
            requireContext(), TelegramPlayerActivity::class.java
        )
        intent.putExtra(TelegramPlayerActivity.EXTRA_ENTRY_KEY, queue.first().key)
        intent.putExtra(
            TelegramPlayerActivity.EXTRA_QUEUE_KEYS,
            queue.map { it.key }.toTypedArray()
        )
        startActivity(intent)
    }

    private fun addToPlaylist(keys: List<String>) {
        if (keys.isEmpty()) return
        val ctx = requireContext()
        val lists = TelegramService.playlists(ctx)
        val labels = lists.map { it.name }.toMutableList()
        labels.add("＋ Nueva lista")
        MaterialAlertDialogBuilder(ctx)
            .setTitle("Añadir a lista")
            .setItems(labels.toTypedArray()) { _, which ->
                if (which == labels.lastIndex) {
                    val input = EditText(ctx).apply {
                        hint = "Nombre de la lista"
                    }
                    MaterialAlertDialogBuilder(ctx)
                        .setTitle("Nueva lista")
                        .setView(input)
                        .setNegativeButton("Cancelar", null)
                        .setPositiveButton("Crear y añadir") { _, _ ->
                            val name = input.text.toString().trim()
                            if (name.isNotEmpty()) {
                                saveToPlaylist(null, name, keys)
                            }
                        }
                        .show()
                } else {
                    val playlist = lists[which]
                    saveToPlaylist(
                        playlist, playlist.name,
                        (playlist.entryIds + keys).distinct()
                    )
                }
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun saveToPlaylist(
        playlist: WdcatPlaylist?, name: String, keys: List<String>
    ) {
        val ctx = requireContext()
        Thread {
            try {
                TelegramService.savePlaylist(ctx, playlist, name, keys)
                activity?.runOnUiThread {
                    Toast.makeText(
                        ctx, "Añadido a «$name»", Toast.LENGTH_SHORT
                    ).show()
                    selectionMode = false
                    selectedKeys.clear()
                    refresh()
                }
            } catch (e: Exception) {
                activity?.runOnUiThread {
                    Toast.makeText(
                        ctx, "Error: ${e.message}", Toast.LENGTH_LONG
                    ).show()
                }
            }
        }.start()
    }

    private fun completeCovers() {
        val activity = requireActivity()
        Toast.makeText(
            activity, "Completando portadas…", Toast.LENGTH_SHORT
        ).show()
        Thread {
            try {
                val (ok, failed) = TelegramService.completeCovers(activity) {
                        done, total ->
                    if (total > 0 && done % 5 == 0) {
                        activity.runOnUiThread {
                            Toast.makeText(
                                activity,
                                "Portadas: $done de $total…",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                }
                activity.runOnUiThread {
                    Toast.makeText(
                        activity,
                        "Portadas completadas: $ok; sin imagen: $failed",
                        Toast.LENGTH_LONG
                    ).show()
                    refresh()
                }
            } catch (e: Exception) {
                activity.runOnUiThread {
                    Toast.makeText(
                        activity, "Error: ${e.message}", Toast.LENGTH_LONG
                    ).show()
                }
            }
        }.start()
    }

    // «Sincronizar» en abierto, con la opción de la primera imagen.
    private fun confirmSyncOpen() {
        val ctx = requireContext()
        if (!TelegramSettings.clientConfigured(ctx)) {
            MaterialAlertDialogBuilder(ctx)
                .setTitle("Telegram no está configurado")
                .setMessage(
                    "Sincronizar en abierto necesita tu cuenta en " +
                        "Más → Ajustes de Telegram."
                )
                .setNegativeButton("Cancelar", null)
                .setPositiveButton("Ir a ajustes") { _, _ ->
                    startActivity(
                        Intent(ctx, TelegramSettingsActivity::class.java)
                    )
                }
                .show()
            return
        }
        val check = CheckBox(ctx).apply {
            text = "La primera imagen es la portada"
            isChecked = TelegramSettings.coverFirstSync(ctx)
            setPadding(48, 24, 48, 8)
        }
        val note = TextView(ctx).apply {
            text = "Recorre el destino y cataloga en wdcat los " +
                "archivos sin cifrar que aún no estén. Con la opción " +
                "activada, una imagen agrupa todo lo que viene a " +
                "continuación (película, capítulos, canciones de un " +
                "disco, PDFs o ebooks de un libro…) hasta la " +
                "siguiente imagen-portada."
            setPadding(48, 8, 48, 8)
        }
        val layout = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            addView(check)
            addView(note)
        }
        MaterialAlertDialogBuilder(ctx)
            .setTitle("Sincronizar en abierto")
            .setView(layout)
            .setNegativeButton("Cancelar", null)
            .setPositiveButton("Sincronizar") { _, _ ->
                val coverFirst = check.isChecked
                TelegramSettings.saveCoverFirstSync(ctx, coverFirst)
                val activity = requireActivity()
                Toast.makeText(
                    activity, "Sincronizando…", Toast.LENGTH_SHORT
                ).show()
                Thread {
                    try {
                        val result = TelegramService.syncOpen(
                            activity, coverFirst
                        ) { done, total ->
                            if (total > 0 && done % 20 == 0) {
                                activity.runOnUiThread {
                                    Toast.makeText(
                                        activity,
                                        "Sincronizando: $done de $total…",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                            }
                        }
                        activity.runOnUiThread {
                            Toast.makeText(
                                activity,
                                "Añadidos ${result.added} a wdcat" +
                                    if (result.groups > 0) {
                                        " en ${result.groups} grupos"
                                    } else {
                                        ""
                                    },
                                Toast.LENGTH_LONG
                            ).show()
                            refresh()
                        }
                    } catch (e: Exception) {
                        activity.runOnUiThread {
                            Toast.makeText(
                                activity, "Error al sincronizar: " +
                                    "${e.message}",
                                Toast.LENGTH_LONG
                            ).show()
                        }
                    }
                }.start()
            }
            .show()
    }

    // «Subir»: si Telegram no está configurado, aviso claro hacia
    // ajustes; si lo está, selector de archivos del sistema.
    private fun startUpload() {
        val ctx = requireContext()
        if (!TelegramSettings.configured(ctx)) {
            MaterialAlertDialogBuilder(ctx)
                .setTitle("Telegram no está configurado")
                .setMessage(
                    "Configura tu cuenta o el bot y el destino en " +
                        "Más → Ajustes de Telegram para poder subir."
                )
                .setNegativeButton("Cancelar", null)
                .setPositiveButton("Ir a ajustes") { _, _ ->
                    startActivity(
                        Intent(ctx, TelegramSettingsActivity::class.java)
                    )
                }
                .show()
            return
        }
        uploadLauncher.launch(arrayOf("*/*"))
    }

    // Sube lo elegido con el mismo flujo que «Subir a Telegram»
    // desde Descargas: destino y cifrado configurados, troceo
    // según ajuste, preview, índice y wdcat con portadas.
    private fun uploadPicked(uris: List<Uri>) {
        val activity = requireActivity()
        Toast.makeText(
            activity, "Subiendo ${uris.size} a Telegram…", Toast.LENGTH_SHORT
        ).show()
        Thread {
            val tempFiles = mutableListOf<File>()
            try {
                val uploads = uris.mapNotNull { uri ->
                    copyPickedToCache(uri)?.also { tempFiles.add(it.first) }
                        ?.let { (file, name, mime) ->
                            TgUploadFile(
                                file, name,
                                mime ?: TelegramActions.mimeFor(file, null),
                                System.currentTimeMillis()
                            )
                        }
                }
                if (uploads.isEmpty()) {
                    throw Exception("No se pudo leer ningún archivo elegido")
                }
                val duplicates = TelegramService.findDuplicates(
                    activity, uploads.map { it.name to it.sizeBytes }
                )
                if (duplicates.isNotEmpty()) {
                    val proceed = java.util.concurrent.CountDownLatch(1)
                    var accepted = false
                    activity.runOnUiThread {
                        MaterialAlertDialogBuilder(activity)
                            .setTitle("Puede que ya esté en Telegram")
                            .setMessage(
                                "Ya hay en el catálogo: " +
                                    duplicates.joinToString(", ") +
                                    " (mismo nombre y tamaño). " +
                                    "¿Subir igualmente?"
                            )
                            .setNegativeButton("Cancelar") { _, _ ->
                                proceed.countDown()
                            }
                            .setPositiveButton("Subir igualmente") { _, _ ->
                                accepted = true
                                proceed.countDown()
                            }
                            .setOnCancelListener { proceed.countDown() }
                            .show()
                    }
                    proceed.await()
                    if (!accepted) {
                        activity.runOnUiThread {
                            Toast.makeText(
                                activity, "Subida cancelada",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                        return@Thread
                    }
                }
                val result = TelegramService.uploadItems(
                    activity, uploads, false
                ) { done, total, _ ->
                    activity.runOnUiThread {
                        Toast.makeText(
                            activity, "Subiendo $done de $total…",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
                activity.runOnUiThread {
                    val base = when {
                        result.failed > 0 && result.uploaded == 0 ->
                            "Error al subir: ${result.errors.firstOrNull() ?: ""}"
                        result.failed > 0 ->
                            "Subidos ${result.uploaded}; fallaron " +
                                "${result.failed}: " +
                                (result.errors.firstOrNull() ?: "")
                        result.uploaded > 0 ->
                            "Subidos ${result.uploaded} a Telegram"
                        else -> "Ya estaba subido a Telegram"
                    }
                    val msg = if (result.warnings.isNotEmpty()) {
                        base + ". " + result.warnings.first()
                    } else {
                        base
                    }
                    Toast.makeText(activity, msg, Toast.LENGTH_LONG).show()
                    refresh()
                }
            } catch (e: Exception) {
                activity.runOnUiThread {
                    Toast.makeText(
                        activity, "Error al subir: ${e.message}",
                        Toast.LENGTH_LONG
                    ).show()
                }
            } finally {
                tempFiles.forEach { try { it.delete() } catch (e: Exception) { } }
            }
        }.start()
    }

    // Copia el archivo elegido a caché con su nombre original para
    // subirlo igual que uno descargado; null si no se puede leer.
    private fun copyPickedToCache(uri: Uri): Triple<File, String, String?>? {
        val ctx = requireContext()
        var name = "archivo"
        try {
            ctx.contentResolver.query(
                uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    cursor.getString(0)?.takeIf { it.isNotBlank() }
                        ?.let { name = it }
                }
            }
        } catch (e: Exception) {
        }
        val mime = try {
            ctx.contentResolver.getType(uri)
        } catch (e: Exception) {
            null
        }
        val dir = File(ctx.cacheDir, "tg_upload").apply { mkdirs() }
        val safe = name.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val file = File(dir, "${System.currentTimeMillis()}_$safe")
        return try {
            ctx.contentResolver.openInputStream(uri)?.use { input ->
                file.outputStream().use { input.copyTo(it) }
            } ?: return null
            if (file.length() == 0L) {
                file.delete()
                null
            } else {
                Triple(file, name, mime)
            }
        } catch (e: Exception) {
            try { file.delete() } catch (ignored: Exception) { }
            null
        }
    }

    private fun openEntry(entry: TelegramEntry) {
        // Vídeo/audio: reproductor en streaming por bloques/rangos de
        // 1 MiB, cifrado WDF2 o en claro (la cabecera manda); si
        // resulta ser WDF1 antiguo, descarga completo como antes.
        if (entry.isVideo || entry.isAudio) {
            val intent = Intent(requireContext(), TelegramPlayerActivity::class.java)
            intent.putExtra(TelegramPlayerActivity.EXTRA_ENTRY_KEY, entry.key)
            startActivity(intent)
            return
        }
        downloadAndOpen(entry, share = false)
    }

    private fun downloadAndOpen(entry: TelegramEntry, share: Boolean) {
        val activity = requireActivity()
        Toast.makeText(activity, "Descargando de Telegram…", Toast.LENGTH_SHORT).show()
        Thread {
            try {
                val file = TelegramService.downloadEntry(activity, entry) { _, _ -> }
                activity.runOnUiThread {
                    if (share) {
                        TelegramActions.shareDownloaded(activity, file, entry.mimeType)
                    } else {
                        TelegramActions.openDownloaded(activity, file, entry.mimeType)
                    }
                    refresh()
                }
            } catch (e: Exception) {
                activity.runOnUiThread {
                    Toast.makeText(activity, "Error: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    private fun confirmDeleteSelected() {
        val activity = requireActivity()
        val entries = TelegramIndex.load(activity)
            .filter { it.key in selectedKeys }
        if (entries.isEmpty()) return
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("Borrar ${entries.size} de Telegram")
            .setMessage(
                "Se borran de Telegram todos los trozos y la imagen " +
                    "preview de los ${entries.size} seleccionados, y sus " +
                    "fichas completas de wdcat.bin (título, portadas y " +
                    "ruta a los trozos). No se puede deshacer."
            )
            .setNegativeButton("Cancelar", null)
            .setPositiveButton("Borrar") { _, _ ->
                Toast.makeText(
                    activity, "Borrando ${entries.size}…", Toast.LENGTH_SHORT
                ).show()
                Thread {
                    val result = try {
                        TelegramService.deleteEntries(activity, entries)
                    } catch (e: Exception) {
                        null
                    }
                    activity.runOnUiThread {
                        selectionMode = false
                        selectedKeys.clear()
                        val msg = when {
                            result == null ->
                                "Error al borrar; no se ha confirmado ninguno"
                            result.failedNames.isEmpty() ->
                                "Borrados ${result.deleted} de Telegram y de wdcat"
                            else ->
                                "Borrados ${result.deleted}; no se pudieron " +
                                    "borrar: ${result.failedNames.joinToString(", ")}"
                        }
                        Toast.makeText(activity, msg, Toast.LENGTH_LONG).show()
                        refresh()
                    }
                }.start()
            }
            .show()
    }

    // Pulsación larga: reproducir, descargar, compartir, etiquetas y
    // borrar, sin quitar ninguna opción anterior.
    private fun entryOptions(entry: TelegramEntry) {
        val options = mutableListOf<String>()
        if (entry.isVideo || entry.isAudio) options.add("Reproducir")
        options.add("Descargar")
        options.add("Compartir")
        options.add("Cambiar título")
        options.add("Descargar previsualización")
        options.add(
            if (entry.favorite) "Quitar de favoritos" else "★ Favorito"
        )
        options.add("Añadir a lista")
        if (entry.groupId != null) options.add("Descargar grupo")
        options.add("Etiquetas y texto")
        options.add("Eliminar de Telegram")
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(entry.name)
            .setItems(options.toTypedArray()) { _, which ->
                when (options[which]) {
                    "Reproducir" -> openEntry(entry)
                    // Descargar: reconstruye el original uniendo
                    // trozos y descifrando, como hasta ahora.
                    "Descargar" -> downloadAndOpen(entry, share = false)
                    "Compartir" -> downloadAndOpen(entry, share = true)
                    "Cambiar título" -> renameEntry(entry)
                    "Descargar previsualización" -> fetchPreview(entry)
                    "★ Favorito", "Quitar de favoritos" ->
                        toggleFavorite(entry)
                    "Añadir a lista" -> addToPlaylist(listOf(entry.key))
                    "Descargar grupo" -> downloadGroup(entry)
                    "Etiquetas y texto" -> editTags(entry)
                    "Eliminar de Telegram" -> confirmDelete(entry)
                }
            }
            .show()
    }

    private fun renameEntry(entry: TelegramEntry) {
        val ctx = requireContext()
        val input = EditText(ctx).apply { setText(entry.name) }
        MaterialAlertDialogBuilder(ctx)
            .setTitle("Cambiar título")
            .setMessage(
                "Solo cambia el título visible en la galería y en " +
                    "wdcat; el archivo en Telegram no se toca."
            )
            .setView(input)
            .setNegativeButton("Cancelar", null)
            .setPositiveButton("Guardar") { _, _ ->
                val title = input.text.toString().trim()
                if (title.isNotEmpty()) {
                    Thread {
                        try {
                            TelegramService.renameEntry(ctx, entry, title)
                        } catch (e: Exception) {
                        }
                        activity?.runOnUiThread { refresh() }
                    }.start()
                }
            }
            .show()
    }

    private fun toggleFavorite(entry: TelegramEntry) {
        val ctx = requireContext()
        Thread {
            try {
                TelegramService.setFavorite(ctx, entry, !entry.favorite)
            } catch (e: Exception) {
            }
            activity?.runOnUiThread { refresh() }
        }.start()
    }

    private fun fetchPreview(entry: TelegramEntry) {
        val activity = requireActivity()
        Toast.makeText(
            activity, "Descargando previsualización…", Toast.LENGTH_SHORT
        ).show()
        Thread {
            val ok = try {
                TelegramService.fetchPreview(activity, entry)
            } catch (e: Exception) {
                false
            }
            activity.runOnUiThread {
                Toast.makeText(
                    activity,
                    if (ok) {
                        "Previsualización guardada"
                    } else {
                        "No se pudo obtener la previsualización de " +
                            "«${entry.name}»"
                    },
                    Toast.LENGTH_LONG
                ).show()
                refresh()
            }
        }.start()
    }

    private fun downloadGroup(entry: TelegramEntry) {
        val activity = requireActivity()
        Toast.makeText(
            activity, "Descargando grupo…", Toast.LENGTH_SHORT
        ).show()
        Thread {
            try {
                val dir = TelegramService.downloadGroup(activity, entry) {
                        done, total ->
                    activity.runOnUiThread {
                        Toast.makeText(
                            activity,
                            "Grupo: $done de $total…",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
                activity.runOnUiThread {
                    Toast.makeText(
                        activity,
                        "Grupo descargado en ${dir.absolutePath}",
                        Toast.LENGTH_LONG
                    ).show()
                }
            } catch (e: Exception) {
                activity.runOnUiThread {
                    Toast.makeText(
                        activity, "Error: ${e.message}", Toast.LENGTH_LONG
                    ).show()
                }
            }
        }.start()
    }

    private fun confirmDelete(entry: TelegramEntry) {
        val activity = requireActivity()
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("Eliminar de Telegram")
            .setMessage(
                "Se borran los trozos (si va partido), el mensaje original " +
                    "y su preview en Telegram " +
                    "y la entrada del índice local: ${entry.name}"
            )
            .setNegativeButton("Cancelar", null)
            .setPositiveButton("Eliminar") { _, _ ->
                Toast.makeText(activity, "Eliminando…", Toast.LENGTH_SHORT).show()
                Thread {
                    val confirmed = try {
                        TelegramService.deleteEntry(activity, entry)
                    } catch (e: Exception) {
                        false
                    }
                    activity.runOnUiThread {
                        Toast.makeText(
                            activity,
                            if (confirmed) {
                                "Eliminado de Telegram"
                            } else {
                                "Entrada retirada; Telegram no confirmó el borrado"
                            },
                            Toast.LENGTH_LONG
                        ).show()
                        refresh()
                    }
                }.start()
            }
            .show()
    }

    private fun editTags(entry: TelegramEntry) {
        val ctx = requireContext()
        val layout = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 16, 48, 0)
        }
        val tagsInput = EditText(ctx).apply {
            hint = "Etiquetas separadas por comas"
            setText(entry.tags)
        }
        val textInput = EditText(ctx).apply {
            hint = "Texto para buscar"
            setText(entry.userText)
        }
        layout.addView(tagsInput)
        layout.addView(textInput)
        MaterialAlertDialogBuilder(ctx)
            .setTitle(entry.name)
            .setView(layout)
            .setNegativeButton("Cancelar", null)
            .setPositiveButton("Guardar") { _, _ ->
                val tags = tagsInput.text.toString().trim()
                val text = textInput.text.toString().trim()
                TelegramIndex.updateTags(ctx, entry.key, tags, text)
                refresh()
                // La ficha wdcat lleva etiquetas y texto: se actualiza
                // en el catálogo del destino en segundo plano.
                Thread {
                    try {
                        TelegramService.syncWdcatEntry(
                            ctx, entry.copy(tags = tags, userText = text)
                        )
                    } catch (e: Exception) {
                    }
                }.start()
            }
            .show()
    }

    private inner class EntryAdapter(
        private val items: List<TelegramEntry>,
        private val mode: Int,
        private val selecting: Boolean,
        private val selected: Set<String>,
        private val onClick: (TelegramEntry) -> Unit,
        private val onLongClick: (TelegramEntry) -> Unit
    ) : RecyclerView.Adapter<EntryAdapter.Holder>() {

        inner class Holder(
            val root: LinearLayout, val image: ImageView, val label: TextView
        ) : RecyclerView.ViewHolder(root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val ctx = parent.context
            val card = mode == MODE_TARJETA
            val root = LinearLayout(ctx).apply {
                orientation = if (mode == MODE_LISTA) {
                    LinearLayout.HORIZONTAL
                } else {
                    LinearLayout.VERTICAL
                }
                setPadding(8, if (card) 16 else 8, 8, if (card) 20 else 8)
                gravity = Gravity.CENTER_VERTICAL
            }
            val image = ImageView(ctx).apply {
                layoutParams = when (mode) {
                    // Tarjeta: portada a todo el ancho, 16:9 como
                    // las viñetas de YouTube en el móvil.
                    MODE_TARJETA -> LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ((ctx.resources.displayMetrics.widthPixels - 64) * 9) / 16
                    )
                    MODE_GALERIA -> LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, 260
                    )
                    else -> LinearLayout.LayoutParams(180, 180)
                }
                scaleType = ImageView.ScaleType.CENTER_CROP
            }
            val label = TextView(ctx).apply {
                maxLines = if (mode == MODE_LISTA) 3 else 2
                textSize = if (card) 15f else 12f
                setPadding(8, if (card) 12 else 4, 8, 4)
            }
            root.addView(image)
            root.addView(label)
            return Holder(root, image, label)
        }

        override fun getItemCount(): Int = items.size

        private fun durationText(entry: TelegramEntry): String {
            val sec = entry.durationSec ?: return ""
            if (sec <= 0) return ""
            val h = sec / 3600
            val m = (sec % 3600) / 60
            val ss = sec % 60
            return if (h > 0) {
                "%d:%02d:%02d".format(h, m, ss)
            } else {
                "%d:%02d".format(m, ss)
            }
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val entry = items[position]
            val ctx = holder.root.context
            // Tarjeta usa la portada normal de wdcat si está en
            // local; si no, la pequeña/preview de siempre.
            val preview = if (mode == MODE_TARJETA) {
                TelegramIndex.coverNormalFile(ctx, entry)
                    ?: TelegramIndex.previewFile(ctx, entry)
            } else {
                TelegramIndex.previewFile(ctx, entry)
            }
            if (preview != null) {
                holder.image.setImageBitmap(
                    BitmapFactory.decodeFile(preview.absolutePath)
                )
            } else {
                holder.image.setImageResource(
                    when {
                        entry.isVideo -> R.drawable.ic_video
                        entry.isAudio -> R.drawable.ic_music
                        else -> R.drawable.ic_image
                    }
                )
            }
            val type = when {
                entry.isVideo -> "Vídeo"
                entry.isAudio -> "Audio"
                entry.isImage -> "Imagen"
                else -> "Archivo"
            }
            val progress = if (entry.positionSec > 0 &&
                (entry.durationSec ?: 0) > 0
            ) {
                val total = entry.durationSec ?: 1
                val filled = ((entry.positionSec * 10) / total)
                    .toInt().coerceIn(0, 10)
                "▶ " + "▓".repeat(filled) + "░".repeat(10 - filled)
            } else {
                ""
            }
            val extra = listOf(
                durationText(entry),
                if (mode == MODE_TARJETA) type else "",
                entry.artist ?: "",
                entry.groupTitle ?: "",
                progress,
                if (entry.isStreamable) "streaming" else "",
                entry.tags, entry.userText
            ).filter { it.isNotBlank() }.joinToString(" · ")
            val mark = if (selecting) {
                if (entry.key in selected) "☑ " else "☐ "
            } else {
                ""
            }
            holder.root.alpha =
                if (selecting && entry.key !in selected) 0.55f else 1f
            val star = if (entry.favorite) "★ " else ""
            holder.label.text = mark + star +
                if (extra.isEmpty()) entry.name else "${entry.name}\n$extra"
            holder.root.setOnClickListener { onClick(entry) }
            holder.root.setOnLongClickListener {
                onLongClick(entry)
                true
            }
        }
    }
}

class TelegramSettingsActivity : AppCompatActivity() {

    private lateinit var status: TextView
    private lateinit var apiId: EditText
    private lateinit var apiHash: EditText
    private lateinit var phone: EditText
    private lateinit var code: EditText
    private lateinit var password2fa: EditText
    private lateinit var destination: TextView
    private lateinit var channelList: LinearLayout
    private lateinit var botToken: EditText
    private lateinit var botChat: EditText
    private lateinit var topic: EditText
    private lateinit var encryptionPassword: EditText
    private lateinit var encryptCheck: CheckBox
    private lateinit var chunkSize: EditText

    private val exportLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri -> if (uri != null) askBackupPassword { pass -> doExport(uri, pass) } }

    private val importLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri -> if (uri != null) askBackupPassword { pass -> doImport(uri, pass) } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "Ajustes de Telegram"
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 24, 40, 40)
        }
        fun field(hint: String, value: String, password: Boolean = false): EditText {
            val edit = EditText(this).apply {
                this.hint = hint
                setText(value)
                if (password) inputType =
                    InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            }
            root.addView(edit)
            return edit
        }
        fun button(label: String, action: () -> Unit): Button {
            val btn = pillButton(this, label, action = action).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { setMargins(0, 6, 0, 6) }
            }
            root.addView(btn)
            return btn
        }
        fun header(text: String) {
            root.addView(TextView(this).apply {
                this.text = text
                textSize = 17f
                setPadding(0, 28, 0, 8)
            })
        }

        status = TextView(this)
        root.addView(status)

        header("Cuenta de Telegram (TDLib)")
        apiId = field("api_id", TelegramSettings.apiId(this))
        apiHash = field("api_hash", TelegramSettings.apiHash(this), password = true)
        phone = field("Teléfono con prefijo", TelegramSettings.phone(this))
        button("Conectar") {
            TelegramSettings.saveClient(
                this, apiId.text.toString(), apiHash.text.toString(), phone.text.toString()
            )
            TdTelegram.closeClient()
            TdTelegram.start(this)
            toast("Conectando… si pide código, escríbelo abajo")
            updateStatusDelayed()
        }
        code = field("Código recibido en Telegram", "")
        button("Enviar código") {
            TdTelegram.submitCode(code.text.toString().trim())
            updateStatusDelayed()
        }
        password2fa = field("Contraseña de verificación en dos pasos", "", password = true)
        button("Enviar contraseña 2FA") {
            TdTelegram.submitPassword(password2fa.text.toString())
            updateStatusDelayed()
        }

        header("Canales de destino")
        root.addView(TextView(this).apply {
            text = "Guarda los canales que quieras: el primero es " +
                "el de por defecto y en la pestaña Telegram cambias " +
                "entre ellos al instante. Cada canal tiene su " +
                "galería y su wdcat.bin, y las subidas van al canal " +
                "activo. Toca un canal guardado para usarlo, hacerlo " +
                "primero o quitarlo de la lista."
        })
        destination = TextView(this)
        root.addView(destination)
        channelList = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        root.addView(channelList)
        button("Añadir canal (50 últimos)") {
            chooseDestination(recentOnly = true)
        }
        button("Añadir canal (ver todos los chats)") {
            chooseDestination(recentOnly = false)
        }

        header("Bot de respaldo")
        botToken = field("Token del bot", TelegramSettings.botToken(this), password = true)
        botChat = field("Chat del bot", TelegramSettings.botChatId(this))
        topic = field("Tema (opcional)", TelegramSettings.topicId(this)?.toString() ?: "")
        button("Guardar bot") {
            TelegramSettings.saveBot(
                this, botToken.text.toString(), botChat.text.toString(), topic.text.toString()
            )
            toast("Bot guardado")
        }

        header("Cifrado como wdFotos (WDF2 vídeo/audio en bloques de 1 MiB, WDF1 resto)")
        encryptionPassword = field(
            "Contraseña de cifrado", TelegramSettings.encryptionPassword(this), password = true
        )
        encryptCheck = CheckBox(this).apply {
            text = "Subir cifrado con nombres opacos .bin y sin texto"
            isChecked = TelegramSettings.encryptByDefault(this@TelegramSettingsActivity)
        }
        root.addView(encryptCheck)
        button("Guardar cifrado") {
            TelegramSettings.saveEncryptionPassword(this, encryptionPassword.text.toString())
            TelegramSettings.saveEncryptByDefault(this, encryptCheck.isChecked)
            toast("Cifrado guardado")
        }

        header("Troceo al subir a Telegram")
        root.addView(TextView(this).apply {
            text = "Si el archivo supera este tamaño se sube partido en " +
                "trozos de ese tamaño, cada uno como mensaje separado " +
                "en el destino. Por defecto 1 MB: un archivo de 12 MB " +
                "se sube en 12 trozos. Si pones 10 serán trozos de " +
                "10 MB, si pones 100, de 100 MB."
        })
        chunkSize = field(
            "Tamaño de troceo (MB)", TelegramSettings.chunkSizeMb(this).toString()
        ).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
        }
        button("Guardar troceo") {
            val value = chunkSize.text.toString().trim().toIntOrNull()
            if (value == null || !TelegramSettings.saveChunkSizeMb(this, value)) {
                chunkSize.setText(TelegramSettings.chunkSizeMb(this).toString())
                toast("Tamaño de troceo no válido: entre 1 y 1900 MB")
            } else {
                toast("Troceo guardado: trozos de $value MB")
            }
        }

        header("Previsualización de vídeo")
        root.addView(TextView(this).apply {
            text = "Si un vídeo no tiene imagen oficial de " +
                "previsualización, se toma una captura en este " +
                "segundo y eso será su preview. Por defecto 30 " +
                "segundos; si el vídeo dura menos, la captura se " +
                "hace en un punto válido cercano al final."
        })
        val previewSecond = field(
            "Segundo de captura",
            TelegramSettings.previewSecond(this).toString()
        ).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
        }
        button("Guardar segundo de captura") {
            val value = previewSecond.text.toString().trim().toIntOrNull()
            if (value == null ||
                !TelegramSettings.savePreviewSecond(this, value)
            ) {
                previewSecond.setText(
                    TelegramSettings.previewSecond(this).toString()
                )
                toast("Segundo no válido: entre 0 y 86400")
            } else {
                toast("Captura de preview en el segundo $value")
            }
        }

        header("Copia wdcat en WebDAV (opcional)")
        root.addView(TextView(this).apply {
            text = "Si rellenas la URL, cada actualización del " +
                "catálogo guarda también el wdcat.bin cifrado en " +
                "esa ruta WebDAV. Sin rellenar, no se usa."
        })
        val webdavUrl = field(
            "URL WebDAV (carpeta o …/wdcat.bin)",
            TelegramSettings.wdcatWebdavUrl(this)
        )
        val webdavUser = field(
            "Usuario WebDAV", TelegramSettings.wdcatWebdavUser(this)
        )
        val webdavPassword = field(
            "Contraseña WebDAV",
            TelegramSettings.wdcatWebdavPassword(this), password = true
        )
        button("Guardar WebDAV de wdcat") {
            TelegramSettings.saveWdcatWebdav(
                this, webdavUrl.text.toString(),
                webdavUser.text.toString(),
                webdavPassword.text.toString()
            )
            toast("WebDAV de wdcat guardado")
        }
        button("Restaurar wdcat desde WebDAV") {
            toast("Restaurando wdcat…")
            Thread {
                try {
                    val changed =
                        TelegramService.restoreWdcatFromWebdav(this)
                    runOnUiThread {
                        toast(
                            "wdcat restaurado: $changed fichas nuevas"
                        )
                        updateStatus()
                    }
                } catch (e: Exception) {
                    runOnUiThread { toast("Error: ${e.message}") }
                }
            }.start()
        }

        header("Copia .wdfotos (compatible con wdFotos)")
        button("Exportar copia completa cifrada") {
            exportLauncher.launch("copia.wdfotos")
        }
        button("Importar copia completa cifrada") {
            importLauncher.launch(arrayOf("*/*"))
        }
        button("Reconstruir índice desde el historial") {
            toast("Reconstruyendo…")
            Thread {
                try {
                    val count = TelegramService.rebuildFromHistory(this)
                    runOnUiThread { toast("Índice reconstruido: $count entradas"); updateStatus() }
                } catch (e: Exception) {
                    runOnUiThread { toast("Error: ${e.message}") }
                }
            }.start()
        }

        setContentView(ScrollView(this).apply { addView(root) })
        if (TelegramSettings.clientConfigured(this)) TdTelegram.start(this)
        updateStatus()
    }

    private fun toast(message: String) =
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()

    private fun updateStatusDelayed() {
        Thread {
            Thread.sleep(2500)
            runOnUiThread { updateStatus() }
        }.start()
    }

    private fun updateStatus() {
        val entries = TelegramIndex.load(this)
        val previews = TelegramIndex.countLocalPreviews(this)
        status.text = "Estado: ${TdTelegram.authState} · Índice: ${entries.size} entradas · " +
            "Previews en el dispositivo: $previews" +
            if (TelegramIndex.lastError.isNotEmpty()) {
                "\nÚltimo error: ${TelegramIndex.lastError}"
            } else {
                ""
            }
        val title = TelegramSettings.targetChatTitle(this)
        destination.text = if (title.isNotEmpty()) {
            "Canal activo: $title"
        } else {
            "Canal activo: Mensajes guardados"
        }
        if (::channelList.isInitialized) {
            channelList.removeAllViews()
            val channels = TelegramSettings.savedChannels(this)
            val active = TelegramSettings.targetChatId(this)
            if (channels.isEmpty()) {
                channelList.addView(TextView(this).apply {
                    text = "Sin canales guardados todavía."
                    setPadding(0, 8, 0, 8)
                })
            }
            channels.forEachIndexed { index, channel ->
                val marks = mutableListOf<String>()
                if (index == 0) marks.add("★ por defecto")
                if (channel.chatId == active) marks.add("● activo")
                val suffix = if (marks.isEmpty()) {
                    ""
                } else {
                    "  " + marks.joinToString(" · ")
                }
                val row = pillButton(
                    this,
                    "${index + 1}. ${channel.title}$suffix",
                    if (channel.chatId == active) {
                        Color.rgb(42, 171, 238)
                    } else {
                        Color.rgb(70, 110, 140)
                    }
                ) { channelOptions(channel) }.apply {
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { setMargins(0, 6, 0, 6) }
                    gravity = Gravity.START or Gravity.CENTER_VERTICAL
                }
                channelList.addView(row)
            }
        }
    }

    private fun channelOptions(
        channel: TelegramSettings.SavedChannel
    ) {
        MaterialAlertDialogBuilder(this)
            .setTitle(channel.title)
            .setItems(
                arrayOf(
                    "Usar ahora",
                    "Hacer primero (por defecto)",
                    "Quitar de guardados"
                )
            ) { _, which ->
                when (which) {
                    0 -> {
                        TelegramSettings.saveTarget(
                            this, channel.chatId, channel.title
                        )
                        toast("Canal activo: ${channel.title}")
                    }
                    1 -> {
                        TelegramSettings.setDefaultChannel(
                            this, channel.chatId
                        )
                        toast(
                            "Primer canal (por defecto): " +
                                channel.title
                        )
                    }
                    else -> {
                        TelegramSettings.removeSavedChannel(
                            this, channel.chatId
                        )
                        toast(
                            "Canal quitado de guardados: " +
                                channel.title
                        )
                    }
                }
                updateStatus()
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun chooseDestination(recentOnly: Boolean) {
        toast("Cargando chats…")
        Thread {
            try {
                if (!TdTelegram.ensureAuthorized(this)) {
                    throw Exception("Sesión no iniciada: conecta primero tu cuenta")
                }
                val chats = TdTelegram.listChats(if (recentOnly) 50 else 500)
                runOnUiThread {
                    val search = EditText(this).apply { hint = "Buscar chat" }
                    val names = chats.map { it.title }.toTypedArray()
                    val dialog = MaterialAlertDialogBuilder(this)
                        .setTitle(
                            if (recentOnly) {
                                "50 últimos canales, grupos y usuarios utilizados"
                            } else {
                                "Todos los chats"
                            }
                        )
                        .setView(search)
                        .setItems(names) { _, which ->
                            val chat = chats[which]
                            TelegramSettings.saveTarget(this, chat.id, chat.title)
                            toast("Canal guardado y activo: ${chat.title}")
                            updateStatus()
                        }
                        .setNegativeButton("Cancelar", null)
                        .show()
                    search.doAfterTextChanged { text ->
                        val q = text?.toString()?.lowercase() ?: ""
                        val filtered = chats.filter { it.title.lowercase().contains(q) }
                        dialog.listView?.adapter = android.widget.ArrayAdapter(
                            this, android.R.layout.simple_list_item_1,
                            filtered.map { it.title }
                        )
                        dialog.listView?.setOnItemClickListener { _, _, which, _ ->
                            val chat = filtered[which]
                            TelegramSettings.saveTarget(this, chat.id, chat.title)
                            toast("Canal guardado y activo: ${chat.title}")
                            updateStatus()
                            dialog.dismiss()
                        }
                    }
                }
            } catch (e: Exception) {
                runOnUiThread { toast("Error: ${e.message}") }
            }
        }.start()
    }

    private fun askBackupPassword(action: (String) -> Unit) {
        val input = EditText(this).apply {
            hint = "Contraseña de la copia .wdfotos"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("Copia .wdfotos")
            .setView(input)
            .setNegativeButton("Cancelar", null)
            .setPositiveButton("Continuar") { _, _ -> action(input.text.toString()) }
            .show()
    }

    private fun doExport(uri: Uri, password: String) {
        Thread {
            try {
                val bytes = WdFotosBackup.exportBytes(this, password)
                contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
                    ?: throw Exception("No se pudo escribir el archivo")
                runOnUiThread { toast("Copia exportada") }
            } catch (e: Exception) {
                runOnUiThread { toast("Error al exportar: ${e.message}") }
            }
        }.start()
    }

    private fun doImport(uri: Uri, password: String) {
        Thread {
            try {
                val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() }
                    ?: throw Exception("No se pudo leer el archivo")
                WdFotosBackup.importBytes(this, bytes, password)
                runOnUiThread {
                    // Solo se rellena lo de Telegram; los ajustes de
                    // ytdltel no se tocan.
                    apiId.setText(TelegramSettings.apiId(this))
                    apiHash.setText(TelegramSettings.apiHash(this))
                    phone.setText(TelegramSettings.phone(this))
                    botToken.setText(TelegramSettings.botToken(this))
                    botChat.setText(TelegramSettings.botChatId(this))
                    encryptionPassword.setText(TelegramSettings.encryptionPassword(this))
                    encryptCheck.isChecked = TelegramSettings.encryptByDefault(this)
                    chunkSize.setText(TelegramSettings.chunkSizeMb(this).toString())
                    toast("Copia importada: Telegram rellenado")
                    updateStatus()
                }
            } catch (e: Exception) {
                runOnUiThread { toast("Error al importar: ${e.message}") }
            }
        }.start()
    }
}

// Reproductor Media3 para el vídeo/audio de Telegram: reproduce en
// streaming por bloques de 1 MiB bajo demanda (descifrando si es
// WDF2, por rangos de TDLib si va en claro), con seek, sin descargar
// el archivo entero. Si la cabecera resulta ser WDF1 (archivo
// antiguo) o el streaming falla, ofrece la descarga completa.
class TelegramPlayerActivity : AppCompatActivity() {

    private var player: ExoPlayer? = null
    private lateinit var status: TextView
    private lateinit var fallbackButton: Button
    private var entry: TelegramEntry? = null
    private var queueKeys: List<String> = emptyList()
    private var lastSavedPosition = -1L
    private var lastSaveAt = 0L

    companion object {
        const val EXTRA_ENTRY_KEY = "entry_key"
        const val EXTRA_QUEUE_KEYS = "queue_keys"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val key = intent.getStringExtra(EXTRA_ENTRY_KEY) ?: ""
        queueKeys = intent.getStringArrayExtra(EXTRA_QUEUE_KEYS)
            ?.toList() ?: emptyList()
        entry = TelegramIndex.load(this).firstOrNull { it.key == key }
        val current = entry
        if (current == null) {
            Toast.makeText(this, "Entrada no encontrada", Toast.LENGTH_LONG).show()
            finish()
            return
        }
        title = current.name
        val root = FrameLayout(this)
        val playerView = PlayerView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        root.addView(playerView)
        status = TextView(this).apply {
            text = "Preparando streaming…"
            setPadding(32, 32, 32, 32)
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP
            )
        }
        root.addView(status)
        fallbackButton = Button(this).apply {
            text = "Descargar completo y abrir"
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            )
            setOnClickListener { downloadFull() }
        }
        root.addView(fallbackButton)
        setContentView(root)

        Thread {
            try {
                val reader = TelegramService.openTelegramStream(this, current)
                runOnUiThread { startPlayer(playerView, current, reader) }
            } catch (e: Wdf2StreamReader.NotWdf2Exception) {
                // WDF1 antiguo: descarga completa como hasta ahora.
                runOnUiThread {
                    status.text = "Formato antiguo (WDF1): descargando completo…"
                    downloadFull()
                }
            } catch (e: Exception) {
                runOnUiThread {
                    status.text = "Error de streaming: ${e.message}"
                    fallbackButton.visibility = View.VISIBLE
                }
            }
        }.start()
    }

    private fun startPlayer(
        playerView: PlayerView, entry: TelegramEntry,
        reader: com.deniscerri.ytdl.telegram.TelegramStreamReader
    ) {
        val exoPlayer = ExoPlayer.Builder(this).build()
        player = exoPlayer
        playerView.player = exoPlayer
        val mediaItem = MediaItem.Builder()
            .setUri(Uri.parse("wdf2://telegram/${entry.originalMessageId ?: 0}"))
            .setMimeType(entry.mimeType)
            .build()
        val source = ProgressiveMediaSource.Factory(Wdf2DataSource.Factory(reader))
            .createMediaSource(mediaItem)
        exoPlayer.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_READY) {
                    status.visibility = View.GONE
                    // Continuar viendo: retoma donde se quedó.
                    if (entry.positionSec > 5 &&
                        exoPlayer.currentPosition < 1000
                    ) {
                        exoPlayer.seekTo(entry.positionSec * 1000)
                        status.visibility = View.VISIBLE
                        status.text = "Continuando donde lo dejaste…"
                    }
                }
                if (playbackState == Player.STATE_ENDED) {
                    savePositionNow(finished = true)
                    playNextInQueue()
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (!isPlaying) savePositionNow(finished = false)
            }

            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo,
                newPosition: Player.PositionInfo,
                reason: Int
            ) {
                // Guardado periódico moderado durante la reproducción.
                val now = System.currentTimeMillis()
                if (now - lastSaveAt > 30_000) {
                    lastSaveAt = now
                    savePositionNow(finished = false)
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                status.visibility = View.VISIBLE
                status.text = "Error al reproducir: ${error.message}"
                fallbackButton.visibility = View.VISIBLE
            }
        })
        exoPlayer.setMediaSource(source)
        exoPlayer.prepare()
        exoPlayer.playWhenReady = true
        // Guardado de posición cada 30 s, sin resubir wdcat a
        // cada pocos segundos: solo si cambió de verdad.
        val handler = Handler(Looper.getMainLooper())
        handler.postDelayed(object : Runnable {
            override fun run() {
                if (player == null) return
                savePositionNow(finished = false)
                handler.postDelayed(this, 30_000)
            }
        }, 30_000)
    }

    private fun downloadFull() {
        val current = entry ?: return
        fallbackButton.visibility = View.GONE
        status.visibility = View.VISIBLE
        status.text = "Descargando de Telegram…"
        Thread {
            try {
                val file = TelegramService.downloadEntry(this, current) { _, _ -> }
                runOnUiThread {
                    TelegramActions.openDownloaded(this, file, current.mimeType)
                    finish()
                }
            } catch (e: Exception) {
                runOnUiThread {
                    status.text = "Error: ${e.message}"
                    fallbackButton.visibility = View.VISIBLE
                }
            }
        }.start()
    }

    private fun savePositionNow(finished: Boolean) {
        val current = entry ?: return
        val posSec = if (finished) {
            0L
        } else {
            ((player?.currentPosition ?: 0L) / 1000)
                .takeIf { it > 5 } ?: 0L
        }
        if (posSec == lastSavedPosition) return
        lastSavedPosition = posSec
        val appContext = applicationContext
        Thread {
            try {
                TelegramService.savePosition(appContext, current, posSec)
            } catch (e: Exception) {
            }
        }.start()
    }

    private fun playNextInQueue() {
        val current = entry ?: return
        val index = queueKeys.indexOf(current.key)
        val nextKey = queueKeys.getOrNull(index + 1) ?: return
        val next = TelegramIndex.load(this)
            .firstOrNull { it.key == nextKey } ?: return
        val intent = Intent(this, TelegramPlayerActivity::class.java)
        intent.putExtra(EXTRA_ENTRY_KEY, next.key)
        intent.putExtra(EXTRA_QUEUE_KEYS, queueKeys.toTypedArray())
        startActivity(intent)
        finish()
    }

    override fun onStop() {
        savePositionNow(finished = false)
        super.onStop()
        player?.playWhenReady = false
    }

    override fun onDestroy() {
        savePositionNow(finished = false)
        player?.release()
        player = null
        super.onDestroy()
    }
}
