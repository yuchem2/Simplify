package dev.yoom.simplify

import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.tasks.Tasks
import dev.yoom.simplify.core.caldav.CalDAVClient
import dev.yoom.simplify.core.caldav.CalDAVCredentials
import dev.yoom.simplify.core.caldav.CalDAVProvider
import dev.yoom.simplify.core.calendar.CalendarProvider
import dev.yoom.simplify.core.calendar.CalendarProviderKind
import dev.yoom.simplify.core.calendar.CalendarSyncEngine
import dev.yoom.simplify.core.calendar.EditScope
import dev.yoom.simplify.core.calendar.EventDraft
import dev.yoom.simplify.core.calendar.RemoteCalendar
import dev.yoom.simplify.core.google.GoogleCalendarAPI
import dev.yoom.simplify.core.google.GoogleProvider
import dev.yoom.simplify.core.google.HttpRequest
import dev.yoom.simplify.core.period.Period
import dev.yoom.simplify.core.period.PeriodScope
import dev.yoom.simplify.core.period.SimplifyCalendar
import dev.yoom.simplify.core.store.AttachmentStore
import dev.yoom.simplify.core.store.AttributedText
import dev.yoom.simplify.core.store.MemoText
import dev.yoom.simplify.core.store.Memos
import dev.yoom.simplify.core.store.Todos
import dev.yoom.simplify.core.sync.AttachmentSync
import dev.yoom.simplify.core.sync.DiarySync
import dev.yoom.simplify.core.sync.DriveSyncStore
import dev.yoom.simplify.data.GoogleScopes
import dev.yoom.simplify.data.KeystoreCredentialStore
import dev.yoom.simplify.data.OkHttpTransport
import dev.yoom.simplify.data.PlayGoogleSession
import dev.yoom.simplify.data.PreferenceDefaults
import dev.yoom.simplify.data.RoomCalendarCache
import dev.yoom.simplify.data.RoomDiaryStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.URI
import java.time.LocalDate
import java.time.temporal.ChronoUnit

// shortcut: A2 check screen only (sign-in, Drive listing, sync, test items), replaced by the real screens in A3.

/** Every test item starts with this, so cleaning up finds exactly what the checks made. */
const val TEST_PREFIX = "[Simplify 테스트]"

private class Services(context: Context) {
    val app: Context = context.applicationContext
    val http = OkHttpTransport()
    val defaults = PreferenceDefaults(app)
    val diary = RoomDiaryStore.open(app)
    val cache = RoomCalendarCache.open(app)
    val passwords = KeystoreCredentialStore(app)
    val engine = CalendarSyncEngine(cache)
    val calendar = SimplifyCalendar()
    private var diarySync: DiarySync? = null

    fun email(purpose: String) = defaults["check.$purpose.email"] as? String
    fun driveSession() = PlayGoogleSession(app, email("drive") ?: error("Drive 연결 먼저"), GoogleScopes.DRIVE)

    fun diarySync(): DiarySync = diarySync ?: DiarySync(DriveSyncStore(http, driveSession()), diary, defaults).also { diarySync = it }

    fun provider(accountID: String): CalendarProvider {
        val account = cache.account(accountID) ?: error("계정 없음: $accountID")
        return when (account.provider) {
            CalendarProviderKind.GOOGLE -> GoogleProvider(GoogleCalendarAPI(http, PlayGoogleSession(app, account.email, GoogleScopes.CALENDAR)))
            CalendarProviderKind.ICLOUD -> {
                val creds = passwords.load(accountID) ?: error("암호 없음")
                CalDAVProvider(CalDAVClient(http, creds), URI(creds.home ?: error("home 없음")))
            }
            CalendarProviderKind.REMINDERS -> error("Android에는 없음")
        }
    }

    /** The signed-in Google account's `sub` and email, from the OpenID userinfo endpoint. */
    fun userInfo(token: String): Pair<String, String> {
        val response = http.send(HttpRequest("GET", "https://openidconnect.googleapis.com/v1/userinfo", mapOf("Authorization" to "Bearer $token")))
        check(response.status == 200) { "userinfo ${response.status}" }
        val o = Json.parseToJsonElement(response.body.toString(Charsets.UTF_8)).jsonObject
        return o.getValue("sub").jsonPrimitive.content to o.getValue("email").jsonPrimitive.content
    }

