package net.wiringbits.repositories

import net.wiringbits.executors.DatabaseExecutionContext
import net.wiringbits.repositories.daos.TelegramDAO
import net.wiringbits.repositories.models.TelegramReceipt
import play.api.db.Database

import java.time.Clock
import java.util.UUID
import javax.inject.Inject
import scala.concurrent.Future

class TelegramReceiptRepository @Inject() (database: Database)(implicit ec: DatabaseExecutionContext, clock: Clock) {

  def create(id: UUID, receiptId: UUID, chatId: Long, expenseMessageId: Option[Long] = None): Future[Unit] = Future {
    database.withTransaction { implicit conn =>
      TelegramDAO.createReceipt(
        id = id,
        receiptId = receiptId,
        chatId = chatId,
        expenseMessageId = expenseMessageId,
        createdAt = clock.instant()
      )
    }
  }

  def findByReceiptId(receiptId: UUID): Future[Option[TelegramReceipt]] = Future {
    database.withConnection { implicit conn =>
      TelegramDAO.findReceiptByReceiptId(receiptId)
    }
  }

  def findByExpenseId(expenseId: UUID): Future[Option[TelegramReceipt]] = Future {
    database.withConnection { implicit conn =>
      TelegramDAO.findReceiptByExpenseId(expenseId)
    }
  }

  def findByReceiptId(receiptId: UUID, userId: UUID): Future[Option[TelegramReceipt]] = Future {
    database.withConnection { implicit conn =>
      TelegramDAO.findReceiptByReceiptIdForUser(receiptId = receiptId, userId = userId)
    }
  }

  def findByExpenseId(expenseId: UUID, userId: UUID): Future[Option[TelegramReceipt]] = Future {
    database.withConnection { implicit conn =>
      TelegramDAO.findReceiptByExpenseIdForUser(expenseId = expenseId, userId = userId)
    }
  }

  def updateExpenseMessageId(id: UUID, messageId: Long): Future[Unit] = Future {
    database.withTransaction { implicit conn =>
      TelegramDAO.updateReceiptExpenseMessageId(id, messageId, clock.instant())
    }
  }
}
