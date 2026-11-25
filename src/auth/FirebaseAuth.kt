package moe.misakachan.chapssalddeok.auth

import com.auth0.jwk.JwkProvider
import com.auth0.jwk.JwkProviderBuilder
import io.ktor.http.HttpStatusCode
import io.ktor.server.auth.AuthenticationConfig
import io.ktor.server.auth.jwt.jwt
import io.ktor.server.response.respond
import moe.misakachan.chapssalddeok.transport.ApiError
import java.net.URI
import java.util.concurrent.TimeUnit

const val FIREBASE_AUTH = "firebase"

data class FirebaseIdentity(val uid: String, val email: String?, val name: String?)

private const val FIREBASE_JWKS_URL = "https://www.googleapis.com/service_accounts/v1/jwk/securetoken@system.gserviceaccount.com"

fun googleJwkProvider(): JwkProvider =
    JwkProviderBuilder(URI(FIREBASE_JWKS_URL).toURL())
        .cached(10, 24, TimeUnit.HOURS)
        .rateLimited(10, 1, TimeUnit.MINUTES)
        .build()

/** Firebase ID 토큰(RS256)을 검증한다. issuer와 audience는 Firebase 프로젝트 ID로 고정한다. */
fun AuthenticationConfig.firebase(projectId: String, jwkProvider: JwkProvider) {
    jwt(FIREBASE_AUTH) {
        verifier(jwkProvider, "https://securetoken.google.com/$projectId") {
            withAudience(projectId)
            acceptLeeway(5)
        }
        validate { credential ->
            val uid = credential.payload.subject
            if (uid.isNullOrBlank()) null
            else FirebaseIdentity(
                uid,
                credential.payload.getClaim("email").asString(),
                credential.payload.getClaim("name").asString(),
            )
        }
        challenge { _, _ -> call.respond(HttpStatusCode.Unauthorized, ApiError("unauthorized", "Valid Firebase ID token required")) }
    }
}
