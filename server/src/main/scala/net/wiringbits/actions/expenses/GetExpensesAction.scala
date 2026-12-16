package net.wiringbits.actions.expenses

import io.scalaland.chimney.dsl.*
import net.wiringbits.api.models.expenses.GetExpenses
import net.wiringbits.repositories.{BankStatementRepository, ExpensesRepository, MerchantsRepository, ReceiptRepository}
import net.wiringbits.repositories.models.{BankAccountAlias, BankStatementRow, BankStatementView}

import java.time.LocalDate
import java.util.UUID
import javax.inject.Inject
import scala.concurrent.{ExecutionContext, Future}

class GetExpensesAction @Inject() (
    expensesRepository: ExpensesRepository,
    merchantsRepository: MerchantsRepository,
    receiptRepository: ReceiptRepository,
    bankStatementRepository: BankStatementRepository
)(implicit ec: ExecutionContext) {

  def apply(
      userId: UUID,
      from: Option[LocalDate],
      to: Option[LocalDate],
      unlinkedOnly: Boolean
  ): Future[GetExpenses.Response] = {
    for {
      expenses <- expensesRepository.all(userId, from = from, to = to, unlinkedOnly)
      merchants <- merchantsRepository.all(userId)
      splits <- expensesRepository.allSplits(userId)
      receipts <- receiptRepository.all(userId)
      rows <- bankStatementRepository.allRows(userId)
      statements <- bankStatementRepository.all(userId)
      aliases <- bankStatementRepository.listAccountAliases(userId)
    } yield {
      val merchantById = merchants.map(m => m.id -> m.name).toMap
      val splitsByExpenseId = splits.groupBy(_.expenseId)
      val receiptIdsByExpenseId = receipts
        .flatMap(r => r.expenseId.map(eid => eid -> r.id))
        .groupBy(_._1)
        .view
        .mapValues(_.map(_._2))
        .toMap
      val rowIdsByExpenseId = rows
        .flatMap(r => r.expenseId.map(eid => eid -> r.id))
        .groupBy(_._1)
        .view
        .mapValues(_.map(_._2))
        .toMap
      val statementById = statements.map(s => s.id -> s).toMap
      val aliasByKey = aliases.map(a => a.transformInto[BankAccountAlias.Key] -> a.alias).toMap
      // A unique constraint on bank_statement_row.expense_id means an expense links to at most one row.
      val rowByExpenseId = rows.flatMap(r => r.expenseId.map(_ -> r)).toMap
      def bankSource(expenseId: UUID): Option[String] = for {
        row <- rowByExpenseId.get(expenseId)
        stmt <- statementById.get(row.bankStatementId)
      } yield GetExpensesAction.sourceLabel(row, stmt, aliasByKey.get(stmt.transformInto[BankAccountAlias.Key]))
      val data = expenses.map { expense =>
        val expSplits = splitsByExpenseId.getOrElse(expense.id, Nil).map { s =>
          GetExpenses.Response.Split(id = s.id, categoryId = s.categoryId, amount = s.amount)
        }
        GetExpenses.Response.Expense(
          id = expense.id,
          amount = expense.amount,
          date = expense.date,
          time = expense.time,
          merchantId = expense.merchantId,
          merchantName = expense.merchantId.flatMap(merchantById.get),
          notes = expense.notes,
          splits = expSplits,
          createdAt = expense.createdAt,
          receiptIds = receiptIdsByExpenseId.getOrElse(expense.id, Nil),
          rowIds = rowIdsByExpenseId.getOrElse(expense.id, Nil),
          bankSource = bankSource(expense.id)
        )
      }
      GetExpenses.Response(data = data)
    }
  }
}

object GetExpensesAction {

  /** "<account> · <row description>", where the account is its alias when set, else bank name and last4. */
  def sourceLabel(row: BankStatementRow, stmt: BankStatementView, alias: Option[String]): String = {
    val account = alias.filter(_.nonEmpty).getOrElse(s"${stmt.bankName} ••••${stmt.accountLast4}")
    s"$account · ${row.description}"
  }
}
