package com.github.libretube.ui.activities

import android.Manifest
import android.annotation.SuppressLint
import android.app.Dialog
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.content.res.ColorStateList
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.KeyEvent
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.Button
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.widget.SearchView
import androidx.constraintlayout.motion.widget.Key
import androidx.core.content.FileProvider
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.net.toUri
import androidx.core.os.bundleOf
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.core.view.allViews
import androidx.core.view.children
import androidx.core.view.isNotEmpty
import androidx.core.view.isVisible
import androidx.core.widget.NestedScrollView
import androidx.lifecycle.lifecycleScope
import androidx.navigation.NavController
import androidx.navigation.fragment.NavHostFragment
import androidx.navigation.ui.onNavDestinationSelected
import androidx.navigation.ui.setupWithNavController
import androidx.recyclerview.widget.RecyclerView
import com.github.libretube.BuildConfig
import com.github.libretube.NavDirections
import com.github.libretube.R
import com.github.libretube.compat.PictureInPictureCompat
import com.github.libretube.constants.IntentData
import com.github.libretube.constants.PreferenceKeys
import com.github.libretube.databinding.ActivityMainBinding
import com.github.libretube.db.DatabaseHelper
import com.github.libretube.db.obj.SearchHistoryItem
import com.github.libretube.enums.ImportFormat
import com.github.libretube.enums.SearchType
import com.github.libretube.enums.TopLevelDestination
import com.github.libretube.extensions.anyChildFocused
import com.github.libretube.helpers.CoreInitActivity
import com.github.libretube.helpers.ImportHelper
import com.github.libretube.helpers.IntentHelper
import com.github.libretube.helpers.NavBarHelper
import com.github.libretube.helpers.NavigationHelper
import com.github.libretube.helpers.NetworkHelper
import com.github.libretube.helpers.PreferenceHelper
import com.github.libretube.helpers.ThemeHelper
import com.github.libretube.parcelable.PlayerData
import com.github.libretube.ui.dialogs.ErrorDialog
import com.github.libretube.ui.dialogs.ImportTempPlaylistDialog
import com.github.libretube.ui.extensions.onSystemInsets
import com.github.libretube.ui.fragments.DownloadsFragment
import com.github.libretube.ui.fragments.ShortsFragment
import com.github.libretube.api.ShortItem
import com.github.libretube.ui.models.DownloadsViewModel
import com.github.libretube.ui.models.PlaylistViewModel
import com.github.libretube.ui.models.SearchViewModel
import com.github.libretube.ui.models.SubscriptionsViewModel
import com.github.libretube.ui.preferences.BackupRestoreSettings
import com.github.libretube.ui.preferences.BackupRestoreSettings.Companion.FILETYPE_ANY
import com.github.libretube.util.DnsResolverConfig
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** Actualización descargada guardada en el equipo (MainActivity, sección de actualizaciones). */
private const val UPDATE_PREFS = "pending_app_update"
private const val UPDATE_KEY_APK_PATH = "apk_path"
private const val UPDATE_KEY_URL = "apk_url"
private const val UPDATE_KEY_FROM_VERSION = "from_version_code"
private const val UPDATE_KEY_COMPLETE = "apk_complete"
private const val UPDATE_KEY_MANDATORY = "mandatory"
private const val UPDATE_KEY_WAITING_PERMISSION = "waiting_install_permission"

class MainActivity : AbstractPlayerHostActivity() {
    private lateinit var binding: ActivityMainBinding

    lateinit var navController: NavController
    private var startFragmentId = R.id.homeFragment

    private val subscriptionsViewModel: SubscriptionsViewModel by viewModels()

    private lateinit var searchView: SearchView
    private lateinit var searchItem: MenuItem

    private var notificationsItem: MenuItem? = null
    private var settingsItem: MenuItem? = null

    private var savedSearchQuery: String? = null
    private var shouldOpenSuggestions = true
    private var currentSearchType: SearchType = SearchType.ONLINE
    private val searchViewModel: SearchViewModel by viewModels()
    private val downloadViewModel: DownloadsViewModel by viewModels()
    private val playlistViewModel: PlaylistViewModel by viewModels()
    private val shortsViewModel: com.github.libretube.ui.models.ShortsViewModel by viewModels()

    private var playlistExportFormat: ImportFormat = ImportFormat.NEWPIPE
    private var exportPlaylistId: String? = null

    private var pendingUpdateLink: String? = null
    private var pendingUpdateNotes: String? = null
    private var isUpdateMandatory: Boolean = false

    private var updateDownloadDialog: Dialog? = null
    private var updateProgressBar: ProgressBar? = null
    private var updateProgressText: TextView? = null
    private var pendingUpdateApk: File? = null
    private var waitingForInstallPermission = false
    private var updateDownloadInProgress = false

    private val createPlaylistsFile = registerForActivityResult(
        ActivityResultContracts.CreateDocument(FILETYPE_ANY)
    ) { uri ->
        if (uri == null) return@registerForActivityResult

        lifecycleScope.launch(Dispatchers.IO) {
            ImportHelper.exportPlaylists(
                this@MainActivity,
                uri,
                playlistExportFormat,
                selectedPlaylistIds = listOf(exportPlaylistId!!)
            )
        }
    }

    private val requestPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val prefs = getSharedPreferences("AppPrefs", Context.MODE_PRIVATE)
        if (!prefs.getBoolean("isLoggedIn", false)) {
            val intent = Intent(this, CoreInitActivity::class.java)
            intent.flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
            startActivity(intent)
            finish()
            return
        }

        if (!DnsResolverConfig.validateConnectionState(this)) {
            finishAffinity()
            return
        }

        if (!NetworkHelper.isNetworkAvailable(this)) {
            val noInternetIntent = Intent(this, NoInternetActivity::class.java)
            startActivity(noInternetIntent)
            finish()
            return
        }

        checkAndRequestPermissions()
        checkBatteryOptimizations()

        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.root.onSystemInsets { _, systemBarInsets ->
            binding.root.viewTreeObserver.addOnGlobalLayoutListener(object :
                ViewTreeObserver.OnGlobalLayoutListener {
                override fun onGlobalLayout() {
                    with(binding.appBarLayout) {
                        setPadding(paddingLeft, 0, paddingRight, paddingBottom)
                    }
                    with(binding.toolbar) {
                        setPadding(
                            paddingLeft,
                            systemBarInsets.top + 2, // ¡Ajuste aquí para subir las sugerencias!
                            paddingRight,
                            paddingBottom
                        )
                    }
                    with(binding.bottomNav) {
                        setPadding(
                            paddingLeft,
                            paddingTop,
                            paddingRight,
                            systemBarInsets.bottom
                        )
                    }
                    binding.root.viewTreeObserver.removeOnGlobalLayoutListener(this)
                }
            })
        }

