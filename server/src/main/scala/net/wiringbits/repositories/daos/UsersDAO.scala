package net.wiringbits.repositories.daos

import net.wiringbits.common.models.{Email, Name}
import net.wiringbits.repositories.models.User

import java.sql.Connection
import java.time.Instant
import java.util.UUID

object UsersDAO {

  import anorm.*

  def create(request: User.CreateUser, createdAt: Instant)(implicit conn: Connection): Unit = {
    val _ = SQL"""
        INSERT INTO users
          (user_id, name, email, password, created_at, session_version)
        VALUES (
          ${request.id.toString}::UUID,
          ${request.name.string},
          ${request.email.string},
          ${request.hashedPassword},
          $createdAt,
          0
        )
        """
      .execute()
  }

  def all()(implicit conn: Connection): List[User] = {
    SQL"""
        SELECT user_id, name, email, created_at, verified_on, session_version
        FROM users
        """.as(userParser.*)
  }

  def find(email: Email)(implicit conn: Connection): Option[User] = {
    SQL"""
        SELECT user_id, name, email, created_at, verified_on, session_version
        FROM users
        WHERE email = ${email.string}::CITEXT
        """.as(userParser.singleOpt)
  }

  def find(userId: UUID)(implicit conn: Connection): Option[User] = {
    SQL"""
        SELECT user_id, name, email, created_at, verified_on, session_version
        FROM users
        WHERE user_id = ${userId.toString}::UUID
        """.as(userParser.singleOpt)
  }

  def updateName(userId: UUID, name: Name)(implicit conn: Connection): Unit = {
    val updated = SQL"""
      UPDATE users
      SET name = ${name.string}
      WHERE user_id = ${userId.toString}::UUID
    """.executeUpdate()
    if (updated == 0) throw new RuntimeException("User not found")
  }

  def verify(userId: UUID, verifiedOn: Instant)(implicit conn: Connection): Unit = {
    val updated = SQL"""
      UPDATE users
      SET verified_on = $verifiedOn
      WHERE user_id = ${userId.toString}::UUID
    """.executeUpdate()
    if (updated == 0) throw new RuntimeException("User not found")
  }

  def resetPassword(userId: UUID, password: String)(implicit conn: Connection): Unit = {
    val updated = SQL"""
      UPDATE users
      SET password = $password
      WHERE user_id = ${userId.toString}::UUID
    """.executeUpdate()
    if (updated == 0) throw new RuntimeException("User not found")
  }

  def findUserForUpdate(userId: UUID)(implicit conn: Connection): Option[User] = {
    SQL"""
        SELECT user_id, name, email, created_at, verified_on, session_version
        FROM users
        WHERE user_id = ${userId.toString}::UUID
        FOR UPDATE NOWAIT
        """.as(userParser.singleOpt)
  }

  // The hash is not part of the User read, only the code verifying a password asks for it.
  def findHashedPassword(userId: UUID)(implicit conn: Connection): Option[String] = {
    SQL"""
        SELECT password
        FROM users
        WHERE user_id = ${userId.toString}::UUID
        """.as(SqlParser.str("password").singleOpt)
  }

  def bumpSessionVersion(userId: UUID)(implicit conn: Connection): Int = {
    SQL"""
      UPDATE users
      SET session_version = session_version + 1
      WHERE user_id = ${userId.toString}::UUID
      RETURNING session_version
    """.as(SqlParser.int("session_version").singleOpt).getOrElse(throw new RuntimeException("User not found"))
  }
}
