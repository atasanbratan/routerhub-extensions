package dev.routerhub.extension.tplinkw8961n

import dev.routerhub.api.ConnectionConfig
import dev.routerhub.api.FirmwareParseException
import dev.routerhub.api.FirmwareTimeoutException
import dev.routerhub.api.InvalidConfigurationException
import dev.routerhub.api.RouterBusyException
import dev.routerhub.api.RouterSessionExpiredException
import dev.routerhub.api.RouterUnreachableException
import dev.routerhub.api.WrongCredentialsException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.net.SocketTimeoutException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** The router's pages by path (`status/status_deviceinfo.htm`) and its forms. Tests supply a fake. */
internal interface W8961nApi {
    suspend fun login()

    /** A page of the web interface, relative to the root. */
    suspend fun page(path: String): String

    /**
     * Posts a form to [action] (`/Forms/home_wlan_1`) in the given order, as a browser would, with the
     * page it came from as Referer. Answers with the page the router sends back, or empty text when it
     * only redirects.
     */
    suspend fun submit(action: String, fields: List<Pair<String, String>>, fromPage: String): String

    suspend fun logout()
}

/**
 * HTTP for the TD-W8961N's web interface (firmware 3.2.0 Build 210914, MediaTek MT7550), as its own
 * login page does it:
 *  1. `POST /Forms/login_security_1` with the MD5 of the username and of the password in hidden fields
 *     and a placeholder in the password field. The router ignores the post without a Referer from itself.
 *  2. Right credentials answer `303 → /rpSys.html` and set the cookies `C0` and `C1`; they are the
 *     session. Anything else answers with the login page again.
 *  3. A page asked for without a valid session answers `303 → /login_security.html`.
 *
 * Five wrong passwords in a row lock the login for a while (the login page then counts down), so a
 * login is never retried here.
 */
internal class W8961nHttpClient(config: ConnectionConfig.Web) : W8961nApi {
    private val baseUrl: HttpUrl = HttpUrl.Builder()
        .scheme(if (config.useHttps) "https" else "http")
        .host(config.host)
        .port(config.port)
        .build()

    private val username = config.username
    private val passwordHash = md5(config.password)

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(config.timeoutMillis, TimeUnit.MILLISECONDS)
        .readTimeout(config.timeoutMillis, TimeUnit.MILLISECONDS)
        .callTimeout(config.timeoutMillis * 2, TimeUnit.MILLISECONDS)
        // A redirect is how the router says "logged in" or "session gone"; we read it ourselves.
        .followRedirects(false)
        .build()

    @Volatile
    private var cookies: String? = null

    override suspend fun login() {
        cookies = null
        val form = listOf(
            "tipsFlag" to "0",
            "timevalue" to "0",
            "Login_Name" to username,
            "Login_Pwd" to LOGIN_PLACEHOLDER,
            "uiWebLoginhiddenUsername" to md5(username),
            "uiWebLoginhiddenPassword" to passwordHash,
        )
        val answer = call(post(LOGIN_ACTION, form, LOGIN_PAGE, cookie = null))
        val session = answer.cookies.takeIf { answer.location?.contains("rpSys") == true && it.isNotEmpty() }
        if (session != null) {
            cookies = session
            return
        }
        // The login page says why: a countdown after too many attempts, or nothing at all.
        val page = call(get(LOGIN_PAGE, cookie = null)).body
        W8961nPages.loginLockSeconds(page)?.let {
            throw RouterBusyException("Too many wrong passwords; the router accepts a login again in $it seconds")
        }
        throw WrongCredentialsException()
    }

    override suspend fun page(path: String): String {
        val session = cookies ?: throw RouterSessionExpiredException("Not logged in")
        val answer = call(get(path, session))
        checkSession(answer)
        return answer.body
    }

    override suspend fun submit(action: String, fields: List<Pair<String, String>>, fromPage: String): String {
        val session = cookies ?: throw RouterSessionExpiredException("Not logged in")
        val answer = call(post(action, fields, fromPage, session))
        checkSession(answer)
        return answer.body
    }

    /** The firmware has no logout: its Logout button does nothing. The session ends with the cookies. */
    override suspend fun logout() {
        cookies = null
    }

    fun close() {
        cookies = null
        client.dispatcher.executorService.shutdown()
        client.connectionPool.evictAll()
    }

    private fun checkSession(answer: Answer) {
        if (answer.location?.contains("login_security") == true) {
            cookies = null
            throw RouterSessionExpiredException()
        }
    }

    private fun url(path: String) = baseUrl.resolve(path.removePrefix("/").let { "/$it" })
        ?: throw InvalidConfigurationException("Invalid path: $path")

    private fun get(path: String, cookie: String?) = Request.Builder().url(url(path))
        .header("Referer", url(MAIN_PAGE).toString())
        .apply { cookie?.let { header("Cookie", it) } }
        .build()

    private fun post(action: String, fields: List<Pair<String, String>>, fromPage: String, cookie: String?): Request {
        val body = FormBody.Builder(Charsets.UTF_8).apply { fields.forEach { (name, value) -> add(name, value) } }.build()
        return Request.Builder().url(url(action)).post(body)
            .header("Referer", url(fromPage).toString())
            .apply { cookie?.let { header("Cookie", it) } }
            .build()
    }

    private class Answer(val body: String, val location: String?, val cookies: String)

    private suspend fun call(request: Request): Answer = withContext(Dispatchers.IO) {
        try {
            client.newCall(request).await().use { response ->
                if (!response.isSuccessful && !response.isRedirect) {
                    throw FirmwareParseException("Unexpected HTTP ${response.code} for ${request.url.encodedPath}")
                }
                Answer(
                    body = response.body?.string().orEmpty(),
                    location = response.header("Location"),
                    cookies = response.headers("Set-Cookie").map { it.substringBefore(';').trim() }.filter { '=' in it }.joinToString("; "),
                )
            }
        } catch (e: SocketTimeoutException) {
            throw FirmwareTimeoutException("${baseUrl.host} timed out", e)
        } catch (e: IOException) {
            throw RouterUnreachableException("Cannot reach ${baseUrl.host}: ${e.message}", e)
        }
    }

    private companion object {
        const val LOGIN_PAGE = "login_security.html"
        const val LOGIN_ACTION = "/Forms/login_security_1"
        const val MAIN_PAGE = "rpSys.html"

        /** What the login page's script puts in the password field after hashing it; the router expects it. */
        const val LOGIN_PLACEHOLDER = "Ha2S+eOKqmzA6nrlmTeh7w=="

        fun md5(text: String): String =
            MessageDigest.getInstance("MD5").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
    }
}

/** Suspends on an OkHttp call and cancels the request when the coroutine is cancelled. */
internal suspend fun Call.await(): Response = suspendCancellableCoroutine { continuation ->
    continuation.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            continuation.resumeWithException(e)
        }

        override fun onResponse(call: Call, response: Response) {
            continuation.resume(response) { _, _, _ -> response.close() }
        }
    })
}
