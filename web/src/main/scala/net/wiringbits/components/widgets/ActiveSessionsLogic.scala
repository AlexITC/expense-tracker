package net.wiringbits.components.widgets

import net.wiringbits.api.models.auth.GetSessions

import java.time.format.DateTimeFormatter
import java.time.{Duration, Instant, ZoneId}

object ActiveSessionsLogic {

  private val signedInFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")

  def newestFirst(sessions: List[GetSessions.Session]): List[GetSessions.Session] =
    sessions.sortBy(_.startedAt).reverse

  def signedInText(startedAt: Instant, zone: ZoneId): String =
    signedInFormatter.format(startedAt.atZone(zone))

  // The server only moves lastSeenAt about once an hour, so finer labels would be misleading
  def lastActiveText(lastSeenAt: Instant, now: Instant): String = {
    val elapsed = Duration.between(lastSeenAt, now)
    val hours = elapsed.toHours
    if (hours < 1) "Within the last hour"
    else if (hours < 24) plural(hours, "hour")
    else plural(elapsed.toDays, "day")
  }

  private def plural(n: Long, unit: String): String =
    if (n == 1) s"1 $unit ago" else s"$n ${unit}s ago"
}
