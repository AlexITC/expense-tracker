package net.wiringbits.api.endpoints

import net.wiringbits.api.models
import net.wiringbits.api.models.auth.{
  AuthenticatedSession,
  ExtendSession,
  GetCurrentUser,
  GetSessions,
  Login,
  Logout,
  LogoutEverywhere,
  LogoutOtherSessions,
  RevokeSession
}
import net.wiringbits.api.models.ErrorResponse
import net.wiringbits.common.models.{Captcha, Email, Name, Password}
import sttp.tapir.*
import sttp.tapir.json.play.*
import sttp.tapir.model.ServerRequest

import java.time.Instant
import java.util.UUID
import scala.concurrent.Future

object AuthEndpoints {
  private val baseEndpoint = endpoint
    .in("auth")
    .tag("Auth")
    .errorOut(errorResponseErrorOut)

  val login: Endpoint[Unit, Login.Request, ErrorResponse, (Login.Response, String), Any] =
    baseEndpoint.post
      .in("login")
      .in(
        jsonBody[Login.Request].example(
          Login.Request(
            email = Email.trusted("alexis@wiringbits.net"),
            password = Password.trusted("notSoWeakPassword"),
            captcha = Captcha.trusted("captcha")
          )
        )
      )
      .out(
        jsonBody[Login.Response]
          .description("Successful login")
          .example(
            Login.Response(
              id = UUID.fromString("3fa85f64-5717-4562-b3fc-2c963f66afa6"),
              name = Name.trusted("Alexis"),
              email = Email.trusted("alexis@wiringbits.net")
            )
          )
      )
      .out(setSessionHeader)
      .errorOut(oneOf(HttpErrors.badRequest))
      .summary("Log into the app")
      .description("Sets a session cookie to authenticate the following requests")

  def logout(implicit
      sessionHandler: ServerRequest => Future[AuthenticatedSession]
  ): Endpoint[Unit, Future[AuthenticatedSession], ErrorResponse, (Logout.Response, String), Any] =
    baseEndpoint.post
      .in("logout")
      .in(sessionAuth)
      .out(jsonBody[Logout.Response].description("Successful logout").example(Logout.Response()))
      .out(setSessionHeader)
      .errorOut(oneOf(HttpErrors.badRequest))
      .summary("Logout from the app")
      .description("Revokes the current session and clears the session cookie that's stored securely")

  def logoutEverywhere(implicit
      authHandler: ServerRequest => Future[UUID]
  ): Endpoint[Unit, Future[UUID], ErrorResponse, (LogoutEverywhere.Response, String), Any] =
    baseEndpoint.post
      .in("logout-everywhere")
      .in(userAuth)
      .out(
        jsonBody[LogoutEverywhere.Response]
          .description("Successfully signed out of every session")
          .example(LogoutEverywhere.Response())
      )
      .out(setSessionHeader)
      .errorOut(oneOf(HttpErrors.badRequest))
      .summary("Logout from every session")
      .description(
        "Revokes every session of the authenticated user, including this one, and clears this device's session cookie"
      )

  def getCurrentUser(implicit
      authHandler: ServerRequest => Future[UUID]
  ): Endpoint[Unit, Future[UUID], ErrorResponse, GetCurrentUser.Response, Any] =
    baseEndpoint.get
      .in("me")
      .in(userAuth)
      .out(
        jsonBody[GetCurrentUser.Response]
          .description("Got user details")
          .example(
            GetCurrentUser.Response(
              id = UUID.fromString("3fa85f64-5717-4562-b3fc-2c963f66afa6"),
              name = Name.trusted("Alexis"),
              email = Email.trusted("alexis@wiringbits.net"),
              createdAt = Instant.parse("2021-01-01T00:00:00Z")
            )
          )
      )
      .summary("Get the details for the authenticated user")

  // no cookie is set here, the cookie Max-Age is only set at login
  def extendSession(implicit
      sessionHandler: ServerRequest => Future[AuthenticatedSession]
  ): Endpoint[Unit, Future[AuthenticatedSession], ErrorResponse, ExtendSession.Response, Any] =
    baseEndpoint.post
      .in("extend-session")
      .in(sessionAuth)
      .out(
        jsonBody[ExtendSession.Response]
          .description("Session extended")
          .example(ExtendSession.Response(expiresOn = Instant.parse("2021-01-01T00:00:00Z")))
      )
      .errorOut(oneOf(HttpErrors.badRequest))
      .summary("Extend the current session")
      .description("Pushes the idle expiry of the current session forward, capped by its absolute max age")

  def logoutOtherSessions(implicit
      sessionHandler: ServerRequest => Future[AuthenticatedSession]
  ): Endpoint[Unit, Future[AuthenticatedSession], ErrorResponse, LogoutOtherSessions.Response, Any] =
    baseEndpoint.post
      .in("logout-other-sessions")
      .in(sessionAuth)
      .out(
        jsonBody[LogoutOtherSessions.Response]
          .description("Signed out of the other sessions")
          .example(LogoutOtherSessions.Response())
      )
      .errorOut(oneOf(HttpErrors.badRequest))
      .summary("Logout from every other session")
      .description("Revokes every session of the authenticated user except the current one")

  def getSessions(implicit
      sessionHandler: ServerRequest => Future[AuthenticatedSession]
  ): Endpoint[Unit, Future[AuthenticatedSession], ErrorResponse, GetSessions.Response, Any] =
    baseEndpoint.get
      .in("sessions")
      .in(sessionAuth)
      .out(
        jsonBody[GetSessions.Response]
          .description("Got the active sessions")
          .example(
            GetSessions.Response(
              List(
                GetSessions.Session(
                  id = UUID.fromString("3fa85f64-5717-4562-b3fc-2c963f66afa6"),
                  startedAt = Instant.parse("2021-01-01T00:00:00Z"),
                  lastSeenAt = Instant.parse("2021-01-02T00:00:00Z"),
                  expiresOn = Instant.parse("2021-01-09T00:00:00Z"),
                  current = true
                )
              )
            )
          )
      )
      .errorOut(oneOf(HttpErrors.badRequest))
      .summary("List the active sessions")
      .description("Lists the active sessions of the authenticated user, marking the one this request was made with")

  def revokeSession(implicit
      sessionHandler: ServerRequest => Future[AuthenticatedSession]
  ): Endpoint[Unit, (UUID, Future[AuthenticatedSession]), ErrorResponse, RevokeSession.Response, Any] =
    baseEndpoint.delete
      .in("sessions" / path[UUID]("sessionId"))
      .in(sessionAuth)
      .out(
        jsonBody[RevokeSession.Response]
          .description("Session revoked")
          .example(RevokeSession.Response())
      )
      .errorOut(oneOf(HttpErrors.badRequest))
      .summary("Revoke another session")
      .description("Signs out one of the authenticated user's other sessions, use logout to end the current one")

  def routes(implicit
      authHandler: ServerRequest => Future[UUID],
      sessionHandler: ServerRequest => Future[AuthenticatedSession]
  ): List[AnyEndpoint] = List(
    login,
    logout,
    logoutEverywhere,
    getCurrentUser,
    extendSession,
    logoutOtherSessions,
    getSessions,
    revokeSession
  )
}
