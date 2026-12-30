import com.android.build.api.artifact.SingleArtifact
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property

plugins {
    // AGP 9 brings its own Kotlin support, so the standalone
    // org.jetbrains.kotlin.android plugin must NOT be applied here.
    alias(libs.plugins.androidApplication)
    alias(libs.plugins.composeCompiler)
}

/** The four Gradle properties that locate and open the upload key. */
class UploadKey(
    val storeFile: String?,
    val storePassword: String?,
    val keyAlias: String?,
    val keyPassword: String?,
) {
    /** Names of the properties that are not set. Never the values. */
    val missing: List<String> = listOfNotNull(
        PROP_STORE_FILE.takeIf { storeFile.isNullOrBlank() },
        PROP_STORE_PASSWORD.takeIf { storePassword.isNullOrEmpty() },
        PROP_KEY_ALIAS.takeIf { keyAlias.isNullOrBlank() },
        PROP_KEY_PASSWORD.takeIf { keyPassword.isNullOrEmpty() },
    )
    val isComplete: Boolean get() = missing.isEmpty()

    companion object {
        const val PROP_STORE_FILE = "vault.upload.storeFile"
        const val PROP_STORE_PASSWORD = "vault.upload.storePassword"
        const val PROP_KEY_ALIAS = "vault.upload.keyAlias"
        const val PROP_KEY_PASSWORD = "vault.upload.keyPassword"
    }
}

/**
 * P13.1 (CLAUDE.md rule 4, exception approved by Owner 2026-12-05): `-Pvault.allowScreenshots=true` leaves the
 * debug build's windows and previews capturable. Only the debug build type reads it; release is hard-coded false
 * and any build that has a release task in its graph fails while the property is set.
 */
val allowScreenshots: Boolean = providers.gradleProperty("vault.allowScreenshots").orNull == "true"
if (providers.gradleProperty("vault.allowScreenshots").isPresent) {
    gradle.taskGraph.whenReady {
        val release = allTasks.filter { it.name.contains("Release", ignoreCase = true) }.map { it.path }
        if (release.isNotEmpty()) {
            throw GradleException(
                "vault.allowScreenshots must never be set for a release build (CLAUDE.md rule 4). " +
                    "Remove -Pvault.allowScreenshots; release tasks in this build: ${release.take(3).joinToString()}",
            )
        }
    }
}

/** P36.15: the debug build made for trying the new design on a phone (see buildTypes below). */
val newLook: Boolean = providers.gradleProperty("vault.debugIdSuffix").orNull == ".newlook"

val uploadKey = UploadKey(
    storeFile = providers.gradleProperty(UploadKey.PROP_STORE_FILE).orNull,
    storePassword = providers.gradleProperty(UploadKey.PROP_STORE_PASSWORD).orNull,
    keyAlias = providers.gradleProperty(UploadKey.PROP_KEY_ALIAS).orNull,
    keyPassword = providers.gradleProperty(UploadKey.PROP_KEY_PASSWORD).orNull,
)