    /** Every file in the Drive app folder, read only. */
    fun driveFiles(): List<String> {
        val token = driveSession().accessToken(false)
        val files = mutableListOf<String>()
        var page: String? = null
        do {
            val url = "https://www.googleapis.com/drive/v3/files?spaces=appDataFolder&pageSize=1000" +
                "&fields=nextPageToken,files(id,name,size,modifiedTime,md5Checksum)" + (page?.let { "&pageToken=$it" } ?: "")
            val response = http.send(HttpRequest("GET", url, mapOf("Authorization" to "Bearer $token")))
            check(response.status == 200) { "Drive ${response.status}: ${response.body.toString(Charsets.UTF_8).take(200)}" }
            val o = Json.parseToJsonElement(response.body.toString(Charsets.UTF_8)).jsonObject
            o["files"]?.jsonArray?.forEach { f ->
                val m = f.jsonObject
                files += "${m["name"]?.jsonPrimitive?.content} · ${m["size"]?.jsonPrimitive?.content ?: "-"}B · md5 ${m["md5Checksum"]?.jsonPrimitive?.content?.take(8)} · ${m["modifiedTime"]?.jsonPrimitive?.content} · ${m["id"]?.jsonPrimitive?.content}"
            }
            page = o["nextPageToken"]?.jsonPrimitive?.content
        } while (page != null)
        return files
    }

    /** What the sync files in the Drive app folder hold, read only: memo texts, ToDo titles, settings. */
    fun driveContents(): String {
        val token = driveSession().accessToken(false)
        return driveFiles().filter { it.substringBefore(" · ").endsWith(".json") }.joinToString("\n\n") { line ->
            val name = line.substringBefore(" · ")
            val r = http.send(HttpRequest("GET", "https://www.googleapis.com/drive/v3/files/${line.substringAfterLast(" · ")}?alt=media",
                mapOf("Authorization" to "Bearer $token")))
            val data = Json.parseToJsonElement(r.body.toString(Charsets.UTF_8)).jsonObject["data"]?.jsonObject
            val body = when {
                name.endsWith("notes.json") -> data?.get("notes")?.jsonArray.orEmpty().joinToString("\n") { n ->
                    val o = n.jsonObject
                    val text = o["body"]?.jsonPrimitive?.content?.let { MemoText.decode(java.util.Base64.getDecoder().decode(it)).string } ?: ""
                    "메모 ${o["periodKey"]?.jsonPrimitive?.content} 「${o["title"]?.jsonPrimitive?.content}」 ${text.replace("\n", " ⏎ ").take(120)}"
                }
                name.endsWith("todos.json") -> data?.get("todos")?.jsonArray.orEmpty().joinToString("\n") { t ->
                    val o = t.jsonObject
                    "할 일 ${o["periodKey"]?.jsonPrimitive?.content} ${o["title"]?.jsonPrimitive?.content}"
                }
                else -> data.toString().take(300)
            }
            "[$name]\n$body"
        }
    }

    /** Deletes every file in the Drive app folder: only for the end of the checks, when it held nothing before them. */
    fun emptyDrive(): Int {
        val token = driveSession().accessToken(false)
        val ids = driveFiles().map { it.substringAfterLast(" · ") }
        ids.forEach { id ->
            val r = http.send(HttpRequest("DELETE", "https://www.googleapis.com/drive/v3/files/$id", mapOf("Authorization" to "Bearer $token")))
            check(r.status == 204 || r.status == 404) { "삭제 ${r.status}" }
        }
        return ids.size
    }

    fun today(): Period = Period.of(LocalDate.now(calendar.zone).toString(), PeriodScope.DAY, calendar)!!
}

