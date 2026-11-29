package net.wiringbits.repositories
import net.wiringbits.repositories.support.ConstraintViolations

import net.wiringbits.common.models.{Email, Name}
import net.wiringbits.config.UserTokensConfig
import net.wiringbits.executors.DatabaseExecutionContext
import net.wiringbits.models.jobs.{BackgroundJobPayload, BackgroundJobStatus, BackgroundJobType}
import net.wiringbits.repositories.daos.{BackgroundJobDAO, UserTokensDAO, UsersDAO}
import net.wiringbits.repositories.models.*
import net.wiringbits.util.EmailMessage
import play.api.db.Database

import java.sql.Connection
import java.time.Clock
import java.time.temporal.ChronoUnit
import java.util.UUID
import javax.inject.Inject
import scala.concurrent.Future

class UsersRepository @Inject() (
    database: Database,
    userTokensConfig: UserTokensConfig
)(implicit
    ec: DatabaseExecutionContext,
    clock: Clock
) {

  def create(request: User.CreateUser): Future[Unit] = Future {
    ConstraintViolations.translating("users_email_unique" -> "The email is not available") {
      val createToken = UserToken.Create(
        id = UUID.randomUUID(),
        token = request.verifyEmailToken,
        tokenType = UserTokenType.EmailVerification,
        createdAt = clock.instant(),
        expiresAt = clock.instant().plus(userTokensConfig.emailVerificationExp.toHours, ChronoUnit.HOURS),
        userId = request.id
      )

      database.withTransaction { implicit conn =>
        UsersDAO.create(request, clock.instant())
        UserTokensDAO.create(createToken)
      }
    }
  }

  def all(): Future[List[User]] = Future {
    database.withConnection { implicit conn =>
      UsersDAO.all()
    }
  }

  def find(email: Email): Future[Option[User]] = Future {
    database.withConnection { implicit conn =>
      UsersDAO.find(email)
    }
  }

  def find(userId: UUID): Future[Option[User]] = Future {
    database.withConnection { implicit conn =>
      UsersDAO.find(userId)
    }
  }

  def update(userId: UUID, name: Name): Future[Unit] = Future {
    database.withTransaction { implicit conn =>
      UsersDAO.updateName(userId, name)
    }
  }

  def findHashedPassword(userId: UUID): Future[Option[String]] = Future {
    database.withConnection { implicit conn =>
      UsersDAO.findHashedPassword(userId)
    }
  }

  def updatePassword(userId: UUID, password: String, emailMessage: EmailMessage): Future[Int] = Future {
    database.withTransaction { implicit conn =>
      UsersDAO.resetPassword(userId, password)
      UserTokensDAO.deleteAll(userId)
      sendEmailLater(userId, emailMessage)
      UsersDAO.bumpSessionVersion(userId)
    }
  }

  def logoutEverywhere(userId: UUID): Future[Int] = Future {
    database.withTransaction { implicit conn =>
      UsersDAO.bumpSessionVersion(userId)
    }
  }

  def verify(userId: UUID, tokenId: UUID, emailMessage: EmailMessage): Future[Unit] = Future {
    database.withTransaction { implicit conn =>
      UsersDAO.verify(userId, clock.instant())
      UserTokensDAO.delete(tokenId = tokenId, userId = userId)
      sendEmailLater(userId, emailMessage)
    }
  }

  def resetPassword(userId: UUID, password: String, emailMessage: EmailMessage): Future[Unit] = Future {
    database.withTransaction { implicit conn =>
      UsersDAO.resetPassword(userId, password)
      UserTokensDAO.deleteAll(userId)
      val _ = UsersDAO.bumpSessionVersion(userId)
      sendEmailLater(userId, emailMessage)
    }
  }

  /** Queues a notification for the user, for events that don't change anything in the users tables. */
  def sendEmail(userId: UUID, emailMessage: EmailMessage): Future[Unit] = Future {
    database.withTransaction { implicit conn =>
      sendEmailLater(userId, emailMessage)
    }
  }

  private def sendEmailLater(userId: UUID, emailMessage: EmailMessage)(implicit conn: Connection): Unit = {
    val userOpt = UsersDAO.find(userId)
    userOpt.foreach { user =>
      val payload = BackgroundJobPayload.SendEmail(
        email = user.email,
        subject = emailMessage.subject,
        body = emailMessage.body
      )
      val createNotification = BackgroundJobData.Create(
        id = UUID.randomUUID(),
        `type` = BackgroundJobType.SendEmail,
        payload = payload,
        status = BackgroundJobStatus.Pending,
        executeAt = clock.instant(),
        createdAt = clock.instant(),
        updatedAt = clock.instant()
      )

      BackgroundJobDAO.create(createNotification)
    }
  }
}
