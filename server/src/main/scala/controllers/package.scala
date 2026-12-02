import net.wiringbits.actions.auth.ValidateSessionAction
import net.wiringbits.api.models.{ErrorResponse, errorResponseFormat}
import net.wiringbits.api.models.auth.AuthenticatedSession
import org.slf4j.LoggerFactory
import play.api.mvc.request.DefaultRequestFactory
import play.api.mvc.{CookieHeaderEncoding, RequestHeader, Session}
import sttp.tapir.model.ServerRequest

import java.util.UUID
import javax.inject.Inject
import scala.concurrent.{ExecutionContext, Future}
import scala.util.control.NonFatal

package object controllers {
  private val logger = LoggerFactory.getLogger(this.getClass)

  class PlayTapirBridge @Inject() (
      requestFactory: DefaultRequestFactory,
      cookieHeaderEncoding: CookieHeaderEncoding
  )(implicit ec: ExecutionContext) {
    // the cookie carries only the raw session token, the server keeps its hash in the sessions table
    def setSession(token: String): Future[String] = Future {
      val session = Session(Map("sid" -> token))
      val playCookie = requestFactory.sessionBaker.encodeAsCookie(session)
      cookieHeaderEncoding.encodeSetCookieHeader(List(playCookie))
    }

    def clearSession(): Future[String] = Future {
      val encoded = requestFactory.sessionBaker.discard.toCookie
      cookieHeaderEncoding.encodeSetCookieHeader(List(encoded))
    }
  }

  class SessionAuthenticator @Inject() (validateSessionAction: ValidateSessionAction)(implicit ec: ExecutionContext) {

    // This is the way to access the play request from tapir, we need it to extract the play session
    // the result has to be a Future, because we want to handle the exception in the controllers
    // tapir exposes the underlying request as Any, so reaching the Play RequestHeader needs a cast.
    @SuppressWarnings(Array("org.wartremover.warts.AsInstanceOf"))
    implicit val sessionHandler: ServerRequest => Future[AuthenticatedSession] = serverRequest =>
      val session = serverRequest.underlying
        .asInstanceOf[RequestHeader]
        .session

      // a cookie without a sid carries no session and is rejected
      def tokenFromCookie = Future {
        session.get("sid").getOrElse(throw new RuntimeException("Invalid or missing authentication"))
      }

      tokenFromCookie
        .flatMap(validateSessionAction.apply)
        .recover { case NonFatal(_) =>
          throw new RuntimeException("Unauthorized: Invalid or missing authentication")
        }

    implicit val authHandler: ServerRequest => Future[UUID] = serverRequest =>
      sessionHandler(serverRequest).map(_.userId)
  }

  // Tapir endpoints take the authentication handlers implicitly, controllers only declare the authenticator.
  implicit def authHandler(implicit authenticator: SessionAuthenticator): ServerRequest => Future[UUID] =
    authenticator.authHandler

  implicit def sessionHandler(implicit
      authenticator: SessionAuthenticator
  ): ServerRequest => Future[AuthenticatedSession] =
    authenticator.sessionHandler

  def handleRequest[R](
      block: Future[Right[ErrorResponse, R]]
  )(implicit ec: ExecutionContext): Future[Either[ErrorResponse, R]] = {
    block.recover(errorHandler)
  }

  def errorHandler[R]: PartialFunction[Throwable, Left[ErrorResponse, R]] = {
    // rendering any error this way should be enough for a while
    case NonFatal(ex) =>
      // debug level used because this includes any validation error as well as server errors
      logger.debug(s"Error response while handling a request: ${ex.getMessage}", ex)
      Left(ErrorResponse(ex.getMessage))
  }
}
