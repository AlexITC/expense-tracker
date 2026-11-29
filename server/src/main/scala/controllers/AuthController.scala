package controllers

import net.wiringbits.actions.auth.{GetUserAction, LoginAction, LogoutEverywhereAction, ManageSessionsAction}
import net.wiringbits.api.endpoints.AuthEndpoints
import net.wiringbits.api.models.*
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
import org.slf4j.LoggerFactory
import sttp.capabilities.WebSockets
import sttp.capabilities.pekko.PekkoStreams
import sttp.tapir.server.ServerEndpoint

import java.util.UUID
import javax.inject.Inject
import scala.concurrent.{ExecutionContext, Future}

class AuthController @Inject() (
    loginAction: LoginAction,
    getUserAction: GetUserAction,
    logoutEverywhereAction: LogoutEverywhereAction,
    manageSessionsAction: ManageSessionsAction,
    playTapirBridge: PlayTapirBridge
)(implicit ec: ExecutionContext, sessionAuthenticator: SessionAuthenticator) {
  private val logger = LoggerFactory.getLogger(this.getClass)

  private def login(body: Login.Request): Future[Either[ErrorResponse, (Login.Response, String)]] =
    handleRequest {
      logger.info(s"Login API: ${body.email}")
      for {
        (response, token) <- loginAction(body)
        cookieEncoded <- playTapirBridge.setSession(token)
      } yield Right(response, cookieEncoded)
    }

  private def me(userIdF: Future[UUID]): Future[Either[ErrorResponse, GetCurrentUser.Response]] =
    handleRequest {
      for {
        userId <- userIdF
        _ = logger.info(s"Get user info: $userId")
        response <- getUserAction(userId)
      } yield Right(response)
    }

  private def logout(
      sessionF: Future[AuthenticatedSession]
  ): Future[Either[ErrorResponse, (Logout.Response, String)]] =
    handleRequest {
      for {
        session <- sessionF
        _ = logger.info(s"Logout: ${session.userId}")
        // only this device's session is revoked, other sessions stay valid
        _ <- manageSessionsAction.logout(session)
        header <- playTapirBridge.clearSession()
      } yield Right(Logout.Response(), header)
    }

  private def logoutEverywhere(
      userIdF: Future[UUID]
  ): Future[Either[ErrorResponse, (LogoutEverywhere.Response, String)]] =
    handleRequest {
      for {
        userId <- userIdF
        _ = logger.info(s"Logout everywhere: $userId")
        _ <- logoutEverywhereAction(userId)
        header <- playTapirBridge.clearSession()
      } yield Right(LogoutEverywhere.Response(), header)
    }

  private def extendSession(
      sessionF: Future[AuthenticatedSession]
  ): Future[Either[ErrorResponse, ExtendSession.Response]] =
    handleRequest {
      for {
        session <- sessionF
        _ = logger.info(s"Extend session: ${session.userId}")
        response <- manageSessionsAction.extend(session)
      } yield Right(response)
    }

  private def logoutOtherSessions(
      sessionF: Future[AuthenticatedSession]
  ): Future[Either[ErrorResponse, LogoutOtherSessions.Response]] =
    handleRequest {
      for {
        session <- sessionF
        _ = logger.info(s"Logout other sessions: ${session.userId}")
        _ <- manageSessionsAction.logoutOthers(session)
      } yield Right(LogoutOtherSessions.Response())
    }

  private def getSessions(
      sessionF: Future[AuthenticatedSession]
  ): Future[Either[ErrorResponse, GetSessions.Response]] =
    handleRequest {
      for {
        session <- sessionF
        _ = logger.info(s"Get sessions: ${session.userId}")
        response <- manageSessionsAction.list(session)
      } yield Right(response)
    }

  private def revokeSession(
      sessionId: UUID,
      sessionF: Future[AuthenticatedSession]
  ): Future[Either[ErrorResponse, RevokeSession.Response]] =
    handleRequest {
      for {
        session <- sessionF
        _ = logger.info(s"Revoke session: ${session.userId}")
        _ <- manageSessionsAction.revoke(session = session, sessionId = sessionId)
      } yield Right(RevokeSession.Response())
    }

  def routes: List[ServerEndpoint[PekkoStreams & WebSockets, Future]] = {
    List(
      AuthEndpoints.login.serverLogic(login),
      AuthEndpoints.getCurrentUser.serverLogic(me),
      AuthEndpoints.logout.serverLogic(logout),
      AuthEndpoints.logoutEverywhere.serverLogic(logoutEverywhere),
      AuthEndpoints.extendSession.serverLogic(extendSession),
      AuthEndpoints.logoutOtherSessions.serverLogic(logoutOtherSessions),
      AuthEndpoints.getSessions.serverLogic(getSessions),
      AuthEndpoints.revokeSession.serverLogic(revokeSession)
    )
  }
}
