package net.wiringbits.api.models.users

import net.wiringbits.api.models.*
import net.wiringbits.common.models.{McpApiToken, Password}
import play.api.libs.json.{Format, Json}
import sttp.tapir.{Schema, SchemaType}

object CreateMcpToken {

  case class Request(password: Password)

  case class Response(token: McpApiToken)

  implicit val createMcpTokenRequestFormat: Format[Request] = Json.format[Request]
  implicit val createMcpTokenRequestSchema: Schema[Request] = Schema
    .derived[Request]
    .name(Schema.SName("CreateMcpTokenRequest"))
    .description("The current password, required to confirm this sensitive action")
  implicit val mcpApiTokenSchema: Schema[McpApiToken] = Schema(SchemaType.SString())
  implicit val createMcpTokenResponseFormat: Format[Response] = Json.format[Response]
  implicit val createMcpTokenResponseSchema: Schema[Response] = Schema
    .derived[Response]
    .name(Schema.SName("CreateMcpTokenResponse"))
    .description("Response with the generated MCP API token")
}
