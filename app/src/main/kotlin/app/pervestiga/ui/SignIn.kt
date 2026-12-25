package app.pervestiga.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import app.pervestiga.core.USERNAME_HINT
import app.pervestiga.core.isValidEmail
import app.pervestiga.core.isValidUsername
import app.pervestiga.core.normalizeUsername
import app.pervestiga.desktop.Account
import app.pervestiga.desktop.Site
import app.pervestiga.desktop.said
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

private enum class Step { In, New, Name }

/** The form's own column. */
private val FORM = 524.dp

private const val UNCONFIRMED = "Confirm your email first. Open the link we sent you."

/**
 * Signing in, over the whole window, for what isn't on this computer. [why]: what the user was about to do. [onDone]:
 * whether they are signed in now. What is said (a mistake, a link that was sent) has its own room below, so nothing moves.
 */
@Composable
fun SignInScreen(account: Account, why: String, onDone: (Boolean) -> Unit) {
    val scope = rememberCoroutineScope()
    var step by remember { mutableStateOf(if (account.who.value != null) Step.Name else if (why == Desk.STORE) Step.New else Step.In) }
    var who by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var problem by remember { mutableStateOf<String?>(null) }
    var told by remember { mutableStateOf<String?>(null) }
    var unconfirmed by remember { mutableStateOf<String?>(null) }
    var going by remember { mutableStateOf<Job?>(null) }
    var google by remember { mutableStateOf(false) }

    fun signedIn() { if (account.who.value?.name == null) { step = Step.Name; name = ""; problem = null; told = null } else onDone(true) }
    fun came(o: Account.Outcome) = when (o) {
        Account.Outcome.In -> signedIn()
        Account.Outcome.Wrong -> problem = "Wrong email, username or password."
        is Account.Outcome.Confirm -> {
            unconfirmed = o.email
            if (o.sent) { step = Step.In; who = o.email; told = "We sent a link to ${o.email}. Open it to confirm, then sign in here." } else problem = UNCONFIRMED
        }
    }
    fun doing(action: String, what: suspend () -> Unit) {
        if (going != null) return
        problem = null; told = null
        going = scope.launch {
            try { what() } catch (e: CancellationException) { throw e } catch (e: Exception) { problem = said(e, action) } finally { going = null; google = false }
        }
    }
    fun submit() {
        val wanted = normalizeUsername(name)
        when (step) {
            Step.In -> if (who.isBlank()) problem = "Enter your email or username." else if (password.length < 8) problem = "Password needs at least 8 characters." else doing("sign_in") { came(account.signIn(who, password)) }
            Step.New -> if (!isValidUsername(wanted)) problem = "Username: $USERNAME_HINT" else if (!isValidEmail(who.trim())) problem = "Enter a valid email." else if (password.length < 8) problem = "Password needs at least 8 characters."
                else doing("sign_up") { came(account.signUp(who.trim(), password, wanted)) }
            Step.Name -> if (!isValidUsername(wanted)) problem = USERNAME_HINT else doing("username") { account.chooseName(wanted); onDone(true) }
        }
    }

    val busy = going != null
    val enter = KeyboardActions { submit() }
    val last = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Done)
    // What lies under it isn't reached through it.
    BoxWithConstraints(Modifier.fillMaxSize().background(t.bg).pointerInput(Unit) {}) {
        val top = maxOf(32.dp, (maxHeight - 640.dp) / 2)
        val radius = minOf(maxWidth * 0.2f, maxHeight * 0.36f, 280.dp)
        val wide = maxWidth >= 1000.dp
        if (wide) {
            Metal(FORM + (maxWidth - FORM) / 2, maxHeight * 0.5f, minOf(radius, (maxWidth - FORM) * 0.36f), Modifier.fillMaxSize(), motionAllowed())
            // The metal comes out from behind the form, and nothing is written on it.
            Box(Modifier.width(FORM).fillMaxHeight().background(t.bg))
            Box(Modifier.padding(start = FORM).width(1.dp).fillMaxHeight().background(t.line))
        }
        Column((if (wide) Modifier.width(FORM).fillMaxHeight() else Modifier.fillMaxSize()).verticalScroll(rememberScrollState()).padding(horizontal = 72.dp, vertical = 40.dp)) {
            Logo(height = 17.dp)
            Column(Modifier.padding(top = top).width(380.dp)) {
                Text(when (step) { Step.In -> "Sign in"; Step.New -> "Sign up"; Step.Name -> "Choose a username" }, style = Type.h1, color = t.fg)
                Muted(if (step == Step.Name) "$USERNAME_HINT You can sign in with it." else why, Modifier.padding(top = 10.dp).height(44.dp))
                if (step != Step.Name) {
                    Google(!busy) { google = true; doing("sign_in") { account.google(); signedIn() } }
                    Text("or", Modifier.padding(top = 18.dp, bottom = 4.dp), style = Type.xs, color = t.faint)
                }
                val first = remember(step) { FocusRequester() }
                LaunchedEffect(step) { runCatching { first.requestFocus() } }
                if (step != Step.In) UnderlineField(name, { name = it }, "Username", Modifier.padding(top = 8.dp).focusRequester(first), last, enter)
                if (step != Step.Name) {
                    UnderlineField(who, { who = it }, if (step == Step.In) "Email or username" else "Email", Modifier.padding(top = 8.dp).then(if (step == Step.In) Modifier.focusRequester(first) else Modifier), last, enter)
                    UnderlineField(password, { password = it }, if (step == Step.In) "Password" else "Password (8+ characters)", Modifier.padding(top = 8.dp), keyboard = last, actions = enter, password = true)
                }
                Row(Modifier.padding(top = 24.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                    FilledBtn(when (step) { Step.In -> "Sign in"; Step.New -> "Sign up"; Step.Name -> "Continue" }, ::submit, enabled = !busy, loading = busy && !google)
                    TextBtn("Cancel", { going?.cancel(); onDone(false) })
                }
                Box(Modifier.fillMaxWidth().padding(top = 16.dp).height(76.dp)) {
                    val p = problem
                    val s = told
                    if (google) Working("Finish signing in in your browser")
                    else if (p != null) Notice(p, actions = listOfNotNull(unconfirmed?.takeIf { p == UNCONFIRMED }?.let { NoticeAction("Send the link again") { doing("resend") { account.resend(it); told = "We sent a link to $it." } } }), onDismiss = { problem = null })
                    else if (s != null) Notice(s, onDismiss = { told = null }, error = false)
                }
                if (step != Step.Name) {
                    TextBtn(if (step == Step.In) "Sign up" else "I have an account", { step = if (step == Step.In) Step.New else Step.In; problem = null; told = null }, enabled = !busy, strong = true)
                    Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                        TextBtn("Privacy", { openOutside(Site.ours.web + "/privacy") }, style = Type.xs)
                        TextBtn("Terms", { openOutside(Site.ours.web + "/terms") }, style = Type.xs)
                    }
                }
            }
        }
    }
}

