package controllers

import controllers.common.PlayPostgresSpec
import net.wiringbits.filters.OriginCheckFilter
import play.api.libs.json.Json
import play.api.mvc.Results
import play.api.test.FakeRequest
import play.api.test.Helpers.*

import java.util.UUID
import scala.concurrent.Future

class OriginCheckFilterSpec extends PlayPostgresSpec {

  private val allowedOrigin = "http://localhost:8080"
  private val evilOrigin = "https://evil.example.com"

  // Called directly, otherwise the CORS filter would answer first for requests with a foreign Origin
  private def filterStatus(method: String, headers: (String, String)*): Int = {
    val filter = app.injector.instanceOf[OriginCheckFilter]
    val request = FakeRequest(method, "/anything").withHeaders(headers*)
    status(filter(_ => Future.successful(Results.Ok))(request))
  }

  "the origin check" should {
    "reject a non-GET request from a foreign Origin" in {
      filterStatus("POST", "Origin" -> evilOrigin) must be(FORBIDDEN)
    }

    "reject a non-GET request from the opaque null Origin" in {
      filterStatus("POST", "Origin" -> "null") must be(FORBIDDEN)
    }

    "reject a non-GET request from a foreign Referer when there is no Origin" in {
      filterStatus("DELETE", "Referer" -> s"$evilOrigin/page?x=1") must be(FORBIDDEN)
    }

    "reject an unparseable Referer" in {
      filterStatus("POST", "Referer" -> "not a url") must be(FORBIDDEN)
    }

    "reject an Origin that only looks like an allowed one" in {
      filterStatus("PUT", "Origin" -> s"$allowedOrigin.evil.example.com") must be(FORBIDDEN)
    }

    "reject a foreign Origin even if the Referer is allowed" in {
      filterStatus("POST", "Origin" -> evilOrigin, "Referer" -> s"$allowedOrigin/") must be(FORBIDDEN)
    }

    "let a non-GET request from an allowed Origin through" in {
      filterStatus("POST", "Origin" -> allowedOrigin) must be(OK)
    }

    "let a non-GET request from an allowed Referer through" in {
      filterStatus("POST", "Referer" -> s"$allowedOrigin/some/page") must be(OK)
    }

    "let a non-GET request without Origin and Referer through" in {
      filterStatus("POST") must be(OK)
    }

    "not check GET requests" in {
      filterStatus("GET", "Origin" -> evilOrigin) must be(OK)
    }

    "be applied to the Play routes" in {
      val request = FakeRequest("PUT", s"/telegram/webapp/expenses/${UUID.randomUUID()}")
        .withHeaders("Referer" -> s"$evilOrigin/")
        .withTextBody("x")
      status(route(app, request).value) must be(FORBIDDEN)
    }

    "be applied to the Tapir routes" in {
      val request =
        FakeRequest("POST", "/auth/login").withHeaders("Referer" -> s"$evilOrigin/").withJsonBody(Json.obj())
      status(route(app, request).value) must be(FORBIDDEN)
    }
  }

  "the session cookie" should {
    "be configured with an explicit SameSite" in {
      app.configuration.get[String]("play.http.session.sameSite") must be("lax")
    }
  }

  "the response headers" should {
    "deny framing and sniffing by default" in {
      val result = route(app, FakeRequest("GET", "/health")).value
      header("Content-Security-Policy", result).value must be("frame-ancestors 'none'")
      header("X-Content-Type-Options", result).value must be("nosniff")
      header("X-Frame-Options", result) must be(None)
    }

    "let Telegram's web clients frame the mini app" in {
      val result = route(app, FakeRequest("GET", "/telegram/webapp")).value
      header("Content-Security-Policy", result).value must be(controllers.TelegramWebAppController.FrameAncestors)
      header("X-Frame-Options", result) must be(None)
    }
  }
}
