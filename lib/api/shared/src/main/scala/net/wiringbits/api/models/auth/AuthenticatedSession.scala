package net.wiringbits.api.models.auth

import java.util.UUID

/** The user and the server-side session a request was authenticated with. */
case class AuthenticatedSession(userId: UUID, sessionId: UUID)