/** As Google asks for its button to be, in our own cut. */
@Composable
private fun Google(enabled: Boolean, onClick: () -> Unit) {
    val dark = t.dark
    Row(
        Modifier.fillMaxWidth().height(40.dp).background(if (dark) Color(0xFF131314) else Color.White, CutSm).border(1.dp, if (dark) Color(0xFF8E918F) else Color(0xFF747775), CutSm).plainClick(enabled, onClick = onClick),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
    ) {
        Image(GOOGLE, null, Modifier.size(18.dp))
        Text("Continue with Google", style = Type.sm, color = if (dark) Color(0xFFE3E3E3) else Color(0xFF1F1F1F))
    }
}

private val GOOGLE: ImageVector by lazy {
    ImageVector.Builder("Google", 18.dp, 18.dp, 48f, 48f).apply {
        for ((color, path) in listOf(
            0xFFEA4335 to "M24,9.5c3.54,0 6.71,1.22 9.21,3.6l6.85,-6.85C35.9,2.38 30.47,0 24,0 14.62,0 6.51,5.38 2.56,13.22l7.98,6.19C12.43,13.72 17.74,9.5 24,9.5z",
            0xFF4285F4 to "M46.98,24.55c0,-1.57 -0.15,-3.09 -0.38,-4.55H24v9.02h12.94c-0.58,2.96 -2.26,5.48 -4.78,7.18l7.73,6c4.51,-4.18 7.09,-10.36 7.09,-17.65z",
            0xFFFBBC05 to "M10.53,28.59c-0.48,-1.45 -0.76,-2.99 -0.76,-4.59s0.27,-3.14 0.76,-4.59l-7.98,-6.19C0.92,16.46 0,20.12 0,24c0,3.88 0.92,7.54 2.56,10.78l7.97,-6.19z",
            0xFF34A853 to "M24,48c6.48,0 11.93,-2.13 15.89,-5.81l-7.73,-6c-2.15,1.45 -4.92,2.3 -8.16,2.3 -6.26,0 -11.57,-4.22 -13.47,-9.91l-7.98,6.19C6.51,42.62 14.62,48 24,48z",
        )) addPath(addPathNodes(path), fill = SolidColor(Color(color)))
    }.build()
}