@Composable
fun CheckScreen() {
    val context = LocalContext.current
    val services = remember { Services(context) }
    val scope = rememberCoroutineScope()
    val log = remember { mutableStateListOf<String>() }
    var pendingPurpose by remember { mutableStateOf("drive") }
    var appleID by remember { mutableStateOf("") }
    var applePassword by remember { mutableStateOf("") }
    var confirmEmpty by remember { mutableStateOf(false) }

    var status by remember { mutableStateOf("") }
    suspend fun refresh() {
        status = withContext(Dispatchers.IO) {
            "Drive: ${services.email("drive") ?: "연결 안 됨"} · 캘린더 계정: ${services.cache.accounts().joinToString { it.email }.ifEmpty { "없음" }}"
        }
    }
    LaunchedEffect(Unit) { refresh() }

    fun run(label: String, block: suspend () -> String) {
        scope.launch {
            log.add(0, "… $label")
            val text = try {
                withContext(Dispatchers.IO) { block() }
            } catch (e: Throwable) {
                "실패: ${e.message ?: e::class.simpleName}"
            }
            log.add(0, "$label → $text")
            android.util.Log.i("A2Check", "$label → $text")
            refresh()
        }
    }

    fun connected(purpose: String, result: AuthorizationResult) = run("$purpose 연결") {
        val token = result.accessToken ?: error("토큰 없음")
        val (sub, email) = services.userInfo(token)
        services.defaults["check.$purpose.email"] = email
        if (purpose == "calendar") services.engine.upsertAccount("google:$sub", CalendarProviderKind.GOOGLE, email)
        "$email (${result.grantedScopes.joinToString { it.substringAfterLast('/') }})"
    }

    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        try {
            connected(pendingPurpose, Identity.getAuthorizationClient(context).getAuthorizationResultFromIntent(result.data))
        } catch (e: Exception) {
            log.add(0, "$pendingPurpose 연결 → 실패: ${e.message}")
        }
    }

    fun connect(purpose: String, scopeUrl: String) {
        pendingPurpose = purpose
        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) { Tasks.await(Identity.getAuthorizationClient(context).authorize(GoogleScopes.request(scopeUrl))) }
                val pending = result.pendingIntent
                if (result.hasResolution() && pending != null) launcher.launch(IntentSenderRequest.Builder(pending.intentSender).build())
                else connected(purpose, result)
            } catch (e: Exception) {
                log.add(0, "$purpose 연결 → 실패: ${e.message}")
            }
        }
    }

    Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("A2 확인 화면", style = MaterialTheme.typography.titleLarge)
        Text(status)

        Text("메모·할 일 (Drive)", style = MaterialTheme.typography.titleMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button({ connect("drive", GoogleScopes.DRIVE) }) { Text("Drive 연결") }
            Button({ run("Drive 앱 공간 목록") { services.driveFiles().let { "${it.size}개\n" + it.joinToString("\n") } } }) { Text("Drive 목록") }
            Button({
                run("첨부 동기화") {
                    val store = AttachmentStore(java.io.File(services.app.filesDir, "Attachments"))
                    val referenced = Memos.attachmentsInUse(services.diary) ?: error("읽지 못한 메모가 있어요")
                    val report = AttachmentSync.pass(store, services.diarySync().store, referenced)
                    "기다림 ${report.waiting} · 바뀜 ${report.changed} · 기기 안 " +
                        (store.root.walkTopDown().filter { it.isFile }.joinToString { "${it.name} ${it.length()}B" }.ifEmpty { "없음" })
                }
            }) { Text("첨부 동기화") }
            Button({ run("Drive 내용") { services.driveContents() } }) { Text("Drive 내용 보기") }
            Button({ run("동기화") { services.diarySync().sync(force = true).toString() } }) { Text("지금 동기화") }
            Button({
                run("테스트 메모·할 일") {
                    val period = services.today()
                    val note = Memos.create(period, services.diary)
                    Memos.save(AttributedText("$TEST_PREFIX Android 메모 ${java.time.LocalTime.now().withNano(0)}"), note.id, services.diary)
                    Todos.add("$TEST_PREFIX Android 할 일", period, store = services.diary)
                    "오늘(${period.key})에 썼어요"
                }
            }) { Text("테스트 메모·할 일 쓰기") }
            Button({
                run("개수") {
                    val notes = services.diary.notes()
                    val todos = services.diary.todos()
                    "메모 ${notes.size} · 할 일 ${todos.size} · 삭제 기록 ${services.diary.tombstones().size}\n" +
                        todos.joinToString("\n") { "할 일 ${it.periodKey} ${it.title}" } + "\n" +
                        notes.joinToString("\n") { "메모 ${it.periodKey} ${MemoText.decode(it.body).string.take(60)}" }
                }
            }) { Text("기기 안 개수") }
            Button({
                if (!confirmEmpty) { confirmEmpty = true; log.add(0, "한 번 더 누르면 Drive 앱 공간의 파일을 모두 지워요") }
                else run("Drive 앱 공간 비우기") { confirmEmpty = false; "${services.emptyDrive()}개 지움" }
            }) { Text(if (confirmEmpty) "정말 비우기" else "Drive 앱 공간 비우기") }
        }

        HorizontalDivider()
        Text("캘린더", style = MaterialTheme.typography.titleMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button({ connect("calendar", GoogleScopes.CALENDAR) }) { Text("Google 캘린더 연결") }
        }
        OutlinedTextField(appleID, { appleID = it }, Modifier.fillMaxWidth(), label = { Text("Apple ID") }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email))
        OutlinedTextField(applePassword, { applePassword = it }, Modifier.fillMaxWidth(), label = { Text("앱 전용 암호") }, singleLine = true,
            visualTransformation = PasswordVisualTransformation())
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button({
                val id = appleID.trim()
                val password = applePassword.trim()
                run("iCloud 연결") {
                    val found = CalDAVClient(services.http, CalDAVCredentials(id, password)).discover()
                    val accountID = "icloud:${found.principal}"
                    services.passwords.save(CalDAVCredentials(id, password, found.home.toString()), accountID)
                    services.engine.upsertAccount(accountID, CalendarProviderKind.ICLOUD, id)
                    applePassword = ""
                    accountID
                }
            }) { Text("iCloud 연결") }
            Button({
                run("캘린더 동기화") {
                    services.cache.accounts().map { account ->
                        services.engine.sync(account.id, services.provider(account.id), services.calendar)
                        val sources = services.cache.sources(account.id)
                        "${account.email}: 캘린더 ${sources.size}, 일정 ${services.cache.events(sources.map { it.id }).size}"
                    }.joinToString("\n")
                }
            }) { Text("캘린더 동기화") }
            Button({
                run("테스트 일정 만들기") {
                    services.cache.accounts().map { account ->
                        val source = services.cache.sources(account.id).firstOrNull { !it.isReadOnly && !it.isHoliday } ?: return@map "${account.email}: 쓸 캘린더 없음"
                        val start = java.time.Instant.now().plus(1, ChronoUnit.HOURS).truncatedTo(ChronoUnit.HOURS)
                        val draft = EventDraft(title = "$TEST_PREFIX Android 일정", isAllDay = false, start = start, end = start.plus(1, ChronoUnit.HOURS))
                        services.provider(account.id).createEvent(draft, java.util.UUID.randomUUID().toString().lowercase().replace("-", ""),
                            RemoteCalendar.Reference(source.id, source.remoteID, source.timeZone), services.calendar)
                        "${account.email}: ${source.name}에 만듦"
                    }.joinToString("\n")
                }
            }) { Text("테스트 일정 만들기") }
            Button({
                run("테스트 일정 지우기") {
                    val tests = services.cache.events(services.cache.sources().map { it.id }).filter { it.title.startsWith(TEST_PREFIX) && it.recurringEventID == null }
                    tests.forEach { event ->
                        val source = services.cache.source(event.sourceID)!!
                        services.provider(source.accountID).deleteEvent(event, EditScope.AllOccurrences,
                            RemoteCalendar.Reference(source.id, source.remoteID, source.timeZone), services.calendar)
                    }
                    "${tests.size}개 지움 (캘린더 동기화로 확인)"
                }
            }) { Text("테스트 일정 지우기") }
        }

        HorizontalDivider()
        log.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
    }
}
