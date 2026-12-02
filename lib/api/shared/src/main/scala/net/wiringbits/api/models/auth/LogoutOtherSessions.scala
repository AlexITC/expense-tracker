package net.wiringbits.api.models.auth

import play.api.libs.json.{Format, Json}
import sttp.tapir.Schema

object LogoutOtherSessions {
  case class Response(noData: String = "")

  implicit val logoutOtherSessionsResponseFormat: Format[Response] = Json.format[Response]

  implicit val logoutOtherSessionsResponseSchema: Schema[Response] = Schema
    .derived[Response]
    .name(Schema.SName("LogoutOtherSessionsResponse"))
    .description("Response after logging out of every session except the current one")
}
