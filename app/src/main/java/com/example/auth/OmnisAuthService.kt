package com.example.auth

import android.content.Context
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * RBAC Role Schéma:
 * Delegováno na polymorfní UserAuthorizationStrategy.
 */
enum class UserRole(val roleName: String, val level: Int) {
    ADMIN_OPERATOR("Admin / Operátor", 2),
    STANDARD_USER("Běžný Uživatel", 1);

    fun canAccessSystemActions(): Boolean =
        UserAuthorizationStrategyRegistry.getStrategy(this).canAccessSystemActions()

    fun canAccessDevDiagnostic(): Boolean =
        UserAuthorizationStrategyRegistry.getStrategy(this).canAccessDevDiagnostic()

    fun canModifySystemState(): Boolean =
        UserAuthorizationStrategyRegistry.getStrategy(this).canModifySystemState()
}

data class AuthSession(
    val token: String,
    val username: String,
    val role: UserRole,
<<<<<<< HEAD
    val createdAt: Long = System.currentTimeMillis()
=======
    val createdAt: Long = System.currentTimeMillis(),
    val email: String = "",
    val displayName: String = username
>>>>>>> origin/main
)

object OmnisAuthService {
    private val authManager = AuthenticationManager.instance

    private val _currentSession = MutableStateFlow<AuthSession?>(null)
    val currentSession: StateFlow<AuthSession?> = _currentSession.asStateFlow()

    private val _currentUserRole = MutableStateFlow(UserRole.STANDARD_USER)
    val currentUserRole: StateFlow<UserRole> = _currentUserRole.asStateFlow()

    private val _isAuthenticated = MutableStateFlow(false)
    val isAuthenticated: StateFlow<Boolean> = _isAuthenticated.asStateFlow()

    private val _authNotice = MutableStateFlow<String?>(null)
    val authNotice: StateFlow<String?> = _authNotice.asStateFlow()

    private var isEventBusListening = false
    private var serviceScope: CoroutineScope? = null

    fun clearAuthNotice() {
        _authNotice.value = null
    }

    fun cleanup() {
        serviceScope?.let {
            if (it.isActive) {
                it.coroutineContext[kotlinx.coroutines.Job]?.cancel()
            }
        }
        serviceScope = null
        isEventBusListening = false
        _currentSession.value = null
        _currentUserRole.value = UserRole.STANDARD_USER
        _isAuthenticated.value = false
        _authNotice.value = null
    }

    fun init(context: Context) {
        val appContext = context.applicationContext
        val session = authManager.restoreSession(appContext)
        if (session != null) {
            _currentSession.value = session
            _currentUserRole.value = session.role
            _isAuthenticated.value = true
        } else {
            _currentSession.value = null
            _currentUserRole.value = UserRole.STANDARD_USER
            _isAuthenticated.value = false
        }

        if (!isEventBusListening) {
            isEventBusListening = true
            val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main + kotlinx.coroutines.SupervisorJob())
            serviceScope = scope
            scope.launch {
                com.example.auth.jwt.AuthEventBus.events.collect { event ->
                    when (event) {
                        is com.example.auth.jwt.AuthEvent.SessionExpired -> {
                            logout(appContext)
                            _authNotice.value = "Relace ukončena (401): ${event.reason}"
                        }
                        is com.example.auth.jwt.AuthEvent.Unauthorized -> {
                            logout(appContext)
                            _authNotice.value = "Neautorizovaný přístup (401) k ${event.path}: ${event.reason}"
                        }
                        is com.example.auth.jwt.AuthEvent.AccessDenied -> {
                            logout(appContext)
                            _authNotice.value = "Přístup zamítnut (403): ${event.reason}"
                        }
                    }
                }
            }
        }
    }

    /**
     * Autentizace uživatele s tokenovou generací a RBAC autorizací skrze Strategy Pattern.
     */
    fun login(context: Context, username: String, secret: String, roleRequested: UserRole): Boolean {
        return when (val result = authManager.login(context, username, secret, roleRequested)) {
            is AuthResult.Success -> {
                _currentSession.value = result.session
                _currentUserRole.value = result.session.role
                _isAuthenticated.value = true
                true
            }
            is AuthResult.PendingApproval,
            is AuthResult.Failure -> false
        }
    }

    /**
     * Bezpečné přihlášení s ověřením hesla vůči backendu a uložením šifrované relace.
     */
    suspend fun loginWithDb(
        context: Context,
        username: String,
        secret: String
    ): AuthResult {
        val result = UserAuthService.instance.login(username, secret)
        if (result is AuthResult.Success) {
            _currentSession.value = result.session
            _currentUserRole.value = result.session.role
            _isAuthenticated.value = true
            authManager.saveExternalSession(context, result.session)
        }
        return result
    }

    /**
     * Registrace nového uživatele s rolí autoritativně přiřazenou backendem (STANDARD_USER).
     */
    suspend fun register(
        context: Context,
        username: String,
        secret: String,
        email: String = ""
    ): RegistrationResult {
        val resolvedEmail = if (email.contains("@") && email.contains(".")) email.trim() else "${username.trim()}@omnis.ai"
        val result = UserAuthService.instance.register(username.trim(), resolvedEmail, secret)
        if (result is RegistrationResult.Success) {
            val assignedRole = try {
                UserRole.valueOf(result.user.role)
            } catch (_: Exception) {
                UserRole.STANDARD_USER
            }
            val session = AuthSession(
                token = result.token,
                username = result.user.username,
<<<<<<< HEAD
                role = assignedRole
=======
                role = assignedRole,
                email = resolvedEmail,
                displayName = result.user.username
>>>>>>> origin/main
            )
            _currentSession.value = session
            _currentUserRole.value = session.role
            _isAuthenticated.value = true
            authManager.saveExternalSession(context, session)
        }
        return result
    }

    fun logout(context: Context) {
        val appContext = context.applicationContext
        UserAuthService.instance.logout(appContext)
        authManager.logout(appContext)
<<<<<<< HEAD
        serviceScope?.let { scope ->
        }
=======
>>>>>>> origin/main
        _currentSession.value = null
        _currentUserRole.value = UserRole.STANDARD_USER
        _isAuthenticated.value = false
    }

<<<<<<< HEAD
    suspend fun loginWithGoogle(
        context: Context,
        idToken: String = "",
        googleAccount: GoogleAccountInfo? = null
    ): AuthResult {
        val fallbackId = googleAccount?.email?.takeIf { it.isNotBlank() }
            ?: idToken.takeIf { it.isNotBlank() }
            ?: return AuthResult.Failure("Google OAuth je vypnuto; pouzijte prihlaseni e-mailem nebo uzivatelskym jmenem.")
        return loginWithDb(context = context, username = fallbackId, secret = idToken)
    }

=======
>>>>>>> origin/main
    @androidx.annotation.VisibleForTesting
    fun setRoleForTesting(role: UserRole) {
        if (!com.example.BuildConfig.DEBUG && !com.example.data.DatabaseConfig.isTesting) {
            throw SecurityException("setRoleForTesting is strictly prohibited in release builds")
        }
        _currentUserRole.value = role
        _isAuthenticated.value = true
    }
}
