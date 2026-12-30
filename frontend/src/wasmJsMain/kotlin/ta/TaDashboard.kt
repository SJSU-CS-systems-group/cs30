package ta

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import auth.ApiToken
import auth.syncApiTokenToWindow
import backend.getCurrentAuthHeader
import clitoken.CliTokenBanner
import data.TaLabInfo
import data.TaSectionInfo
import data.TaUser
import editor.HttpLabTimeService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import lockdown.defaultReporterBaseUrl

internal val TaGreen = Color(0xFF2E7D32)

private const val SECTIONS_REFRESH_MS = 5_000L
private const val HEARTBEAT_MS = 5 * 60_000L

private enum class DashboardScreen {
    SECTIONS, STUDENTS, LABS, LAB_PROBLEMS, ACTIVITY_LOG
}

@Composable
fun TaDashboard(ta: TaUser, onLogout: () -> Unit) {
    var currentScreen by remember { mutableStateOf(DashboardScreen.SECTIONS) }
    var selectedSection by remember { mutableStateOf<TaSectionInfo?>(null) }
    var selectedStudentEmail by remember { mutableStateOf<String?>(null) }
    var selectedLab by remember { mutableStateOf<TaLabInfo?>(null) }
    var sections by remember { mutableStateOf<List<TaSectionInfo>>(emptyList()) }
    var cliToken by remember { mutableStateOf(ta.token) }

    val service = remember { HttpTaBackendService(defaultReporterBaseUrl) { getCurrentAuthHeader() } }
    val labTimeService = remember { HttpLabTimeService(defaultReporterBaseUrl) { getCurrentAuthHeader() } }

    // Reveals (or generates) this TA's own CLI token once the dashboard has a valid session - the
    // OAuth callback no longer embeds it in the redirect URL (see TaOAuthController), so this call
    // is now the only place it's ever shown.
    LaunchedEffect(Unit) {
        try {
            cliToken = service.getCliToken()
        } catch (e: Exception) {
            // The banner won't have a token to reveal
        }
    }

    // Fetches sections and refreshes selectedSection to match; shared by the poll loop below and
    // the manual refresh button so both go through the exact same refresh path. Throws on failure -
    // each caller decides how to absorb it.
    val refreshSections: suspend () -> Unit = {
        sections = service.getSections()
        // Update selected section if we have one
        if (selectedSection != null) {
            selectedSection = sections.find { it.courseId == selectedSection!!.courseId }
        }
    }

    // Refresh sections data
    LaunchedEffect(Unit) { pollEvery("sections", SECTIONS_REFRESH_MS) { refreshSections() } }

    val clearTokenAndLogout: () -> Unit = {
        ApiToken.value = null
        syncApiTokenToWindow(null)
        clearTaSessionFromStorage()
        onLogout()
    }

    // Heartbeat: keeps the server-side session alive every 5 minutes, and if the server reports
    // it already expired (30 min with no heartbeat - e.g. this tab was backgrounded or asleep),
    // kicks the TA back to the login screen instead of leaving a dead token behind. Checks
    // immediately on mount too, since a session restored from localStorage after a page refresh
    // (see main.kt) needs to be validated right away rather than trusted for a full interval.
    // A transient network failure is skipped by pollEvery - never a logout. Logging out swaps TaApp
    // to the login screen, which disposes this dashboard and cancels the loop.
    LaunchedEffect(Unit) {
        pollEvery("heartbeat", HEARTBEAT_MS) {
            if (!service.checkSession().hasActiveSession) clearTokenAndLogout()
        }
    }

    val handleBack: () -> Unit = {
        when (currentScreen) {
            DashboardScreen.ACTIVITY_LOG -> currentScreen = DashboardScreen.STUDENTS
            DashboardScreen.STUDENTS -> currentScreen = DashboardScreen.SECTIONS
            DashboardScreen.LABS -> currentScreen = DashboardScreen.SECTIONS
            DashboardScreen.LAB_PROBLEMS -> currentScreen = DashboardScreen.LABS
            DashboardScreen.SECTIONS -> { /* Already at root */ }
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        // Top bar
        Surface(
            modifier = Modifier.fillMaxWidth(),
            color = TaGreen,
            tonalElevation = 4.dp
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(16.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (currentScreen != DashboardScreen.SECTIONS) {
                        IconButton(
                            onClick = handleBack,
                            colors = IconButtonDefaults.iconButtonColors(contentColor = Color.White)
                        ) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                        }
                        Spacer(Modifier.width(8.dp))
                    }
                    Column {
                        Text(
                            when (currentScreen) {
                                DashboardScreen.SECTIONS -> "TA Dashboard"
                                DashboardScreen.STUDENTS -> "${selectedSection?.courseCode} Section ${selectedSection?.section}"
                                DashboardScreen.LABS -> "${selectedSection?.courseCode} Section ${selectedSection?.section}"
                                DashboardScreen.LAB_PROBLEMS -> "${selectedSection?.courseCode} Section ${selectedSection?.section}"
                                DashboardScreen.ACTIVITY_LOG -> "Activity Log"
                            },
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            color = Color.White
                        )
                        Text(
                            when (currentScreen) {
                                DashboardScreen.SECTIONS -> ta.name
                                DashboardScreen.STUDENTS -> "${selectedSection?.semester} ${selectedSection?.year}"
                                DashboardScreen.LABS -> "Labs"
                                DashboardScreen.LAB_PROBLEMS -> "Lab ${selectedLab?.labNumber} Problems"
                                DashboardScreen.ACTIVITY_LOG -> selectedStudentEmail ?: ""
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = Color.White.copy(alpha = 0.8f)
                        )
                    }
                }
                OutlinedButton(
                    onClick = {
                        CoroutineScope(Dispatchers.Default).launch {
                            service.logout()
                            clearTokenAndLogout()
                        }
                    },
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White)
                ) {
                    Text("Logout")
                }
            }
        }

        when (currentScreen) {
            DashboardScreen.SECTIONS -> {
                Column(modifier = Modifier.padding(16.dp)) {
                    CliTokenBanner(
                        rawToken = cliToken,
                        onReset = {
                            CoroutineScope(Dispatchers.Default).launch {
                                cliToken = service.getCliToken(reset = true)
                            }
                        },
                        accentColor = TaGreen
                    )
                }

                TaSectionsScreen(
                    sections = sections,
                    onStudentListClick = { section ->
                        selectedSection = section
                        currentScreen = DashboardScreen.STUDENTS
                    },
                    onLabListClick = { section ->
                        selectedSection = section
                        currentScreen = DashboardScreen.LABS
                    }
                )
            }
            DashboardScreen.STUDENTS -> {
                if (selectedSection != null) {
                    TaStudentsScreen(
                        section = selectedSection!!,
                        service = service,
                        onRefresh = {
                            CoroutineScope(Dispatchers.Default).launch {
                                try {
                                    refreshSections()
                                } catch (e: Throwable) {
                                    // The poll loop retries within SECTIONS_REFRESH_MS
                                    println("[TaDashboard] manual refresh failed: ${e.message}")
                                }
                            }
                        },
                        onViewActivityLog = { studentEmail ->
                            selectedStudentEmail = studentEmail
                            currentScreen = DashboardScreen.ACTIVITY_LOG
                        }
                    )
                }
            }
            DashboardScreen.LABS -> {
                if (selectedSection != null) {
                    TaLabsScreen(
                        section = selectedSection!!,
                        service = service,
                        labTimeService = labTimeService,
                        onProblemsClick = { lab ->
                            selectedLab = lab
                            currentScreen = DashboardScreen.LAB_PROBLEMS
                        }
                    )
                }
            }
            DashboardScreen.LAB_PROBLEMS -> {
                if (selectedLab != null) {
                    TaLabProblemsScreen(
                        lab = selectedLab!!,
                        service = service
                    )
                }
            }
            DashboardScreen.ACTIVITY_LOG -> {
                if (selectedSection != null && selectedStudentEmail != null) {
                    TaActivityLogScreen(
                        studentEmail = selectedStudentEmail!!,
                        courseId = selectedSection!!.courseId,
                        service = service,
                        onBack = { currentScreen = DashboardScreen.STUDENTS }
                    )
                }
            }
        }
    }
}
