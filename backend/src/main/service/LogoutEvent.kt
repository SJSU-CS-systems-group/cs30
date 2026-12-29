package com.cs30.server.service

import com.cs30.server.models.LoginSession

/**
 * Published by [ApiTokenStore] right before loggedOutAt is persisted — synchronously, so a
 * listener that throws blocks the logout (loggedOutAt is never written) rather than just
 * observing it.
 *
 * [ipAddress] is where the student logged out from, or the session's login IP when the logout did
 * not come from the student (TTL expiry, or a TA ending the session).
 */
data class LogoutEvent(
    val session: LoginSession,
    val reason: String,
    val ipAddress: String = session.ipAddress,
)
