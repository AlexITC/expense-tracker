package net.wiringbits.actions.telegram

import com.github.f4b6a3.uuid.UuidCreator
import net.wiringbits.actions.telegram.UpsertTelegramWebAppExpenseAction.Error
import net.wiringbits.apis.TelegramApi
import net.wiringbits.common.models.CategoryName
import net.wiringbits.config.WebAppConfig
import net.wiringbits.repositories.models.{Expense, ExpenseCategorySplit}
import net.wiringbits.repositories.{
  CategoriesRepository,
  ExpensesRepository,
  MerchantsRepository,
  ReceiptRepository,
  TelegramReceiptRepository
}
import net.wiringbits.services.DocumentTelegramNotifier
import org.slf4j.LoggerFactory

import java.time.{Clock, LocalDate, LocalTime}
import java.util.UUID
import javax.inject.Inject
import scala.concurrent.{ExecutionContext, Future}

object UpsertTelegramWebAppExpenseAction {
  sealed trait Error
  object Error {
    case class Invalid(message: String) extends Error
  }
}

class UpsertTelegramWebAppExpenseAction @Inject() (
    merchantsRepository: MerchantsRepository,
    categoriesRepository: CategoriesRepository,
    expensesRepository: ExpensesRepository,
    receiptRepository: ReceiptRepository,
    telegramReceiptRepository: TelegramReceiptRepository,
    notifier: DocumentTelegramNotifier,
    webAppConfig: WebAppConfig
)(implicit ec: ExecutionContext, clock: Clock) {

  private val logger = LoggerFactory.getLogger(this.getClass)

  def apply(
      userId: UUID,
      expenseId: UUID,
      receiptId: Option[UUID],
      amount: BigDecimal,
      date: LocalDate,
      merchantName: Option[String],
      category: Option[String],
      notes: Option[String]
  ): Future[Either[Error, Unit]] = {
    val normalizedMerchantName = merchantName.map(_.trim).filter(_.nonEmpty)
    validate(merchantName = normalizedMerchantName, amount = amount, category = category, notes = notes) match {
      case Left(msg) => Future.successful(Left(Error.Invalid(msg)))
      case Right(()) =>
        expensesRepository.find(id = expenseId, userId = userId).flatMap {
          case Some(existing) =>
            updateExpense(
              userId = userId,
              existing = existing,
              amount = amount,
              date = date,
              merchantName = normalizedMerchantName,
              category = category,
              notes = notes
            )
          case None =>
            receiptId match {
              case None =>
                create(
                  userId = userId,
                  expenseId = expenseId,
                  receiptId = None,
                  amount = amount,
                  date = date,
                  merchantName = normalizedMerchantName,
                  category = category,
                  notes = notes
                )
              case Some(rid) =>
                receiptRepository.find(id = rid, userId = userId).flatMap {
                  case None => Future.successful(Left(Error.Invalid("Receipt not found")))
                  // A reloaded page submits a fresh expense id, so an already linked receipt updates its expense
                  case Some(receipt) =>
                    receipt.expenseId match {
                      case Some(linkedId) =>
                        expensesRepository.find(id = linkedId, userId = userId).flatMap {
                          case None => Future.successful(Left(Error.Invalid("Receipt not found")))
                          case Some(existing) =>
                            updateExpense(
                              userId = userId,
                              existing = existing,
                              amount = amount,
                              date = date,
                              merchantName = normalizedMerchantName,
                              category = category,
                              notes = notes
                            )
                        }
                      case None =>
                        create(
                          userId = userId,
                          expenseId = expenseId,
                          receiptId = Some(rid),
                          amount = amount,
                          date = date,
                          merchantName = normalizedMerchantName,
                          category = category,
                          notes = notes
                        )
                    }
                }
            }
        }
    }
  }

  private def create(
      userId: UUID,
      expenseId: UUID,
      receiptId: Option[UUID],
      amount: BigDecimal,
      date: LocalDate,
      merchantName: Option[String],
      category: Option[String],
      notes: Option[String]
  ): Future[Either[Error, Unit]] =
    for {
      merchantId <- resolveMerchant(userId, merchantName)
      catIdOpt <- resolveCategory(userId, category)
      (expense, splits) = buildExpense(
        userId = userId,
        expenseId = expenseId,
        amount = amount,
        date = date,
        merchantId = merchantId,
        catIdOpt = catIdOpt,
        notes = notes
      )
      // The receipt link commits with the expense so a failure cannot leave an unlinked duplicate behind
      _ <- receiptId match {
        case None => expensesRepository.create(expense, splits)
        case Some(rid) =>
          receiptRepository.confirm(id = rid, userId = userId, expense = expense, splits = splits).map(_ => ())
      }
      _ <- notifyTelegram(
        userId = userId,
        expenseId = expenseId,
        merchantName = merchantName,
        amount = amount,
        date = date,
        category = category
      )
    } yield Right(())

  private def updateExpense(
      userId: UUID,
      existing: Expense,
      amount: BigDecimal,
      date: LocalDate,
      merchantName: Option[String],
      category: Option[String],
      notes: Option[String]
  ): Future[Either[Error, Unit]] =
    for {
      merchantId <- resolveMerchant(userId, merchantName)
      catIdOpt <- resolveCategory(userId, category)
      splits <- buildUpdateSplits(userId = userId, expenseId = existing.id, catIdOpt, amount)
      _ <- expensesRepository
        .update(id = existing.id, userId = userId, amount, date, existing.time, merchantId, notes, splits)
      _ <- notifyTelegram(
        userId = userId,
        expenseId = existing.id,
        merchantName = merchantName,
        amount = amount,
        date = date,
        category = category
      )
    } yield Right(())

  private def validate(
      merchantName: Option[String],
      amount: BigDecimal,
      category: Option[String],
      notes: Option[String]
  ): Either[String, Unit] =
    if (merchantName.exists(_.length > 100)) Left("Merchant name must be 100 characters or less")
    else if (category.exists(_.length > CategoryName.MaxLength))
      Left(s"Category name must be ${CategoryName.MaxLength} characters or less")
    else if (notes.exists(_.length > 500)) Left("Note must be 500 characters or less")
    else if (amount <= 0) Left("Amount must be positive")
    else Right(())

  private def resolveMerchant(userId: UUID, merchantName: Option[String]): Future[Option[UUID]] =
    merchantName match {
      case None => Future.successful(None)
      case Some(name) => merchantsRepository.createPendingIfAbsent(userId, name).map(Some(_))
    }

  private def resolveCategory(userId: UUID, category: Option[String]): Future[Option[UUID]] =
    category match {
      case None => Future.successful(None)
      case Some(name) => categoriesRepository.getOrCreate(userId, name, description = None).map(c => Some(c.id))
    }

  private def buildExpense(
      userId: UUID,
      expenseId: UUID,
      amount: BigDecimal,
      date: LocalDate,
      merchantId: Option[UUID],
      catIdOpt: Option[UUID],
      notes: Option[String]
  ): (Expense.Create, List[ExpenseCategorySplit.Create]) = {
    val now = clock.instant()
    val expense = Expense.Create(
      id = expenseId,
      userId = userId,
      amount = amount,
      date = date,
      time = Some(LocalTime.now(clock)),
      merchantId = merchantId,
      notes = notes,
      createdAt = now,
      updatedAt = now
    )
    val splits = catIdOpt.toList.map { catId =>
      ExpenseCategorySplit.Create(
        id = UuidCreator.getTimeOrderedEpoch(),
        userId = userId,
        expenseId = expenseId,
        categoryId = catId,
        amount
      )
    }
    (expense, splits)
  }

  private def buildUpdateSplits(
      userId: UUID,
      expenseId: UUID,
      catIdOpt: Option[UUID],
      amount: BigDecimal
  ): Future[List[ExpenseCategorySplit.Create]] =
    catIdOpt match {
      case Some(catId) =>
        Future.successful(
          List(
            ExpenseCategorySplit.Create(
              id = UuidCreator.getTimeOrderedEpoch(),
              userId = userId,
              expenseId = expenseId,
              categoryId = catId,
              amount
            )
          )
        )
      case None =>
        expensesRepository.findSplitsByExpenseId(expenseId = expenseId, userId = userId).map { existingSplits =>
          val oldTotal = existingSplits.foldLeft(BigDecimal(0))(_ + _.amount)
          existingSplits.map { s =>
            val newAmount =
              if (oldTotal == 0) s.amount
              else (s.amount / oldTotal * amount).setScale(2, BigDecimal.RoundingMode.HALF_UP)
            ExpenseCategorySplit.Create(
              id = UuidCreator.getTimeOrderedEpoch(),
              userId = userId,
              expenseId = expenseId,
              categoryId = s.categoryId,
              newAmount
            )
          }
        }
    }

  private def notifyTelegram(
      userId: UUID,
      expenseId: UUID,
      merchantName: Option[String],
      amount: BigDecimal,
      date: LocalDate,
      category: Option[String]
  ): Future[Unit] =
    telegramReceiptRepository
      .findByExpenseId(expenseId)
      .flatMap {
        case None => Future.unit
        case Some(tr) =>
          val text =
            "Expense saved: " + (merchantName.toList ++ List(amount.toString, date.toString) ++ category)
              .mkString(" · ")
          val editButton =
            TelegramApi.WebAppButton(
              label = "Edit",
              url = s"${webAppConfig.host}/api/telegram/webapp?expense=$expenseId"
            )
          notifier.showOnReceiptMessage(telegramReceipt = tr, userId = userId, text = text, button = Some(editButton))
      }
      .recover { case e =>
        logger.warn(s"userId=$userId, failed to notify Telegram for expense $expenseId: ${e.getMessage}")
      }
}