android {
    namespace = "com.cairnlabs.core"
    compileSdk = libs.versions.compileSdk.get().toInt()

    defaultConfig {
        // The id phones and Play see. Neutral on purpose (2026-11-19): it names neither the vault nor its
        // developer. The Kotlin packages and this namespace stay com.cairnlabs.core.*.
        applicationId = "com.cairnlabs.app"
        minSdk = libs.versions.minSdk.get().toInt()
        targetSdk = libs.versions.targetSdk.get().toInt()
        // Raise versionCode by 1 for every upload to Play; docs/RELEASE.md keeps
        // the log of which code went to which track.
        versionCode = 2
        versionName = "0.2.0"

        ndk {
            // The only ABIs Android still runs. JNA ships libjnidispatch.so for
            // mips, mips64 and armeabi as well, none of which can occur at
            // minSdk 26; without this they are packaged and never used.
            abiFilters += setOf("armeabi-v7a", "arm64-v8a", "x86", "x86_64")
        }
    }

    // The upload key (P8.1). Its path and passwords live in the owner's
    // user-level ~/.gradle/gradle.properties, never in this repository; see
    // docs/RELEASE.md. Without them, release builds stay unsigned so `check`
    // and CI still work, and `bundleRelease` refuses to run.
    if (uploadKey.isComplete) {
        signingConfigs {
            create("upload") {
                storeFile = file(uploadKey.storeFile!!)
                storePassword = uploadKey.storePassword
                keyAlias = uploadKey.keyAlias
                keyPassword = uploadKey.keyPassword
            }
        }
    }

    buildTypes {
        debug {
            // P13.1: `-Pvault.allowScreenshots=true` (with `-Pvault.debugIdSuffix=.test`) builds a debug app whose windows
            // and previews can be captured, for adb screenshots. Release below is hard-coded false.
            buildConfigField("boolean", "ALLOW_SCREENSHOTS", allowScreenshots.toString())
            // P11.4: `-Pvault.debugIdSuffix=.test` installs a debug build beside the release app on a phone,
            // as "Cairn test", without touching its vault. Without it the debug id is unchanged.
            providers.gradleProperty("vault.debugIdSuffix").orNull?.let { applicationIdSuffix = it }
            // P36.15: `-Pvault.debugIdSuffix=.newlook` is Owner's try-out of the new design, beside "Cairn test": its own
            // name (src/newlook), and not debuggable, since a debuggable app stutters and movement is what is being judged.
            if (newLook) isDebuggable = false
        }
        release {
            // P13.1: never capturable. Not read from any property; the task graph check below refuses the property too.
            buildConfigField("boolean", "ALLOW_SCREENSHOTS", "false")
            if (uploadKey.isComplete) signingConfig = signingConfigs.getByName("upload")
            // R8. Release builds are minified and have android.util.Log stripped
            // by androidApp/proguard-rules.pro.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }

    if (newLook) sourceSets.getByName("debug").res.setSrcDirs(listOf("src/newlook/res"))

    buildFeatures {
        compose = true
        buildConfig = true
    }

    testOptions {
        unitTests {
            // Required by AGP 9's Compose Preview support, which otherwise cannot
            // resolve layout XML and theme attributes and fails task creation.
            // Also what Robolectric needs, which P1.3 weighs for the crypto tests.
            isIncludeAndroidResources = true
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

/**
 * Fails the build if a forbidden permission reaches the MERGED manifest.
 *
 * The merged manifest is the one that matters: the app's own manifest declares no
 * permissions, but any library in the graph can contribute one, and Play Billing
 * in Phase 11 is expected to try to add INTERNET. Checking the source manifest
 * would catch nothing.
 */
abstract class VerifyManifestPermissions : DefaultTask() {

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val mergedManifest: RegularFileProperty

    /** Regexes, each matched against a whole permission name. */
    @get:Input
    abstract val forbidden: ListProperty<String>

    @get:OutputFile
    abstract val report: RegularFileProperty

    @TaskAction
    fun verify() {
        val manifest = mergedManifest.get().asFile
        val declared = Regex("""<uses-permission(?:-sdk-23)?\b[^>]*android:name\s*=\s*"([^"]+)"""")
            .findAll(manifest.readText())
            .map { it.groupValues[1] }
            .distinct()
            .sorted()
            .toList()

        val patterns = forbidden.get().map(::Regex)
        val violations = declared.filter { name -> patterns.any { it.matches(name) } }

        val out = report.get().asFile
        out.parentFile.mkdirs()
        out.writeText(
            buildString {
                appendLine("merged manifest : ${manifest.absolutePath}")
                appendLine("declared        : ${declared.size} permission(s)")
                declared.forEach { appendLine("  $it") }
                if (violations.isNotEmpty()) {
                    appendLine("FORBIDDEN:")
                    violations.forEach { appendLine("  $it") }
                }
            },
        )

        if (violations.isNotEmpty()) {
            throw GradleException(
                buildString {
                    appendLine("Forbidden permission(s) in the merged manifest:")
                    violations.forEach { appendLine("  - $it") }
                    appendLine()
                    appendLine("CLAUDE.md security rule 3 forbids READ_MEDIA_*, external storage and")
                    appendLine("media-location permissions and the advertising id (INTERNET is allowed for")
                    appendLine("Drive backup and model downloads, rule 3). If a library contributed it,")
                    appendLine("strip it with tools:node=\"remove\" in androidApp's AndroidManifest.xml")
                    appendLine("and confirm the library still works without it.")
                    appendLine()
                    appendLine("Full permission list: ${out.absolutePath}")
                },
            )
        }

        logger.lifecycle(
            "Manifest permission check passed for ${manifest.parentFile.name}: " +
                "${declared.size} declared, none forbidden.",
        )
    }
}

/**
 * Fails the build if any source file other than the Drive transport and the model
 * downloader's touches the network (CLAUDE.md rule 3: the app may use the internet
 * for Google Drive backup, decided 2026-11-17, and to download the Smart features'
 * model files, decided by Owner 2026-12-25; only those two may open a connection).
 *
 * It scans every `.kt` file under `shared/src/<target>Main/` and `androidApp/src/main/`
 * (test sources are not shipped, so they are not scanned) for the names that
 * open a connection. The only files allowed to match are, by their exact paths,
 * `shared/src/androidMain/kotlin/com/cairnlabs/core/backup/drive/net/UrlConnectionTransport.kt` and
 * `shared/src/androidMain/kotlin/com/cairnlabs/core/smart/ModelHttp.kt`.
 */
abstract class VerifyNetworkUse : DefaultTask() {

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sources: ConfigurableFileCollection

    @get:Internal
    abstract val root: DirectoryProperty

    /** Regexes, each searched for in every line. */
    @get:Input
    abstract val patterns: ListProperty<String>

    /** The only files allowed to match: each one's whole path relative to the project root, with `/` separators. Exactly two. */
    @get:Input
    abstract val allowedPaths: ListProperty<String>

    @get:OutputFile
    abstract val report: RegularFileProperty

    @TaskAction
    fun verify() {
        val regexes = patterns.get().map(::Regex)
        val base = root.get().asFile.toPath()
        val allowed = allowedPaths.get()
        if (allowed.size != 2 || allowed.toSet().size != 2) throw GradleException("The network check allows exactly two files (the Drive transport and the model downloader's), not $allowed.")
        val scanned = sources.files.filter { it.isFile && (it.extension == "kt" || it.extension == "java") }.sortedBy { it.path }
        val violations = mutableListOf<String>()
        val allowedHits = HashMap<String, Int>()
        for (file in scanned) {
            val relative = base.relativize(file.toPath()).toString().replace('\\', '/')
            file.useLines { lines ->
                lines.forEachIndexed { index, line ->
                    val hit = regexes.firstOrNull { it.containsMatchIn(line) } ?: return@forEachIndexed
                    if (relative in allowed) {
                        allowedHits[relative] = (allowedHits[relative] ?: 0) + 1
                    } else {
                        violations += "$relative:${index + 1}: matches ${hit.pattern}"
                    }
                }
            }
        }

        val out = report.get().asFile
        out.parentFile.mkdirs()
        out.writeText(
            buildString {
                appendLine("scanned         : ${scanned.size} file(s)")
                for (a in allowed) appendLine("allowed file    : $a (${allowedHits[a] ?: 0} matching line(s))")
                if (violations.isEmpty()) appendLine("violations      : none") else {
                    appendLine("VIOLATIONS:")
                    violations.forEach { appendLine("  $it") }
                }
            },
        )

        if (violations.isNotEmpty()) {
            throw GradleException(
                buildString {
                    appendLine("Network use outside the Drive transport and the model downloader:")
                    violations.forEach { appendLine("  - $it") }
                    appendLine()
                    appendLine("CLAUDE.md security rule 3: the app may use the internet only for Google Drive")
                    appendLine("backup and to download Smart features' model files, and only the Drive client")
                    appendLine("and the model downloader may open a connection. Only")
                    allowed.forEach { appendLine("  $it") }
                    appendLine("may use java.net, sockets, web views or an HTTP library.")
                    appendLine("Do not add a file to the allow-list; send the request through DriveHttp or ModelDownloader.")
                    appendLine()
                    appendLine("Report: ${out.absolutePath}")
                },
            )
        }
        logger.lifecycle("Network use check passed: ${scanned.size} files scanned, only the Drive transport and the model downloader open connections.")
    }
}

/**
 * Stops `bundleRelease` unless the upload key is configured (P8.1).
 *
 * Play rejects an unsigned bundle anyway, but only after the upload; this says
 * what is missing at build time. It reports property NAMES only: the values
 * include passwords and must never reach a log or an exception message.
 */
abstract class VerifyUploadKey : DefaultTask() {

    @get:Input
    abstract val missingProperties: ListProperty<String>

    /** Absolute path of the keystore, or "" when its property is unset. */
    @get:Input
    abstract val storePath: Property<String>

    @TaskAction
    fun verify() {
        val missing = missingProperties.get()
        if (missing.isNotEmpty()) {
            throw GradleException(
                buildString {
                    appendLine("The release bundle must be signed with the upload key, and these")
                    appendLine("Gradle properties are not set:")
                    missing.forEach { appendLine("  - $it") }
                    appendLine()
                    appendLine("Put them in your user-level ~/.gradle/gradle.properties, never in")
                    appendLine("this repository. docs/RELEASE.md says how.")
                },
            )
        }
        val store = File(storePath.get())
        if (!store.isFile) {
            throw GradleException("The upload keystore named by ${UploadKey.PROP_STORE_FILE} does not exist: $store")
        }
        if (store.name.equals("debug.keystore", ignoreCase = true)) {
            throw GradleException("${UploadKey.PROP_STORE_FILE} points at the debug keystore; Play needs the upload key.")
        }
        logger.lifecycle("Upload key configured: ${store.name}")
    }
}

/**
 * Fails the build if the MERGED manifest is not the disguise's shape (P15.4, plan D7): exactly four
 * `<activity-alias>` entries, named [aliasNames], the first (the app's own) enabled and the rest not;
 * each exported, with a label, an icon, the LAUNCHER filter and the SEND and SEND_MULTIPLE filters for any type, and
 * a target that is an `<activity>` of the manifest; and **no activity at all** (the app's own or a library's)
 * with a MAIN or LAUNCHER filter, nor the target with a share filter. A second launcher entry or an enabled
 * disguise would show two icons, or show the app's own after a switch.
 *
 * The merged manifest is checked, not the source: a library can add an activity or a filter.
 */
abstract class VerifyDisguiseManifest : DefaultTask() {

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val mergedManifest: RegularFileProperty

    /** The alias names; the first is the only one enabled at install. */
    @get:Input
    abstract val aliasNames: ListProperty<String>

    @get:OutputFile
    abstract val report: RegularFileProperty

    @TaskAction
    fun verify() {
        val android = "http://schemas.android.com/apk/res/android"
        val factory = javax.xml.parsers.DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        val root = factory.newDocumentBuilder().parse(mergedManifest.get().asFile).documentElement

        fun org.w3c.dom.Element.attr(name: String): String? = getAttributeNS(android, name).takeIf { it.isNotEmpty() }
        fun org.w3c.dom.Element.kids(tag: String): List<org.w3c.dom.Element> =
            (0 until childNodes.length).map { childNodes.item(it) }.filterIsInstance<org.w3c.dom.Element>().filter { it.tagName == tag }
        fun org.w3c.dom.Element.filters() = kids("intent-filter").map { f ->
            Triple(
                f.kids("action").mapNotNull { it.attr("name") }.toSet(),
                f.kids("category").mapNotNull { it.attr("name") }.toSet(),
                f.kids("data").mapNotNull { it.attr("mimeType") }.toSet(),
            )
        }

        val application = root.kids("application").single()
        val activities = application.kids("activity")
        val aliases = application.kids("activity-alias")
        val problems = mutableListOf<String>()
        val expected = aliasNames.get()

        // The merger lists the aliases in reverse; only the set of names matters.
        if (aliases.map { it.attr("name") }.toSet() != expected.toSet() || aliases.size != expected.size) {
            problems += "activity-alias names are ${aliases.map { it.attr("name") }}, expected exactly $expected"
        }
        val enabled = aliases.filter { it.attr("enabled") != "false" }.map { it.attr("name") }
        if (enabled != listOf(expected.first())) problems += "enabled aliases are $enabled, expected only ${expected.first()}"

        for (a in aliases) {
            val name = a.attr("name")
            if (a.attr("exported") != "true") problems += "$name is not exported"
            if (a.attr("label").isNullOrBlank()) problems += "$name has no label"
            if (a.attr("icon").isNullOrBlank()) problems += "$name has no icon"
            val target = a.attr("targetActivity")
            if (target == null || activities.none { it.attr("name") == target }) problems += "$name targets '$target', which is not an activity of the manifest"
            val filters = a.filters()
            if (filters.none { (acts, cats, _) -> "android.intent.action.MAIN" in acts && "android.intent.category.LAUNCHER" in cats }) {
                problems += "$name has no MAIN/LAUNCHER filter"
            }
            for (action in listOf("android.intent.action.SEND", "android.intent.action.SEND_MULTIPLE")) {
                if (filters.none { (acts, _, types) -> action in acts && "*/*" in types }) problems += "$name has no $action filter for */*"
            }
        }

        // The platform's parser resolves an alias's target only among activities it has already read: an alias before its
        // target does not install (review m1).
        val children = (0 until application.childNodes.length).map { application.childNodes.item(it) }
        for (a in aliases) {
            val target = a.attr("targetActivity")
            val targetAt = children.indexOfFirst { it is org.w3c.dom.Element && it.tagName == "activity" && it.attr("name") == target }
            if (targetAt >= 0 && children.indexOf(a) < targetAt) problems += "${a.attr("name")} comes before its target activity $target"
        }

        val targets = aliases.mapNotNull { it.attr("targetActivity") }.toSet()
        for (activity in activities) {
            val name = activity.attr("name")
            for ((acts, cats, _) in activity.filters()) {
                if ("android.intent.category.LAUNCHER" in cats || "android.intent.category.LEANBACK_LAUNCHER" in cats) problems += "activity $name has a LAUNCHER filter"
                if (name in targets && ("android.intent.action.MAIN" in acts || "android.intent.action.SEND" in acts || "android.intent.action.SEND_MULTIPLE" in acts)) {
                    problems += "activity $name (the aliases' target) has its own MAIN or share filter"
                }
            }
        }

        val out = report.get().asFile
        out.parentFile.mkdirs()
        out.writeText(
            buildString {
                appendLine("merged manifest : ${mergedManifest.get().asFile.absolutePath}")
                appendLine("aliases         : ${aliases.map { it.attr("name") }}")
                appendLine("enabled         : $enabled")
                appendLine("activities      : ${activities.map { it.attr("name") }}")
                if (problems.isEmpty()) appendLine("problems        : none") else problems.forEach { appendLine("PROBLEM: $it") }
            },
        )
        if (problems.isNotEmpty()) {
            throw GradleException(
                buildString {
                    appendLine("The merged manifest is not the disguise's shape (P15.4, plan D7):")
                    problems.forEach { appendLine("  - $it") }
                    appendLine()
                    appendLine("Report: ${out.absolutePath}")
                },
            )
        }
        logger.lifecycle("Disguise manifest check passed for ${mergedManifest.get().asFile.parentFile.name}: ${aliases.size} aliases, only ${enabled.single()} enabled, no launcher filter on any activity.")
    }
}

/**
 * Fails the build if the MERGED manifest lets the locked camera (P17.2, plan E1) be more than it may: the activity
 * [lockedCamera] must exist, **not exported** and with **no intent filter** (only the app's own tile and shortcut
 * start it), shown over the lock screen, out of recents, in a task of its own (an affinity that is not the
 * app's), and not resizeable. When [tileService] is set, that Quick Settings tile service must be **disabled at
 * install** (the switch "Camera while locked" enables it), guarded by BIND_QUICK_SETTINGS_TILE, with only the
 * QS_TILE filter.
 */
abstract class VerifyLockedCameraManifest : DefaultTask() {

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val mergedManifest: RegularFileProperty

    @get:Input
    abstract val lockedCamera: Property<String>

    @get:Input
    @get:Optional
    abstract val tileService: Property<String>

    @get:OutputFile
    abstract val report: RegularFileProperty

    @TaskAction
    fun verify() {
        val android = "http://schemas.android.com/apk/res/android"
        val factory = javax.xml.parsers.DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        val root = factory.newDocumentBuilder().parse(mergedManifest.get().asFile).documentElement

        fun org.w3c.dom.Element.attr(name: String): String? = getAttributeNS(android, name).takeIf { it.isNotEmpty() }
        fun org.w3c.dom.Element.kids(tag: String): List<org.w3c.dom.Element> =
            (0 until childNodes.length).map { childNodes.item(it) }.filterIsInstance<org.w3c.dom.Element>().filter { it.tagName == tag }

        val pkg = root.getAttribute("package")
        val application = root.kids("application").single()
        val problems = mutableListOf<String>()

        val name = lockedCamera.get()
        val camera = application.kids("activity").filter { it.attr("name") == name }
        if (camera.size != 1) {
            problems += "expected one activity $name, found ${camera.size}"
        } else {
            val a = camera.single()
            if (a.attr("exported") != "false") problems += "$name must not be exported"
            if (a.kids("intent-filter").isNotEmpty()) problems += "$name must have no intent filter"
            if (a.attr("showWhenLocked") != "true") problems += "$name must show over the lock screen"
            if (a.attr("excludeFromRecents") != "true") problems += "$name must be out of recents"
            val affinity = a.attr("taskAffinity")
            if (affinity.isNullOrBlank() || affinity == pkg) problems += "$name must have a task affinity of its own (has '$affinity')"
            if (a.attr("resizeableActivity") != "false") problems += "$name must not be resizeable"
            // Review M6: never a standard activity that could join another task.
            if (a.attr("launchMode") !in setOf("singleTask", "singleInstance")) problems += "$name must be singleTask or singleInstance"
        }
        if (application.kids("activity-alias").any { it.attr("targetActivity") == name }) problems += "no alias may target $name"

        val tile = tileService.orNull
        if (tile != null) {
            val services = application.kids("service").filter { it.attr("name") == tile }
            if (services.size != 1) {
                problems += "expected one service $tile, found ${services.size}"
            } else {
                val s = services.single()
                if (s.attr("enabled") != "false") problems += "$tile must be disabled at install (the switch enables it)"
                if (s.attr("exported") != "true") problems += "$tile must be exported, for the system's Quick Settings"
                if (s.attr("permission") != "android.permission.BIND_QUICK_SETTINGS_TILE") problems += "$tile must need BIND_QUICK_SETTINGS_TILE"
                val actions = s.kids("intent-filter").flatMap { f -> f.kids("action").mapNotNull { it.attr("name") } }
                if (actions != listOf("android.service.quicksettings.action.QS_TILE")) problems += "$tile filters are $actions, expected only QS_TILE"
            }
        }

        val out = report.get().asFile
        out.parentFile.mkdirs()
        out.writeText(
            buildString {
                appendLine("merged manifest : ${mergedManifest.get().asFile.absolutePath}")
                appendLine("locked camera   : $name")
                appendLine("tile service    : ${tile ?: "(not checked)"}")
                if (problems.isEmpty()) appendLine("problems        : none") else problems.forEach { appendLine("PROBLEM: $it") }
            },
        )
        if (problems.isNotEmpty()) {
            throw GradleException(
                buildString {
                    appendLine("The merged manifest lets the locked camera be more than it may (P17.2):")
                    problems.forEach { appendLine("  - $it") }
                    appendLine()
                    appendLine("Report: ${out.absolutePath}")
                },
            )
        }
        logger.lifecycle("Locked camera manifest check passed for ${mergedManifest.get().asFile.parentFile.name}.")
    }
}

/**
 * Fails if ONNX Runtime's telemetry provider is in the MERGED manifest (P34.3, rule 3; Owner 2026-12-17,
 * "A: switch it off"). onnxruntime-android declares `ai.onnxruntime.TelemetryInitializer`, a ContentProvider that
 * starts Microsoft's telemetry client at every launch; androidApp's manifest removes it with tools:node="remove".
 * Every element's attributes are read (not comments), so a provider brought back by any library or by an edit fails.
 */
abstract class VerifyNoOrtTelemetry : DefaultTask() {

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val mergedManifest: RegularFileProperty

    @get:Input
    abstract val forbidden: ListProperty<String>

    @get:OutputFile
    abstract val report: RegularFileProperty

    @TaskAction
    fun verify() {
        val manifest = mergedManifest.get().asFile
        val factory = javax.xml.parsers.DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        val root = factory.newDocumentBuilder().parse(manifest).documentElement
        val hits = mutableListOf<String>()
        fun walk(e: org.w3c.dom.Element) {
            val attrs = e.attributes
            for (i in 0 until attrs.length) {
                val a = attrs.item(i)
                if (forbidden.get().any { a.nodeValue.contains(it) }) hits += "<${e.tagName}> ${a.nodeName}=\"${a.nodeValue}\""
            }
            val kids = e.childNodes
            for (i in 0 until kids.length) (kids.item(i) as? org.w3c.dom.Element)?.let(::walk)
        }
        walk(root)
        val out = report.get().asFile
        out.parentFile.mkdirs()
        out.writeText(
            buildString {
                appendLine("merged manifest : ${manifest.absolutePath}")
                appendLine("looked for      : ${forbidden.get()}")
                if (hits.isEmpty()) appendLine("found           : none") else hits.forEach { appendLine("FOUND: $it") }
            },
        )
        if (hits.isNotEmpty()) {
            throw GradleException(
                buildString {
                    appendLine("ONNX Runtime's telemetry provider is in the merged manifest (rule 3, P34.3):")
                    hits.forEach { appendLine("  - $it") }
                    appendLine()
                    appendLine("Remove it in androidApp's AndroidManifest.xml with tools:node=\"remove\" (Owner 2026-12-17).")
                    appendLine("Report: ${out.absolutePath}")
                },
            )
        }
        logger.lifecycle("ONNX Runtime telemetry manifest check passed for ${manifest.parentFile.name}.")
    }
}

/**
 * Fails if a telemetry library reaches a variant's runtime classpath (P11.1a, rule 3).
 *
 * [VerifyNetworkUse] reads only our sources, so it cannot see a library that opens its own connection.
 * Play Billing 9 depends on Google's datatransport, whose CCT backend posts the library's usage logs over
 * HTTP from the app's process. Rule 3's second exception (Owner 2026-12-02) allows that for billing alone,
 * so datatransport may be on the classpath only through billing: it fails if any other dependency brings it,
 * and if the usual analytics and crash SDKs come in through anything.
 */
abstract class VerifyNoTelemetry : DefaultTask() {

    /** "group:name:version" of every module on the runtime classpath. */
    @get:Input
    abstract val components: ListProperty<String>

    /** The same, walking the graph without entering Play Billing's own dependencies. */
    @get:Input
    abstract val componentsOutsideBilling: ListProperty<String>

    /** Regexes, each matched against "group:name"; forbidden everywhere. */
    @get:Input
    abstract val forbidden: ListProperty<String>

    /** Regexes forbidden unless only Play Billing brings them. */
    @get:Input
    abstract val billingOnly: ListProperty<String>

    @get:Input
    abstract val variantName: Property<String>

    @TaskAction
    fun verify() {
        fun List<String>.hits(rules: List<String>): List<String> {
            val rx = rules.map { Regex(it) }
            return filter { c -> rx.any { it.containsMatchIn(c.substringBeforeLast(':')) } }
        }
        val hits = components.get().hits(forbidden.get()) +
            componentsOutsideBilling.get().hits(billingOnly.get()).map { "$it (not through Play Billing)" }
        if (hits.isNotEmpty()) {
            throw GradleException(
                buildString {
                    appendLine("Telemetry on the ${variantName.get()} runtime classpath (CLAUDE.md rule 3):")
                    hits.sorted().forEach { appendLine("  - $it") }
                    appendLine("Only Play Billing may bring its own logger (datatransport). Exclude it from the dependency that brings it.")
                },
            )
        }
        logger.lifecycle("No telemetry library on the ${variantName.get()} runtime classpath beyond Play Billing's own logger.")
    }
}

/**
 * Fails if the release build's R8 map names the debug build's pretend Play (P11.4). The fake lives in
 * `src/debug` and in the tests, so a release holding it means someone moved it or pointed the release at it.
 * The map lists every class kept, and the source file of every inlined method.
 */
abstract class VerifyNoFakeStore : DefaultTask() {

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val mapping: RegularFileProperty

    @get:Input
    abstract val forbidden: ListProperty<String>

    @TaskAction
    fun verify() {
        val names = forbidden.get()
        val found = mutableSetOf<String>()
        mapping.get().asFile.useLines { lines ->
            lines.forEach { line -> names.filter { it in line }.forEach { found.add(it) } }
        }
        if (found.isNotEmpty()) {
            throw GradleException("The release build holds the pretend store (P11.4): ${found.sorted()}")
        }
        logger.lifecycle("No pretend store in the release build: its R8 map names none of $names.")
    }
}

val forbiddenTelemetry = listOf(
    // P12-5: every Firebase artifact and the other ad, crash and analytics SDKs rule 3 forbids.
    // Except firebase-encoders*: datatransport (Play Billing's logger) bundles them; see billingOnlyTelemetry.
    """^com\.google\.firebase:(?!firebase-encoders)""",
    """^com\.google\.android\.gms:play-services-measurement""",
    """^com\.google\.android\.gms:play-services-ads""",
    """^io\.sentry""",
    """^com\.bugsnag""",
    """^com\.appsflyer""",
    """^com\.adjust""",
    """^com\.facebook\.android""",
    """^com\.microsoft\.appcenter""",
    """^com\.datadoghq""",
    // P34.3: no ML Kit and no Play services scanner; the doc scanner is Cairn's own engine (rule 3).
    """^com\.google\.mlkit""",
    """^com\.google\.android\.gms:play-services-mlkit""",
)

/** Allowed only as Play Billing's own usage logger (rule 3, second exception). */
val billingOnlyTelemetry = listOf(
    """^com\.google\.android\.datatransport:""",
    // datatransport's own JSON and proto encoders (Firebase-named): billing-only, like datatransport itself.
    """^com\.google\.firebase:firebase-encoders""",
)

val forbiddenPermissions = listOf(
    """android\.permission\.READ_MEDIA_.*""",
    """android\.permission\.READ_EXTERNAL_STORAGE""",
    """android\.permission\.WRITE_EXTERNAL_STORAGE""",
    """android\.permission\.MANAGE_EXTERNAL_STORAGE""",
    """android\.permission\.ACCESS_MEDIA_LOCATION""",
    // The advertising id: Play services can add it to the merged manifest; this app has no ads or analytics (P10.8).
    """com\.google\.android\.gms\.permission\.AD_ID""",
    // ACCESS_NETWORK_STATE and WAKE_LOCK: allowed from P10.7 for WorkManager (background backup), approved 2026-11-17.
    // INTERNET: allowed from P10.8 for Drive backup (CLAUDE.md rule 3, decided 2026-11-17) and, since 2026-12-25, the
    // Smart features' model downloads; the verifyNetworkUse task below keeps every other source file off the network.
)

androidComponents {
    beforeVariants { variantBuilder ->
        @Suppress("DEPRECATION")
        (variantBuilder as? com.android.build.api.variant.HasUnitTestBuilder)
            ?.enableUnitTest = true
    }

    onVariants { variant ->
        val suffix = variant.name.replaceFirstChar { it.uppercaseChar() }
        // Smart features' models are not in the app (Owner 2026-12-25): each is downloaded once when its feature is
        // turned on (shared/.../smart/ModelList.kt), so no model file is joined or packed here.
        val verify = tasks.register<VerifyManifestPermissions>("verify${suffix}ManifestPermissions") {
            group = "verification"
            description = "Fails if the merged $suffix manifest declares a forbidden permission."
            mergedManifest.set(variant.artifacts.get(SingleArtifact.MERGED_MANIFEST))
            forbidden.set(forbiddenPermissions)
            report.set(layout.buildDirectory.file("reports/permissions/${variant.name}.txt"))
        }
        // Nothing can be assembled or bundled without passing the check. The
        // bundle does not go through assemble, so it is hooked separately
        // (P8.1). Matched lazily: AGP has not registered these tasks yet at
        // onVariants time.
        // P15.4: the merged manifest has the disguise's shape (four aliases, one enabled, no launcher filter on an activity).
        val verifyDisguise = tasks.register<VerifyDisguiseManifest>("verify${suffix}ManifestDisguise") {
            group = "verification"
            description = "Fails if the merged $suffix manifest is not the disguise's shape (four activity-aliases, one enabled, no launcher filter on an activity)."
            mergedManifest.set(variant.artifacts.get(SingleArtifact.MERGED_MANIFEST))
            aliasNames.set(
                listOf(
                    "app.fl.alias.Default",
                    "app.fl.alias.Notes",
                    "app.fl.alias.Tools",
                    "app.fl.alias.Files",
                ),
            )
            report.set(layout.buildDirectory.file("reports/disguise/${variant.name}.txt"))
        }
        // P17.2: the locked camera is reachable only from the app's own tile and shortcut.
        val verifyLockedCamera = tasks.register<VerifyLockedCameraManifest>("verify${suffix}ManifestLockedCamera") {
            group = "verification"
            description = "Fails if the merged $suffix manifest lets the locked camera be exported, filtered, in recents or in the vault's task."
            mergedManifest.set(variant.artifacts.get(SingleArtifact.MERGED_MANIFEST))
            lockedCamera.set("app.fl.Capture")
            tileService.set("app.fl.CaptureTile")
            report.set(layout.buildDirectory.file("reports/locked-camera/${variant.name}.txt"))
        }
        // P23.3: the locked scanner has the locked camera's shape (no tile of its own).
        val verifyLockedScanner = tasks.register<VerifyLockedCameraManifest>("verify${suffix}ManifestLockedScanner") {
            group = "verification"
            description = "Fails if the merged $suffix manifest lets the locked scanner be exported, filtered, in recents or in the vault's task."
            mergedManifest.set(variant.artifacts.get(SingleArtifact.MERGED_MANIFEST))
            lockedCamera.set("app.fl.ScanCapture")
            report.set(layout.buildDirectory.file("reports/locked-scanner/${variant.name}.txt"))
        }
        // P23.4: the locked recorder has the same shape too.
        val verifyLockedRecorder = tasks.register<VerifyLockedCameraManifest>("verify${suffix}ManifestLockedRecorder") {
            group = "verification"
            description = "Fails if the merged $suffix manifest lets the locked recorder be exported, filtered, in recents or in the vault's task."
            mergedManifest.set(variant.artifacts.get(SingleArtifact.MERGED_MANIFEST))
            lockedCamera.set("app.fl.RecordCapture")
            report.set(layout.buildDirectory.file("reports/locked-recorder/${variant.name}.txt"))
        }
        // P11.1a: no library on the classpath may phone home, except Play Billing's own logger (rule 3).
        val verifyTelemetry = tasks.register<VerifyNoTelemetry>("verify${suffix}NoTelemetry") {
            group = "verification"
            description = "Fails if a telemetry library is on the $suffix runtime classpath (datatransport only through Play Billing)."
            // The resolved dependency graph (not the artifacts, which need attributes to pick a variant).
            fun modules(skipBilling: Boolean) =
                variant.runtimeConfiguration.incoming.resolutionResult.rootComponent.map { root ->
                    val seen = mutableSetOf<org.gradle.api.artifacts.result.ResolvedComponentResult>()
                    val queue = ArrayDeque(listOf(root))
                    while (queue.isNotEmpty()) {
                        val c = queue.removeFirst()
                        if (!seen.add(c)) continue
                        val m = c.id as? org.gradle.api.artifacts.component.ModuleComponentIdentifier
                        if (skipBilling && m?.group == "com.android.billingclient") continue
                        c.dependencies.filterIsInstance<org.gradle.api.artifacts.result.ResolvedDependencyResult>()
                            .forEach { queue.add(it.selected) }
                    }
                    seen.mapNotNull {
                        (it.id as? org.gradle.api.artifacts.component.ModuleComponentIdentifier)
                            ?.let { m -> "${m.group}:${m.module}:${m.version}" }
                    }.sorted()
                }
            components.set(modules(skipBilling = false))
            componentsOutsideBilling.set(modules(skipBilling = true))
            forbidden.set(forbiddenTelemetry)
            billingOnly.set(billingOnlyTelemetry)
            variantName.set(variant.name)
        }
        // P34.3: ONNX Runtime's telemetry provider never reaches the merged manifest (rule 3).
        val verifyOrtTelemetry = tasks.register<VerifyNoOrtTelemetry>("verify${suffix}ManifestNoOrtTelemetry") {
            group = "verification"
            description = "Fails if the merged $suffix manifest holds ONNX Runtime's telemetry provider."
            mergedManifest.set(variant.artifacts.get(SingleArtifact.MERGED_MANIFEST))
            forbidden.set(listOf("ai.onnxruntime.TelemetryInitializer", "onnxruntime_telemetry_initializer"))
            report.set(layout.buildDirectory.file("reports/ort-telemetry/${variant.name}.txt"))
        }
        tasks.matching { it.name == "assemble$suffix" || it.name == "bundle$suffix" }
            .configureEach { dependsOn(verify, verifyDisguise, verifyLockedCamera, verifyLockedScanner, verifyLockedRecorder, verifyTelemetry, verifyOrtTelemetry, "verifyNetworkUse") }
        // P11.4: the minified build is the one that ships, and it may not hold the debug build's pretend Play.
        if (variant.name == "release") {
            val verifyNoFake = tasks.register<VerifyNoFakeStore>("verify${suffix}NoFakeStore") {
                group = "verification"
                description = "Fails if the $suffix R8 map names the pretend store."
                mapping.set(variant.artifacts.get(SingleArtifact.OBFUSCATION_MAPPING_FILE))
                forbidden.set(listOf("FakePlay", "FakePurchaseStore", "fakeplay"))
            }
            tasks.matching { it.name == "assemble$suffix" || it.name == "bundle$suffix" }
                .configureEach { dependsOn(verifyNoFake) }
        }
    }
}

// Rule 3 (P10.8; model downloads 2026-12-25): no source file but the Drive transport and the model downloader may open a connection.
tasks.register<VerifyNetworkUse>("verifyNetworkUse") {
    group = "verification"
    description = "Fails if any source file other than the Drive transport and the model downloader uses java.net, sockets, DownloadManager, Media3 HTTP data sources, Cronet, Custom Tabs, a web view or an HTTP library."
    root.set(rootProject.layout.projectDirectory)
    sources.from(
        rootProject.fileTree("shared/src") { include("*Main/**/*.kt", "*Main/**/*.java") },
        // src/release ships too; src/debug is held to the same rule.
        fileTree("src") { include("**/*.kt", "**/*.java") },
    )
    patterns.set(
        listOf(
            """java\.net\.""",
            """javax\.net\.""",
            """HttpURLConnection""",
            """HttpsURLConnection""",
            // P12-4: no word boundary, so DatagramSocket, SocketChannel and SSLSocketFactory match too.
            """Socket""",
            """DownloadManager""",
            """HttpDataSource""",
            """DefaultDataSource""",
            // All of java.nio.channels except FileChannel, which the app uses to read and sync files.
            """java\.nio\.channels(?!\.FileChannel\b)""",
            """[Cc]ronet""",
            """CustomTabs""",
            """okhttp3""",
            """io\.ktor""",
            """android\.net\.http""",
            """\bWebView\b""",
            """\bURL\(""",
        ),
    )
    allowedPaths.set(
        listOf(
            "shared/src/androidMain/kotlin/com/cairnlabs/core/backup/drive/net/UrlConnectionTransport.kt",
            "shared/src/androidMain/kotlin/com/cairnlabs/core/smart/ModelHttp.kt",
        ),
    )
    report.set(layout.buildDirectory.file("reports/network/network-use.txt"))
}

val verifyUploadKey = tasks.register<VerifyUploadKey>("verifyUploadKey") {
    group = "verification"
    description = "Fails unless the upload key's Gradle properties are set (see docs/RELEASE.md)."
    missingProperties.set(uploadKey.missing)
    storePath.set(uploadKey.storeFile?.let { file(it).absolutePath } ?: "")
}
tasks.matching { it.name == "bundleRelease" }.configureEach { dependsOn(verifyUploadKey) }

// CI runs `check`, so the release manifest is verified there too.
tasks.named("check") { dependsOn("verifyReleaseManifestPermissions", "verifyReleaseManifestDisguise", "verifyReleaseManifestLockedCamera", "verifyReleaseManifestLockedScanner", "verifyReleaseManifestLockedRecorder", "verifyReleaseNoTelemetry", "verifyDebugNoTelemetry", "verifyReleaseManifestNoOrtTelemetry", "verifyDebugManifestNoOrtTelemetry", "verifyNetworkUse") }

dependencies {
    implementation(project(":shared"))
    implementation(libs.androidx.activity.compose)
}