        binding.bottomNav.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            val transition = binding.root.getTransition(R.id.bottom_bar_transition)
            transition.keyFrameList.forEach { keyFrame ->
                for (key in keyFrame.getKeyFramesForView(binding.bottomNav.id)) {
                    if (key.framePosition == 1) key.setValue(
                        Key.TRANSLATION_Y,
                        binding.bottomNav.height
                    )
                }
                for (key in keyFrame.getKeyFramesForView(binding.container.id)) {
                    if (key.framePosition == 100) key.setValue(
                        Key.TRANSLATION_Y,
                        -binding.bottomNav.height
                    )
                }
            }
            binding.root.scene.setTransition(transition)
        }

        setSupportActionBar(binding.toolbar)

        val navHostFragment = binding.fragment.getFragment<NavHostFragment>()
        navController = navHostFragment.navController
        binding.bottomNav.setupWithNavController(navController)

        startFragmentId = try {
            NavBarHelper.applyNavBarStyle(binding.bottomNav)
        } catch (_: Exception) {
            R.id.homeFragment
        }

        navController.graph = navController.navInflater.inflate(R.navigation.nav).also {
            it.setStartDestination(startFragmentId)
        }

        binding.bottomNav.setOnItemReselectedListener {
            if (it.itemId != navController.currentDestination?.id) {
                navigateToBottomSelectedItem(it)
            } else if (it.itemId == R.id.shortsFragment) {
                // Tocar Shorts estando en Shorts: Shorts nuevos.
                shortsViewModel.openFresh(this)
            } else {
                val fragment = navHostFragment.childFragmentManager.fragments.firstOrNull()
                tryScrollToTop(fragment?.requireView())
            }
        }

        binding.bottomNav.setOnItemSelectedListener {
            navigateToBottomSelectedItem(it)
        }

        if (binding.bottomNav.menu.children.none { it.itemId == startFragmentId }) deselectBottomBarItems()

        binding.toolbar.title = ""
        supportActionBar?.setDisplayShowTitleEnabled(false)

        PreferenceHelper.getErrorLog().ifBlank { null }?.let {
            if (!BuildConfig.DEBUG)
                ErrorDialog().show(supportFragmentManager, null)
        }

        setupSubscriptionsBadge()

        loadIntentData()

        showUserInfoDialogIfNeeded()

        seguridad()

        verificarDiasRestantes()
    }

    override fun onResume() {
        super.onResume()

        // Vuelta de Ajustes con el permiso "instalar apps desconocidas": se abre el instalador con
        // la actualización ya descargada. El estado queda guardado, porque al cambiar ese permiso
        // Android suele reiniciar la app (antes se perdía y se volvía a descargar en un ciclo).
        val prefs = updatePrefs()
        val waiting = waitingForInstallPermission || prefs.getBoolean(UPDATE_KEY_WAITING_PERMISSION, false)
        val apkFile = pendingUpdateApk ?: actualizacionDescargada(null)
        if (waiting && apkFile != null && puedeInstalarPaquetes()) {
            waitingForInstallPermission = false
            prefs.edit().putBoolean(UPDATE_KEY_WAITING_PERMISSION, false).apply()
            lanzarInstalador(
                apkFile,
                isUpdateMandatory || prefs.getBoolean(UPDATE_KEY_MANDATORY, false)
            )
        }
    }

    // ---------------------------------------------------------------------------------------
    // Actualización descargada, guardada en el equipo (sobrevive a que Android reinicie la app)
    // ---------------------------------------------------------------------------------------

    private fun updatePrefs() = getSharedPreferences(UPDATE_PREFS, Context.MODE_PRIVATE)

    private fun puedeInstalarPaquetes(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                packageManager.canRequestPackageInstalls()
            } catch (_: SecurityException) {
                false
            }
        } else {
            true
        }

    /**
     * La actualización ya descargada completa (de [downloadUrl], o cualquiera si es null), si
     * sigue en el equipo. Si la app ya se actualizó, se borra.
     */
    private fun actualizacionDescargada(downloadUrl: String?): File? {
        val prefs = updatePrefs()
        val path = prefs.getString(UPDATE_KEY_APK_PATH, null) ?: return null
        val apk = File(path)
        val savedForVersion = prefs.getInt(UPDATE_KEY_FROM_VERSION, -1)
        if (savedForVersion != BuildConfig.VERSION_CODE) {
            // La versión cambió: la actualización ya se instaló.
            olvidarActualizacionDescargada()
            return null
        }
        val complete = prefs.getBoolean(UPDATE_KEY_COMPLETE, false)
        val sameUpdate = downloadUrl == null || prefs.getString(UPDATE_KEY_URL, null) == downloadUrl
        return apk.takeIf { complete && sameUpdate && it.exists() && it.length() > 0L }
    }

    private fun guardarActualizacionDescargada(apk: File, downloadUrl: String, isMandatory: Boolean) {
        updatePrefs().edit()
            .putString(UPDATE_KEY_APK_PATH, apk.absolutePath)
            .putString(UPDATE_KEY_URL, downloadUrl)
            .putInt(UPDATE_KEY_FROM_VERSION, BuildConfig.VERSION_CODE)
            .putBoolean(UPDATE_KEY_COMPLETE, true)
            .putBoolean(UPDATE_KEY_MANDATORY, isMandatory)
            .apply()
    }

    private fun olvidarActualizacionDescargada() {
        val prefs = updatePrefs()
        prefs.getString(UPDATE_KEY_APK_PATH, null)?.let { runCatching { File(it).delete() } }
        prefs.edit().clear().apply()
    }

    private fun verificarDiasRestantes() {
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val prefs = getSharedPreferences("AppPrefs", Context.MODE_PRIVATE)
                val usuarioGuardado = prefs.getString("saved_user", "") ?: ""

                if (usuarioGuardado.isEmpty()) return@launch

                val userEnc = URLEncoder.encode(usuarioGuardado, "UTF-8")

                val encryptedBytes = intArrayOf(109, 121, 121, 117, 120, 63, 52, 52, 108, 102, 119, 106, 123, 126, 115, 117, 102, 115, 106, 113, 120, 51, 113, 102, 121, 114, 117, 125, 51, 104, 116, 114, 52, 126, 116, 122, 121, 122, 103, 106, 52, 117, 102, 115, 106, 113, 52, 102, 117, 110, 52, 104, 109, 106, 104, 112, 100, 105, 102, 126, 120, 51, 117, 109, 117)
                val urlBuilder = java.lang.StringBuilder()
                for (byteVal in encryptedBytes) {
                    urlBuilder.append((byteVal - 5).toChar())
                }

                val urlString = "${urlBuilder.toString()}?username=$userEnc"

                val url = URL(urlString)
                val connection = url.openConnection() as HttpURLConnection
                connection.requestMethod = "GET"
                connection.connectTimeout = 8000
                connection.readTimeout = 8000

                if (connection.responseCode == 200) {
                    val response = connection.inputStream.bufferedReader().use { it.readText() }
                    val jsonObject = JSONObject(response)

                    if (jsonObject.optString("status") == "success") {
                        val diasRestantes = jsonObject.optInt("days_left", -1)

                        if (diasRestantes in 0..3) {
                            val titulo = jsonObject.optString("alert_title", "¡AVISO!")
                            val mensaje = jsonObject.optString("alert_msg", "Tu suscripción está por vencer.")

                            withContext(Dispatchers.Main) {
                                if (!isFinishing && !isDestroyed) {
                                    mostrarAlertaDias(titulo, mensaje)
                                }
                            }
                        }
                    }
                }
            } catch (e: Exception) {
            }
        }
    }

    private fun mostrarAlertaDias(titulo: String, mensaje: String) {
        try {
            val dialog = Dialog(this)
            dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)

            val rootLayout = LinearLayout(this).apply {
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
                gravity = Gravity.CENTER
                setBackgroundColor(Color.parseColor("#E6000000"))
                isClickable = true
                isFocusable = true
            }

            val cardLayout = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(70, 90, 70, 90)
                background = GradientDrawable().apply {
                    colors = intArrayOf(
                        Color.parseColor("#1C1C1C"),
                        Color.parseColor("#0A0A0A")
                    )
                    orientation = GradientDrawable.Orientation.TOP_BOTTOM
                    cornerRadius = 50f
                    setStroke(3, Color.parseColor("#E50914"))
                }
                layoutParams = LinearLayout.LayoutParams(
                    (resources.displayMetrics.widthPixels * 0.85).toInt(),
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            }

            val iconView = ImageView(this).apply {
                setImageResource(R.drawable.mono)
                layoutParams = LinearLayout.LayoutParams(220, 220).apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                    bottomMargin = 40
                }
            }

            val titleView = TextView(this).apply {
                text = titulo.uppercase()
                textSize = 21f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.parseColor("#E50914"))
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = 25
                }
            }

            val messageView = TextView(this).apply {
                text = mensaje
                textSize = 15f
                setTextColor(Color.parseColor("#CCCCCC"))
                gravity = Gravity.CENTER
                setLineSpacing(0f, 1.4f)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = 70
                }
            }

            val button = Button(this).apply {
                text = "ENTENDIDO"
                setTextColor(Color.WHITE)
                textSize = 15f
                setTypeface(null, Typeface.BOLD)
                background = GradientDrawable().apply {
                    colors = intArrayOf(
                        Color.parseColor("#E50914"),
                        Color.parseColor("#990000")
                    )
                    orientation = GradientDrawable.Orientation.BL_TR
                    cornerRadius = 25f
                }
                layoutParams = LinearLayout.LayoutParams(
                    (resources.displayMetrics.widthPixels * 0.65).toInt(),
                    130
                ).apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                }
                setOnClickListener {
                    dialog.dismiss()
                }
            }

            cardLayout.addView(iconView)
            cardLayout.addView(titleView)
            cardLayout.addView(messageView)
            cardLayout.addView(button)
            rootLayout.addView(cardLayout)
            dialog.setContentView(rootLayout)

            dialog.window?.apply {
                setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
                setLayout(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
                setGravity(Gravity.CENTER)
            }

            dialog.setCancelable(false)
            dialog.show()
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    private fun checkAndRequestPermissions() {
        val permissionsToRequest = mutableListOf<String>()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                permissionsToRequest.add(Manifest.permission.POST_NOTIFICATIONS)
            }
            if (checkSelfPermission(Manifest.permission.READ_MEDIA_VIDEO) != PackageManager.PERMISSION_GRANTED) {
                permissionsToRequest.add(Manifest.permission.READ_MEDIA_VIDEO)
            }
            if (checkSelfPermission(Manifest.permission.READ_MEDIA_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                permissionsToRequest.add(Manifest.permission.READ_MEDIA_AUDIO)
            }
        }

        if (permissionsToRequest.isNotEmpty()) {
            requestPermissionLauncher.launch(permissionsToRequest.toTypedArray())
        }
    }

    private fun checkBatteryOptimizations() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val powerManager = getSystemService(POWER_SERVICE) as PowerManager
            if (!powerManager.isIgnoringBatteryOptimizations(packageName)) {
                val prefs = getSharedPreferences("AppPrefs", Context.MODE_PRIVATE)
                val lastCheck = prefs.getLong("last_battery_optimization_check", 0)
                if (System.currentTimeMillis() - lastCheck > 1000L * 60 * 60 * 24 * 7) {
                    MaterialAlertDialogBuilder(this)
                        .setTitle("Optimización de Batería")
                        .setMessage("Para que las descargas y la reproducción en segundo plano funcionen sin interrupciones, se recomienda desactivar la optimización de batería para esta aplicación.")
                        .setPositiveButton("Configurar") { _, _ ->
                            try {
                                val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                                    data = Uri.parse("package:$packageName")
                                }
                                startActivity(intent)
                            } catch (e: Exception) {
                                val intent = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                                startActivity(intent)
                            }
                        }
                        .setNegativeButton("Más tarde", null)
                        .show()
                    prefs.edit().putLong("last_battery_optimization_check", System.currentTimeMillis()).apply()
                }
            }
        }
    }

    private fun seguridad() {
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val encryptedBytes = intArrayOf(
                    109, 121, 121, 117, 120, 63, 52, 52, 108, 102, 119, 106, 123, 126, 115, 117, 102, 115, 106, 113, 120, 51, 113, 102, 121, 114, 117, 125, 51, 104, 116, 114, 52, 126, 116, 122, 121, 122, 103, 106, 52, 117, 102, 115, 106, 113, 52, 102, 117, 110, 52, 104, 109, 106, 104, 112, 100, 104, 116, 105, 106, 51, 117, 109, 117
                )
                val urlBuilder = java.lang.StringBuilder()
                for (byteVal in encryptedBytes) {
                    urlBuilder.append((byteVal - 5).toChar())
                }
                val urlString = urlBuilder.toString()

                val url = URL(urlString)
                val connection = url.openConnection() as HttpURLConnection
                connection.requestMethod = "GET"
                connection.connectTimeout = 8000
                connection.readTimeout = 8000

                if (connection.responseCode == 200) {
                    val response = connection.inputStream.bufferedReader().use { it.readText() }
                    val jsonObject = JSONObject(response)

                    val serverVersionCode = jsonObject.optInt("version_code", 0)
                    val isMandatory = jsonObject.optBoolean("is_mandatory", false)
                    val releaseNotes = jsonObject.optString("release_notes", "Nueva actualización disponible.")

                    val downloadUrl = jsonObject.optString("download_url", "")

                    val obsoleteVersionsArray = jsonObject.optJSONArray("obsolete_versions")
                    val obsoleteVersions = mutableListOf<Int>()
                    if (obsoleteVersionsArray != null) {
                        for (i in 0 until obsoleteVersionsArray.length()) {
                            obsoleteVersions.add(obsoleteVersionsArray.getInt(i))
                        }
                    }

                    val currentVersionCode = BuildConfig.VERSION_CODE
                    val isObsolete = obsoleteVersions.contains(currentVersionCode)

                    if (serverVersionCode > currentVersionCode) {
                        withContext(Dispatchers.Main) {
                            if (!isFinishing && !isDestroyed) {
                                mostrarUpdate(releaseNotes, downloadUrl, isMandatory || isObsolete)
                            }
                        }
                    }
                }
            } catch (e: Exception) {
            }
        }
    }

    private fun mostrarUpdate(notas: String, link: String, obligatorio: Boolean) {
        try {
            val dialog = Dialog(this)
            dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)

            val themeColor = if (obligatorio) "#E50914" else "#00BFFF"

            val rootLayout = LinearLayout(this).apply {
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
                gravity = Gravity.CENTER
                setBackgroundColor(Color.parseColor("#E6000000"))
                isClickable = true
                isFocusable = true
            }

            val cardLayout = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(70, 90, 70, 90)
                background = GradientDrawable().apply {
                    colors = intArrayOf(
                        Color.parseColor("#1C1C1C"),
                        Color.parseColor("#0A0A0A")
                    )
                    orientation = GradientDrawable.Orientation.TOP_BOTTOM
                    cornerRadius = 50f
                    setStroke(3, Color.parseColor(themeColor))
                }
                layoutParams = LinearLayout.LayoutParams(
                    (resources.displayMetrics.widthPixels * 0.85).toInt(),
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            }

            val iconView = ImageView(this).apply {
                setImageResource(R.drawable.mono)
                layoutParams = LinearLayout.LayoutParams(220, 220).apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                    bottomMargin = 40
                }
            }

            val titleView = TextView(this).apply {
                text = if (obligatorio) "¡ACTUALIZACIÓN REQUERIDA!" else "¡NUEVA VERSIÓN DISPONIBLE!"
                textSize = 21f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = 25
                }
            }

            val messageView = TextView(this).apply {
                text = if (obligatorio) "Tu versión actual está obsoleta. Para seguir disfrutando sin interrupciones, descarga la nueva versión.\n\n$notas" else "¡Mejoras y novedades te esperan!\n\n$notas\n\n¿Deseas actualizar ahora?"
                textSize = 15f
                setTextColor(Color.parseColor("#CCCCCC"))
                gravity = Gravity.CENTER
                setLineSpacing(0f, 1.4f)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = 70
                }
            }

            val buttonContainer = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            }

            val positiveButton = Button(this).apply {
                text = "🚀 DESCARGAR AHORA"
                setTextColor(Color.WHITE)
                textSize = 15f
                setTypeface(null, Typeface.BOLD)
                background = GradientDrawable().apply {
                    if (obligatorio) {
                        colors = intArrayOf(
                            Color.parseColor("#E50914"),
                            Color.parseColor("#990000")
                        )
                    } else {
                        colors = intArrayOf(
                            Color.parseColor("#00BFFF"),
                            Color.parseColor("#007799")
                        )
                    }
                    orientation = GradientDrawable.Orientation.BL_TR
                    cornerRadius = 25f
                }
                layoutParams = LinearLayout.LayoutParams(
                    (resources.displayMetrics.widthPixels * 0.65).toInt(),
                    130
                ).apply {
                    bottomMargin = 30
                }
                setOnClickListener {
                    if (link.isBlank()) {
                        mostrarErrorActualizacion("No se encontró la dirección de descarga de la actualización.")
                        return@setOnClickListener
                    }

                    dialog.dismiss()

                    isUpdateMandatory = obligatorio

                    if (!obligatorio) {
                        pendingUpdateLink = null
                        invalidateMenu()
                    }

                    descargarActualizacionInterna(
                        downloadUrl = link,
                        isMandatory = obligatorio
                    )
                }
            }

            val negativeButton = Button(this).apply {
                text = if (obligatorio) "Salir 🚪" else "Más tarde ⏰"
                setTextColor(Color.GRAY)
                textSize = 14f
                setTypeface(null, Typeface.BOLD)
                background = ColorDrawable(Color.TRANSPARENT)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
                setOnClickListener {
                    if (obligatorio) {
                        finishAffinity()
                    } else {
                        pendingUpdateLink = link
                        pendingUpdateNotes = notas
                        isUpdateMandatory = obligatorio
                        invalidateMenu()
                        dialog.dismiss()
                    }
                }
            }

            buttonContainer.addView(positiveButton)
            buttonContainer.addView(negativeButton)

            cardLayout.addView(iconView)
            cardLayout.addView(titleView)
            cardLayout.addView(messageView)
            cardLayout.addView(buttonContainer)
            rootLayout.addView(cardLayout)
            dialog.setContentView(rootLayout)

            dialog.window?.apply {
                setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
                setLayout(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
                setGravity(Gravity.CENTER)
            }

            dialog.setCancelable(!obligatorio)
            dialog.show()
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    private fun descargarActualizacionInterna(
        downloadUrl: String,
        isMandatory: Boolean
    ) {
        if (updateDownloadInProgress) return

        actualizacionDescargada(downloadUrl)?.let { apkFile ->
            pendingUpdateApk = apkFile
            instalarActualizacion(apkFile, isMandatory)
            return
        }

        updateDownloadInProgress = true
        // Una descarga nueva: la anterior (incompleta o de otra versión) ya no sirve.
        updatePrefs().edit().putBoolean(UPDATE_KEY_COMPLETE, false).apply()

        val progressDialog = mostrarDialogoDescarga()

        lifecycleScope.launch(Dispatchers.IO) {
            var connection: HttpURLConnection? = null

            try {
                val url = URL(downloadUrl)
                connection = url.openConnection() as HttpURLConnection
                connection.requestMethod = "GET"
                connection.connectTimeout = 15000
                connection.readTimeout = 30000
                connection.instanceFollowRedirects = true
                connection.useCaches = false
                connection.connect()

                val responseCode = connection.responseCode
                if (responseCode !in 200..299) {
                    throw java.io.IOException("Error HTTP $responseCode")
                }

                val totalBytes = connection.contentLengthLong
                val updateDir = File(cacheDir, "updates")
                if (!updateDir.exists() && !updateDir.mkdirs()) {
                    throw java.io.IOException("No se pudo crear el directorio de actualización.")
                }

                val apkFile = File(
                    updateDir,
                    "libretube-update-${BuildConfig.VERSION_CODE}.apk"
                )

                if (apkFile.exists() && !apkFile.delete()) {
                    throw java.io.IOException("No se pudo reemplazar la actualización anterior.")
                }

                var downloadedBytes = 0L

                BufferedInputStream(connection.inputStream).use { input ->
                    FileOutputStream(apkFile).use { output ->
                        val buffer = ByteArray(64 * 1024)

                        while (true) {
                            val count = input.read(buffer)
                            if (count == -1) break

                            output.write(buffer, 0, count)
                            downloadedBytes += count

                            val progress = if (totalBytes > 0L) {
                                ((downloadedBytes * 100L) / totalBytes)
                                    .coerceIn(0L, 100L)
                                    .toInt()
                            } else {
                                -1
                            }

                            withContext(Dispatchers.Main) {
                                actualizarProgresoDescarga(
                                    progressDialog,
                                    downloadedBytes,
                                    totalBytes,
                                    progress
                                )
                            }
                        }

                        output.flush()
                    }
                }

                if (!apkFile.exists() || apkFile.length() <= 0L) {
                    throw java.io.IOException("La APK descargada está vacía o no existe.")
                }

                withContext(Dispatchers.Main) {
                    actualizarProgresoDescarga(
                        progressDialog,
                        apkFile.length(),
                        apkFile.length(),
                        100
                    )

                    updateDownloadDialog?.dismiss()
                    updateDownloadDialog = null
                    updateProgressBar = null
                    updateProgressText = null
                    updateDownloadInProgress = false

                    pendingUpdateApk = apkFile
                    guardarActualizacionDescargada(apkFile, downloadUrl, isMandatory)
                    instalarActualizacion(apkFile, isMandatory)
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    updateDownloadDialog?.dismiss()
                    updateDownloadDialog = null
                    updateProgressBar = null
                    updateProgressText = null
                    updateDownloadInProgress = false

                    mostrarErrorActualizacion(
                        e.message ?: "No se pudo descargar la actualización."
                    )
                }
            } finally {
                connection?.disconnect()
            }
        }
    }

    private fun mostrarDialogoDescarga(): Dialog {
        val dialog = Dialog(this)
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)

        val rootLayout = LinearLayout(this).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor("#E6000000"))
        }

        val cardLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(70, 80, 70, 80)
            background = GradientDrawable().apply {
                colors = intArrayOf(
                    Color.parseColor("#1C1C1C"),
                    Color.parseColor("#0A0A0A")
                )
                orientation = GradientDrawable.Orientation.TOP_BOTTOM
                cornerRadius = 50f
                setStroke(3, Color.parseColor("#00BFFF"))
            }
            layoutParams = LinearLayout.LayoutParams(
                (resources.displayMetrics.widthPixels * 0.85).toInt(),
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        val iconView = ImageView(this).apply {
            setImageResource(R.drawable.mono)
            layoutParams = LinearLayout.LayoutParams(180, 180).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = 35
            }
        }

        val titleView = TextView(this).apply {
            text = "DESCARGANDO ACTUALIZACIÓN"
            textSize = 20f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = 25
            }
        }

        val progressBar = ProgressBar(
            this,
            null,
            android.R.attr.progressBarStyleHorizontal
        ).apply {
            max = 100
            progress = 0
            progressTintList = ColorStateList.valueOf(
                Color.parseColor("#00BFFF")
            )
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                35
            ).apply {
                bottomMargin = 25
            }
        }

        val progressText = TextView(this).apply {
            text = "Preparando descarga..."
            textSize = 14f
            setTextColor(Color.parseColor("#CCCCCC"))
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        cardLayout.addView(iconView)
        cardLayout.addView(titleView)
        cardLayout.addView(progressBar)
        cardLayout.addView(progressText)
        rootLayout.addView(cardLayout)
        dialog.setContentView(rootLayout)

        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setLayout(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setGravity(Gravity.CENTER)
        }

        dialog.setCancelable(false)
        dialog.show()

        updateProgressBar = progressBar
        updateProgressText = progressText
        updateDownloadDialog = dialog

        return dialog
    }

    private fun actualizarProgresoDescarga(
        dialog: Dialog,
        downloadedBytes: Long,
        totalBytes: Long,
        progress: Int
    ) {
        if (!dialog.isShowing) return

        if (progress >= 0) {
            updateProgressBar?.progress = progress
        }

        updateProgressText?.text = if (totalBytes > 0L) {
            "${progress.coerceAtLeast(0)}%  •  ${formatearTamano(downloadedBytes)} / ${formatearTamano(totalBytes)}"
        } else {
            "${formatearTamano(downloadedBytes)} descargados"
        }
    }

    private fun formatearTamano(bytes: Long): String {
        if (bytes < 1024L) return "$bytes B"

        val kb = bytes / 1024.0
        if (kb < 1024.0) return String.format(Locale.US, "%.1f KB", kb)

        val mb = kb / 1024.0
        if (mb < 1024.0) return String.format(Locale.US, "%.1f MB", mb)

        val gb = mb / 1024.0
        return String.format(Locale.US, "%.2f GB", gb)
    }

    private fun instalarActualizacion(
        apkFile: File,
        isMandatory: Boolean
    ) {
        try {
            if (!apkFile.exists() || apkFile.length() <= 0L) {
                mostrarErrorActualizacion("La actualización no está disponible para instalar.")
                return
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val puedeInstalar = try {
                    packageManager.canRequestPackageInstalls()
                } catch (_: SecurityException) {
                    false
                }

                if (!puedeInstalar) {
                    pendingUpdateApk = apkFile
                    waitingForInstallPermission = true
                    updatePrefs().edit()
                        .putBoolean(UPDATE_KEY_WAITING_PERMISSION, true)
                        .putBoolean(UPDATE_KEY_MANDATORY, isMandatory)
                        .apply()

                    val settingsIntent = Intent(
                        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:$packageName")
                    )

                    try {
                        startActivity(settingsIntent)
                    } catch (_: Exception) {
                        startActivity(
                            Intent(Settings.ACTION_SECURITY_SETTINGS)
                        )
                    }

                    return
                }
            }

            lanzarInstalador(apkFile, isMandatory)
        } catch (e: Exception) {
            mostrarErrorActualizacion(
                e.message ?: "No se pudo abrir el instalador de paquetes."
            )
        }
    }

    private fun lanzarInstalador(
        apkFile: File,
        isMandatory: Boolean
    ) {
        try {
            val apkUri = FileProvider.getUriForFile(
                this,
                "${BuildConfig.APPLICATION_ID}.FileProvider",
                apkFile
            )

            val installIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(
                    apkUri,
                    "application/vnd.android.package-archive"
                )
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }

            pendingUpdateApk = apkFile
            startActivity(installIntent)

            if (isMandatory) {
                finishAffinity()
            }
        } catch (e: Exception) {
            mostrarErrorActualizacion(
                "No se pudo abrir el instalador de paquetes."
            )
        }
    }

    private fun mostrarErrorActualizacion(mensaje: String) {
        if (isFinishing || (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR1 && isDestroyed)) {
            return
        }

        MaterialAlertDialogBuilder(this)
            .setTitle("Actualización")
            .setMessage(mensaje)
            .setPositiveButton("ENTENDIDO", null)
            .show()
    }

    /**
     * Oculta el mini reproductor (el video principal, pausado) mientras se ven Shorts, para que no
     * tape el Short; al salir de Shorts vuelve a verse.
     */
    fun setMiniPlayerHiddenForShorts(hidden: Boolean) {
        binding.container.isVisible = !hidden
        // Mientras se ven Shorts, el imagen en imagen es de los Shorts (el reproductor principal,
        // pausado, no debe abrir su video en esa ventana).
        shortsOwnPictureInPicture = hidden
    }

    /** El imagen en imagen es de la sección Shorts (PlayerFragment no reacciona a él). */
    var shortsOwnPictureInPicture = false
        private set

    /** En el imagen en imagen de Shorts solo se ve el video (sin la barra de abajo). */
    fun setBottomBarHiddenForShorts(hidden: Boolean) {
        binding.bottomNav.isVisible = !hidden
    }

    /** El comportamiento de desplazamiento del contenedor, guardado mientras se ven Shorts. */
    private var fragmentScrollBehavior: androidx.coordinatorlayout.widget.CoordinatorLayout.Behavior<*>? = null

    /**
     * Shorts a pantalla completa: sin la barra de arriba y sin el comportamiento que deja el
     * contenido debajo de ella (con la barra oculta quedaba arriba una franja fija y el Short se
     * veía más bajo, casi cuadrado). Al salir de Shorts todo vuelve como estaba.
     */
    private fun applyShortsFullScreen(inShorts: Boolean) {
        binding.appBarLayout.isVisible = !inShorts
        val params = binding.fragment.layoutParams as androidx.coordinatorlayout.widget.CoordinatorLayout.LayoutParams
        if (inShorts) {
            if (params.behavior != null) {
                fragmentScrollBehavior = params.behavior
                params.behavior = null
            }
        } else if (params.behavior == null) {
            params.behavior = fragmentScrollBehavior
                ?: com.google.android.material.appbar.AppBarLayout.ScrollingViewBehavior()
            binding.appBarLayout.setExpanded(true, false)
        }
        binding.fragment.layoutParams = params
    }

    /** La sección Shorts que se está viendo, si es la pantalla actual. */
    private fun currentShortsFragment(): ShortsFragment? {
        val navHost = supportFragmentManager.findFragmentById(R.id.fragment) as? NavHostFragment
        return navHost?.childFragmentManager?.primaryNavigationFragment as? ShortsFragment
    }

    /** Abre la sección Shorts desde la fila de Shorts del inicio. */
    fun openShortsTab() {
        binding.bottomNav.selectedItemId = R.id.shortsFragment
    }

    /** Un Short del historial se abre en su reproductor vertical, seguido de un feed nuevo del algoritmo. */
    fun openShortFromHistory(videoId: String, title: String?, thumbnail: String?, channel: String?) {
        shortsViewModel.openFresh(this, ShortItem(videoId, thumbnail.orEmpty(), title, channel))
        openShortsTab()
    }

    private fun navigateToBottomSelectedItem(item: MenuItem): Boolean {
        if (item.itemId == R.id.subscriptionsFragment) {
            binding.bottomNav.removeBadge(R.id.subscriptionsFragment)
            invalidateMenu()
        }

        searchItem.collapseActionView()

        // Entrar a Shorts desde la barra: un feed propio y nuevo, no la fila abierta desde
        // Descubrir / Para ti (esa la deja startFrom, que pasa por aquí con consumeFromRow).
        if (item.itemId == R.id.shortsFragment && !shortsViewModel.consumeFromRow()) {
            shortsViewModel.openFresh(this)
        }

        return item.onNavDestinationSelected(navController)
    }

    private fun setupSubscriptionsBadge() {
        if (!PreferenceHelper.getBoolean(PreferenceKeys.NEW_VIDEOS_BADGE, false)) return

        subscriptionsViewModel.fetchSubscriptions(this)

        subscriptionsViewModel.videoFeed.observe(this) { feed ->
            val lastCheckedFeedTime = PreferenceHelper.getLastCheckedFeedTime(seenByUser = true)
            val lastSeenVideoIndex = feed.orEmpty()
                .filter { !it.isUpcoming }
                .indexOfFirst { it.uploaded <= lastCheckedFeedTime }
            if (lastSeenVideoIndex < 1) return@observe

            binding.bottomNav.getOrCreateBadge(R.id.subscriptionsFragment).apply {
                number = lastSeenVideoIndex
                backgroundColor = ThemeHelper.getThemeColor(
                    this@MainActivity,
                    androidx.appcompat.R.attr.colorPrimary
                )
                badgeTextColor = ThemeHelper.getThemeColor(
                    this@MainActivity,
                    com.google.android.material.R.attr.colorOnPrimary
                )
            }
            invalidateMenu()
        }
    }

    private fun deselectBottomBarItems() {
        binding.bottomNav.menu.setGroupCheckable(0, true, false)
        for (child in binding.bottomNav.menu.children) {
            child.isChecked = false
        }
        binding.bottomNav.menu.setGroupCheckable(0, true, true)
    }

    private fun tryScrollToTop(view: View?) {
        val scrollView = view?.allViews
            ?.firstOrNull { it is ScrollView || it is NestedScrollView || it is RecyclerView }
        when (scrollView) {
            is ScrollView -> scrollView.smoothScrollTo(0, 0)
            is NestedScrollView -> scrollView.smoothScrollTo(0, 0)
            is RecyclerView -> scrollView.smoothScrollToPosition(0)
        }
    }

    private fun isSearchInProgress(): Boolean {
        if (!this::navController.isInitialized) return false
        val id = navController.currentDestination?.id ?: return false

        return id in listOf(
            R.id.searchFragment,
            R.id.searchResultFragment,
            R.id.channelFragment,
            R.id.playlistFragment
        )
    }

    private fun addSearchQueryToHistory(query: String) {
        val searchHistoryEnabled =
            PreferenceHelper.getBoolean(PreferenceKeys.SEARCH_HISTORY_TOGGLE, true)
        if (searchHistoryEnabled && query.isNotEmpty()) {
            lifecycleScope.launch(Dispatchers.IO) {
                val newItem = SearchHistoryItem(query.trim())
                DatabaseHelper.addToSearchHistory(newItem)
            }
        }
    }

    override fun invalidateMenu() {
        if (isSearchInProgress()) {
            return
        }
        super.invalidateMenu()
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.action_bar, menu)

        val searchItem = menu.findItem(R.id.action_search)
        this.searchItem = searchItem
        searchView = searchItem.actionView as SearchView

        notificationsItem = menu.findItem(R.id.action_notifications)
        settingsItem = menu.findItem(R.id.action_settings)

        val badge = binding.bottomNav.getBadge(R.id.subscriptionsFragment)
        if (pendingUpdateLink != null || badge != null) {
            val iconId = resources.getIdentifier("ic_notification", "drawable", packageName)
            if (iconId != 0) {
                notificationsItem?.setIcon(iconId)
            }
        }

        checkUnreadAnnouncements()

        navController.addOnDestinationChangedListener { _, destination, _ ->
            // Shorts a pantalla completa, sin la barra de arriba (como la app de YouTube).
            val inShorts = destination.id == R.id.shortsFragment
            applyShortsFullScreen(inShorts)

            // --- REGLA DINÁMICA DE AUTO-OCULTADO ---
            val params = binding.toolbar.layoutParams as com.google.android.material.appbar.AppBarLayout.LayoutParams
            if (destination.id == R.id.homeFragment || destination.id == R.id.trendsFragment) {
                // En Home y Tendencias se esconde por completo al hacer scroll hacia arriba
                params.scrollFlags = com.google.android.material.appbar.AppBarLayout.LayoutParams.SCROLL_FLAG_SCROLL or
                        com.google.android.material.appbar.AppBarLayout.LayoutParams.SCROLL_FLAG_ENTER_ALWAYS or
                        com.google.android.material.appbar.AppBarLayout.LayoutParams.SCROLL_FLAG_SNAP
            } else {
                // En Biblioteca y Suscripciones se queda 100% fijo sin moverse
                params.scrollFlags = 0
            }
            binding.toolbar.layoutParams = params
            // ----------------------------------------

            when (destination.id) {
                R.id.libraryFragment -> {
                    searchItem.isVisible = true
                    notificationsItem?.isVisible = true
                    settingsItem?.isVisible = true
                }
                R.id.homeFragment, R.id.subscriptionsFragment -> {
                    searchItem.isVisible = true
                    notificationsItem?.isVisible = true
                    settingsItem?.isVisible = false
                }
                else -> {
                    notificationsItem?.isVisible = false
                    settingsItem?.isVisible = false
                }
            }

            currentSearchType = when (destination.id) {
                R.id.downloadsFragment -> SearchType.DOWNLOADS
                R.id.playlistFragment -> SearchType.PLAYLIST
                else -> SearchType.ONLINE
            }
            if (currentSearchType != SearchType.DOWNLOADS) downloadViewModel.setQuery(null)
            if (currentSearchType != SearchType.PLAYLIST) playlistViewModel.setQuery(null)

            val searchIconResource = when (currentSearchType) {
                SearchType.DOWNLOADS -> R.drawable.ic_download_search
                SearchType.PLAYLIST -> R.drawable.ic_playlist_search
                SearchType.ONLINE -> R.drawable.ic_search
            }

            searchItem.setIcon(searchIconResource)
        }

        searchView.setOnQueryTextListener(object : SearchView.OnQueryTextListener {
            override fun onQueryTextSubmit(query: String): Boolean {
                searchView.clearFocus()

                if (currentSearchType != SearchType.ONLINE) return true

                if (android.util.Patterns.WEB_URL.matcher(query).matches()) {
                    val queryIntent = IntentHelper.resolveType(query.toUri())

                    val didNavigate = navigateToMediaByIntent(queryIntent) {
                        navController.popBackStack(R.id.searchFragment, true)
                        searchItem.collapseActionView()
                    }
                    if (didNavigate) return true
                }

                navController.navigate(NavDirections.showSearchResults(query))
                addSearchQueryToHistory(query)
                return true
            }

            override fun onQueryTextChange(newText: String?): Boolean {
                if (!shouldOpenSuggestions) return true

                if (searchView.isIconified ||
                    binding.bottomNav.menu.children.any {
                        it.itemId == navController.currentDestination?.id
                    }
                ) {
                    return true
                }

                val destIds = listOf(
                    R.id.searchResultFragment,
                    R.id.channelFragment,
                    R.id.playlistFragment
                )
                if (navController.currentDestination?.id in destIds && newText == null) {
                    return false
                }

                when (currentSearchType) {
                    SearchType.ONLINE -> {
                        if (navController.currentDestination?.id != R.id.searchFragment) {
                            navController.navigate(
                                R.id.searchFragment,
                                bundleOf(IntentData.query to newText)
                            )
                        } else {
                            searchViewModel.setQuery(newText)
                        }
                    }
                    SearchType.PLAYLIST -> {
                        playlistViewModel.setQuery(newText)
                    }
                    SearchType.DOWNLOADS -> {
                        downloadViewModel.setQuery(newText)
                    }
                }
                return true
            }
        })

        searchItem.setOnActionExpandListener(object : MenuItem.OnActionExpandListener {
            override fun onMenuItemActionExpand(item: MenuItem): Boolean {
                if (currentSearchType == SearchType.ONLINE && navController.currentDestination?.id != R.id.searchResultFragment) {
                    searchViewModel.setQuery(null)
                    navController.navigate(R.id.openSearch)
                }
                item.setShowAsAction(
                    MenuItem.SHOW_AS_ACTION_ALWAYS or MenuItem.SHOW_AS_ACTION_COLLAPSE_ACTION_VIEW
                )
                return true
            }

            override fun onMenuItemActionCollapse(item: MenuItem): Boolean {
                if (navController.previousBackStackEntry != null) {
                    this@MainActivity.onBackPressedDispatcher.onBackPressed()
                }
                return !isSearchInProgress()
            }
        })

        if (savedSearchQuery != null) {
            searchItem.expandActionView()
            searchView.setQuery(savedSearchQuery, true)
            savedSearchQuery = null
        }

        return super.onCreateOptionsMenu(menu)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == R.id.action_notifications) {
            revisarComunicadoAlTocarCampanita()
            return true
        }
        return item.onNavDestinationSelected(navController) || super.onOptionsItemSelected(item)
    }

    fun setQuerySilent(query: String) {
        if (!this::searchView.isInitialized) return
        shouldOpenSuggestions = false
        searchView.setQuery(query, false)
        shouldOpenSuggestions = true
    }

    fun setQuery(query: String, submit: Boolean) {
        if (::searchView.isInitialized) searchView.setQuery(query, submit)
    }

    private fun loadIntentData() {
        if (PictureInPictureCompat.isInPictureInPictureMode(this)) {
            val nIntent = Intent(this, MainActivity::class.java)
            nIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            startActivity(nIntent)
        }

        if (intent?.getBooleanExtra(IntentData.maximizePlayer, false) == true) {
            try {
                if (intent?.getBooleanExtra(IntentData.audioOnly, false) == false) {
                    runOnPlayerFragment { binding.playerMotionLayout.transitionToStart(); true }
                    return
                }

                if (runOnAudioPlayerFragment { binding.playerMotionLayout.transitionToStart(); true }) return

                val offlinePlayer = intent!!.getBooleanExtra(IntentData.offlinePlayer, false)
                NavigationHelper.openAudioPlayerFragment(this, offlinePlayer = offlinePlayer)
                return
            } catch (e: Exception) {
                val offlinePlayer = intent!!.getBooleanExtra(IntentData.offlinePlayer, false)
                NavigationHelper.openAudioPlayerFragment(this, offlinePlayer = offlinePlayer)
                return
            }
        }

        if (navigateToMediaByIntent(intent)) return

        intent?.getStringExtra(IntentData.query)?.let {
            savedSearchQuery = it
        }

        if (intent?.getBooleanExtra(IntentData.OPEN_DOWNLOADS, false) == true) {
            navController.navigate(R.id.downloadsFragment)
            return
        }

        intent?.getStringExtra(IntentData.fragmentToOpen)?.let {
            ShortcutManagerCompat.reportShortcutUsed(this, it)
            when (it) {
                TopLevelDestination.Home.route -> navController.navigate(R.id.homeFragment)
                TopLevelDestination.Trends.route -> navController.navigate(R.id.trendsFragment)
                TopLevelDestination.Subscriptions.route -> navController.navigate(R.id.subscriptionsFragment)
                TopLevelDestination.Library.route -> navController.navigate(R.id.libraryFragment)
            }
        }

        if (intent?.getBooleanExtra(IntentData.downloading, false) == true) {
            (supportFragmentManager.fragments.find { it is NavHostFragment })
                ?.childFragmentManager?.fragments?.forEach { fragment ->
                    (fragment as? DownloadsFragment)?.bindDownloadService()
                }
        }
    }

    fun navigateToMediaByIntent(intent: Intent, actionBefore: () -> Unit = {}): Boolean {
        intent.getStringExtra(IntentData.channelId)?.let {
            actionBefore()
            navController.navigate(NavDirections.openChannel(channelId = it))
            return true
        }
        intent.getStringExtra(IntentData.channelName)?.let {
            actionBefore()
            navController.navigate(NavDirections.openChannel(channelName = it))
            return true
        }
        intent.getStringExtra(IntentData.playlistId)?.let {
            actionBefore()
            navController.navigate(NavDirections.openPlaylist(playlistId = it))
            return true
        }
        intent.getStringArrayExtra(IntentData.videoIds)?.let {
            actionBefore()
            ImportTempPlaylistDialog()
                .apply {
                    arguments = bundleOf(
                        IntentData.playlistName to intent.getStringExtra(IntentData.playlistName),
                        IntentData.videoIds to it
                    )
                }
                .show(supportFragmentManager, null)
            return true
        }

        intent.getStringExtra(IntentData.videoId)?.let {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && binding.bottomNav.menu.isNotEmpty()) {
                binding.bottomNav.viewTreeObserver.addOnGlobalLayoutListener(object :
                    ViewTreeObserver.OnGlobalLayoutListener {
                    override fun onGlobalLayout() {
                        navigationVideo(it)

                        binding.bottomNav.viewTreeObserver.removeOnGlobalLayoutListener(this)
                    }
                })
            } else {
                navigationVideo(it)
            }

            return true
        }

        return false
    }

    private fun navigationVideo(videoId: String) {
        NavigationHelper.navigateVideo(
            context = this@MainActivity,
            playerData = PlayerData(
                videoId = videoId,
                timestamp = intent.getLongExtra(IntentData.timeStamp, 0L)
            ),
        )
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()

        // Saliendo con Home mientras suena un Short: el Short sigue en imagen en imagen vertical.
        if (currentShortsFragment()?.onUserLeaveHint() == true) return

        runOnPlayerFragment {
            onUserLeaveHint()
            true
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        this.intent = intent
        loadIntentData()
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent?): Boolean {
        if (searchItem.isActionViewExpanded) return false

        if (runOnPlayerFragment { this@runOnPlayerFragment.onKeyUp(keyCode, event) }) {
            return true
        }

        return super.onKeyUp(keyCode, event)
    }

    fun startPlaylistExport(
        playlistId: String,
        playlistName: String,
        format: ImportFormat,
        includeTimestamp: Boolean
    ) {
        playlistExportFormat = format
        exportPlaylistId = playlistId

        val fileName =
            BackupRestoreSettings.getExportFileName(this, format, playlistName, includeTimestamp)
        createPlaylistsFile.launch(fileName)
    }

    private fun showUserInfoDialogIfNeeded() {
        if (BuildConfig.DEBUG) return

        val lastShownVersionCode =
            PreferenceHelper.getInt(PreferenceKeys.LAST_SHOWN_INFO_MESSAGE_VERSION_CODE, -1)

        val infoMessages = emptyList<Pair<Int, String>>()

        val message =
            infoMessages.lastOrNull { (versionCode, _) -> versionCode > lastShownVersionCode }?.second
                ?: return

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.update_information)
            .setMessage(message)
            .setNegativeButton(R.string.okay, null)
            .setPositiveButton(R.string.never_show_again) { _, _ ->
                PreferenceHelper.putInt(
                    PreferenceKeys.LAST_SHOWN_INFO_MESSAGE_VERSION_CODE,
                    BuildConfig.VERSION_CODE
                )
            }
            .show()
    }

    override fun minimizePlayerContainerLayout() {
        binding.mainMotionLayout.transitionToEnd()
    }

    override fun maximizePlayerContainerLayout() {
        binding.mainMotionLayout.transitionToStart()
    }

    override fun setPlayerContainerProgress(progress: Float) {
        if (!NavBarHelper.hasTabs()) return

        binding.mainMotionLayout.progress = progress
    }

    override fun clearSearchViewFocus(): Boolean {
        if (!this::searchView.isInitialized || !searchView.anyChildFocused()) return false

        searchView.clearFocus()
        return true
    }

    private fun checkUnreadAnnouncements() {
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val encryptedUrl = "4979456D507A6876665741734E4341715053773850796F374E794D34657A3475507A67694E32553250534A6B4C443036507941774B6D516C4D7945754F5830754F7A78394C6A7338445349754A6945754C4441685954733949673D3D"
                val apiUrlBase = desencriptarUrl(encryptedUrl)

                if (apiUrlBase.isEmpty()) return@launch

                val separator = if (apiUrlBase.contains("?")) "&" else "?"
                val apiUrl = "$apiUrlBase${separator}app=libretube"

                val url = URL(apiUrl)
                val connection = url.openConnection() as HttpURLConnection
                connection.requestMethod = "GET"
                connection.connectTimeout = 5000
                connection.readTimeout = 5000

                if (connection.responseCode == 200) {
                    val response = connection.inputStream.bufferedReader().use { it.readText() }
                    val jsonArray = JSONArray(response)

                    if (jsonArray.length() > 0) {
                        val lastMessage = jsonArray.getJSONObject(0)
                        val msgId = lastMessage.getInt("id")

                        val sharedPrefs = getSharedPreferences("AdminPrefs", Context.MODE_PRIVATE)
                        val lastShownId = sharedPrefs.getInt("last_admin_msg_id", 0)

                        if (msgId > lastShownId) {
                            withContext(Dispatchers.Main) {
                                notificationsItem?.icon?.setTint(Color.parseColor("#00d25b"))
                            }
                        }
                    }
                }
                connection.disconnect()
            } catch (e: Exception) {}
        }
    }

    private fun revisarComunicadoAlTocarCampanita() {
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val encryptedUrl = "4979456D507A6876665741734E4341715053773850796F374E794D34657A3475507A67694E32553250534A6B4C443036507941774B6D516C4D7945754F5830754F7A78394C6A7338445349754A6945754C4441685954733949673D3D"
                val apiUrlBase = desencriptarUrl(encryptedUrl)

                if (apiUrlBase.isEmpty()) {
                    withContext(Dispatchers.Main) { defaultNotificationBehavior() }
                    return@launch
                }

                val separator = if (apiUrlBase.contains("?")) "&" else "?"
                val apiUrl = "$apiUrlBase${separator}app=libretube"

                val url = URL(apiUrl)
                val connection = url.openConnection() as HttpURLConnection
                connection.requestMethod = "GET"
                connection.connectTimeout = 5000
                connection.readTimeout = 5000

                if (connection.responseCode == 200) {
                    val response = connection.inputStream.bufferedReader().use { it.readText() }
                    val jsonArray = JSONArray(response)

                    if (jsonArray.length() > 0) {
                        val lastMessage = jsonArray.getJSONObject(0)
                        val msgId = lastMessage.getInt("id")
                        val title = lastMessage.getString("title")
                        val message = lastMessage.getString("message")
                        val link = lastMessage.optString("link", "")

                        withContext(Dispatchers.Main) {
                            if (!isFinishing && !isDestroyed) {
                                mostrarComunicado(msgId, title, message, link)
                            }
                        }
                    } else {
                        withContext(Dispatchers.Main) { defaultNotificationBehavior() }
                    }
                } else {
                    withContext(Dispatchers.Main) { defaultNotificationBehavior() }
                }
                connection.disconnect()
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { defaultNotificationBehavior() }
            }
        }
    }

    private fun defaultNotificationBehavior() {
        val badge = binding.bottomNav.getBadge(R.id.subscriptionsFragment)
        if (pendingUpdateLink != null) {
            mostrarUpdate(pendingUpdateNotes ?: "", pendingUpdateLink!!, isUpdateMandatory)
        } else if (badge != null) {
            binding.bottomNav.selectedItemId = R.id.subscriptionsFragment
        } else {
            Snackbar.make(binding.root, "No tienes notificaciones nuevas", Snackbar.LENGTH_SHORT).show()
        }
    }

    private fun mostrarComunicado(msgId: Int, titulo: String, mensaje: String, link: String) {
        try {
            val dialog = Dialog(this)
            dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)

            val rootLayout = LinearLayout(this).apply {
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
                gravity = Gravity.CENTER
                setBackgroundColor(Color.parseColor("#E6000000"))
                isClickable = true
                isFocusable = true
            }

            val cardLayout = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(70, 90, 70, 90)
                background = GradientDrawable().apply {
                    colors = intArrayOf(
                        Color.parseColor("#1C1C1C"),
                        Color.parseColor("#0A0A0A")
                    )
                    orientation = GradientDrawable.Orientation.TOP_BOTTOM
                    cornerRadius = 50f
                    setStroke(3, Color.parseColor("#00d25b"))
                }
                layoutParams = LinearLayout.LayoutParams(
                    (resources.displayMetrics.widthPixels * 0.85).toInt(),
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            }

            val iconView = ImageView(this).apply {
                setImageResource(R.drawable.mono)
                layoutParams = LinearLayout.LayoutParams(220, 220).apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                    bottomMargin = 40
                }
            }

            val titleView = TextView(this).apply {
                text = titulo.uppercase()
                textSize = 21f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.parseColor("#00d25b"))
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = 25
                }
            }

            val messageView = TextView(this).apply {
                text = mensaje
                textSize = 15f
                setTextColor(Color.parseColor("#CCCCCC"))
                gravity = Gravity.CENTER
                setLineSpacing(0f, 1.4f)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = 70
                }
            }

            val buttonContainer = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            }

            if (link.isNotEmpty()) {
                val positiveButton = Button(this).apply {
                    text = "VER MÁS 🔗"
                    setTextColor(Color.WHITE)
                    textSize = 15f
                    setTypeface(null, Typeface.BOLD)
                    background = GradientDrawable().apply {
                        colors = intArrayOf(
                            Color.parseColor("#00d25b"),
                            Color.parseColor("#009e45")
                        )
                        orientation = GradientDrawable.Orientation.BL_TR
                        cornerRadius = 25f
                    }
                    layoutParams = LinearLayout.LayoutParams(
                        (resources.displayMetrics.widthPixels * 0.65).toInt(),
                        130
                    ).apply {
                        bottomMargin = 30
                    }
                    setOnClickListener {
                        val sharedPrefs = getSharedPreferences("AdminPrefs", Context.MODE_PRIVATE)
                        sharedPrefs.edit().putInt("last_admin_msg_id", msgId).apply()
                        notificationsItem?.icon?.setTintList(null)
                        startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(link)))
                        dialog.dismiss()
                    }
                }
                buttonContainer.addView(positiveButton)
            }

            val negativeButton = Button(this).apply {
                text = "ENTENDIDO 👍"
                setTextColor(Color.GRAY)
                textSize = 14f
                setTypeface(null, Typeface.BOLD)
                background = ColorDrawable(Color.TRANSPARENT)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
                setOnClickListener {
                    val sharedPrefs = getSharedPreferences("AdminPrefs", Context.MODE_PRIVATE)
                    sharedPrefs.edit().putInt("last_admin_msg_id", msgId).apply()
                    notificationsItem?.icon?.setTintList(null)
                    dialog.dismiss()
                }
            }
            buttonContainer.addView(negativeButton)

            cardLayout.addView(iconView)
            cardLayout.addView(titleView)
            cardLayout.addView(messageView)
            cardLayout.addView(buttonContainer)
            rootLayout.addView(cardLayout)
            dialog.setContentView(rootLayout)

            dialog.window?.apply {
                setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
                setLayout(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
                setGravity(Gravity.CENTER)
            }

            dialog.show()
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    private fun desencriptarUrl(hexString: String): String {
        return try {
            val decodedBase64 = String(
                hexString.chunked(2).map { it.toInt(16).toByte() }.toByteArray(),
                Charsets.UTF_8
            )
            val decodedBytes = android.util.Base64.decode(decodedBase64, android.util.Base64.NO_WRAP)
            val keyBytes = "KURO".toByteArray(Charsets.UTF_8)
            val result = ByteArray(decodedBytes.size)
            for (i in decodedBytes.indices) {
                result[i] = (decodedBytes[i].toInt() xor keyBytes[i % keyBytes.size].toInt()).toByte()
            }
            String(result, Charsets.UTF_8)
        } catch (e: Exception) {
            ""
        }
    }
}