package net.wiringbits.filters

import org.apache.pekko.stream.Materializer
import org.slf4j.LoggerFactory
import play.api.Configuration
import play.api.libs.json.Json
import play.api.mvc.*

import java.net.URI
import javax.inject.{Inject, Singleton}
import scala.concurrent.{ExecutionContext, Future}
import scala.util.Try

/** CSRF protection for the cookie session: a state-changing request carrying an Origin (or Referer) that isn't one of
  * the allowed origins is rejected. Browsers always send Origin on cross-origin non-GET requests and scripts can't
  * forge it.
  *
  * Requests with neither header are let through because they don't come from a browser page (bot webhooks, MCP clients,
  * curl).
  */
@Singleton
class OriginCheckFilter @Inject() (config: Configuration)(implicit val mat: Materializer, ec: ExecutionContext)
    extends Filter {

  private val logger = LoggerFactory.getLogger(this.getClass)

  // The same allowlist used by the CORS filter
  private val allowedOrigins: Set[String] =
    config.get[Seq[String]]("play.filters.cors.allowedOrigins").map(OriginCheckFilter.normalize).toSet

  private val safeMethods = Set("GET", "HEAD", "OPTIONS")

  override def apply(next: RequestHeader => Future[Result])(request: RequestHeader): Future[Result] = {
    if (safeMethods.contains(request.method) || isAllowed(request)) {
      next(request)
    } else {
      logger.warn(
        s"Rejected ${request.method} ${request.path}, origin = ${request.headers
            .get("Origin")}, referer = ${request.headers.get("Referer")}"
      )
      Future.successful(Results.Forbidden(Json.obj("error" -> "Invalid request origin")))
    }
  }

  private def isAllowed(request: RequestHeader): Boolean = {
    request.headers.get("Origin") match {
      case Some(origin) => allowedOrigins.contains(OriginCheckFilter.normalize(origin))
      case None =>
        request.headers.get("Referer") match {
          case Some(referer) => OriginCheckFilter.originOf(referer).exists(allowedOrigins.contains)
          case None => true
        }
    }
  }
}

object OriginCheckFilter {
  private[filters] def normalize(origin: String): String = origin.trim.toLowerCase.stripSuffix("/")

  /** scheme://host[:port] of the given url, if it has one */
  private[filters] def originOf(url: String): Option[String] = {
    Try(new URI(url.trim)).toOption.flatMap { uri =>
      for {
        scheme <- Option(uri.getScheme)
        host <- Option(uri.getHost)
      } yield {
        val port = if (uri.getPort == -1) "" else s":${uri.getPort}"
        normalize(s"$scheme://$host$port")
      }
    }
  }
}
