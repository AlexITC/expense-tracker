package net.wiringbits.config

import play.api.Configuration

import scala.concurrent.duration.FiniteDuration

case class SessionsConfig(idleTimeout: FiniteDuration, extendEvery: FiniteDuration, maxAge: FiniteDuration)

object SessionsConfig {

  def apply(conf: Configuration): SessionsConfig = {
    val idleTimeout = conf.get[FiniteDuration]("idleTimeout")
    val extendEvery = conf.get[FiniteDuration]("extendEvery")
    val maxAge = conf.get[FiniteDuration]("maxAge")

    SessionsConfig(idleTimeout = idleTimeout, extendEvery = extendEvery, maxAge = maxAge)
  }
}
