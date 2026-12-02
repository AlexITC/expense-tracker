package net.wiringbits.components.pages

import net.wiringbits.api.models.expenses.CreateExpense
import net.wiringbits.api.models.merchants.GetMerchants
import net.wiringbits.common.ExpenseSplits

import java.util.UUID

/** Builds the category splits a create form sends, shared by the expenses and receipts pages. */
object ExpenseFormSplits {
  def splitsError(amount: BigDecimal, splits: List[BigDecimal]): Option[String] =
    Option.when(!ExpenseSplits.isFullyAllocated(amount, splits))(ExpenseSplits.NotFullyAllocatedError)

  def merchantDefaultSplits(
      merchants: List[GetMerchants.Response.Merchant],
      merchantId: Option[UUID],
      amount: BigDecimal
  ): List[CreateExpense.Split] =
    merchantId
      .flatMap(id => merchants.find(_.id == id))
      .flatMap(_.categoryId)
      .map(catId => List(CreateExpense.Split(catId, amount)))
      .getOrElse(Nil)

  /** Pre-checks [[createSplits]] before any category or merchant is resolved: rows with a category must cover the
    * amount, else the known merchant's default category does.
    */
  def createSplitsError[C](
      amount: BigDecimal,
      splits: List[(Option[C], BigDecimal)],
      merchants: List[GetMerchants.Response.Merchant],
      merchantId: Option[UUID]
  ): Option[String] =
    splitsError(amount, chosenSplits(amount, splits, merchants, merchantId).map(_._2))

  /** Pre-checks the edit form's splits before any category is resolved: rows with a category must cover the amount. */
  def updateSplitsError[C](amount: BigDecimal, splits: List[(Option[C], BigDecimal)]): Option[String] =
    splitsError(amount, withCategory(splits).map(_._2))

  /** The rows that have a category; rows without one are dropped. */
  def withCategory[C](splits: List[(Option[C], BigDecimal)]): List[(C, BigDecimal)] =
    splits.collect { case (Some(c), amt) => c -> amt }

  // The explicit rows (Left), else the known merchant's default category for the full amount (Right).
  private def chosenSplits[C](
      amount: BigDecimal,
      splits: List[(Option[C], BigDecimal)],
      merchants: List[GetMerchants.Response.Merchant],
      merchantId: Option[UUID]
  ): List[(Either[C, UUID], BigDecimal)] = {
    val explicit = withCategory(splits).map { case (c, amt) => Left(c) -> amt }
    if (explicit.nonEmpty) explicit
    else merchantDefaultSplits(merchants, merchantId, amount).map(s => Right(s.categoryId) -> s.amount)
  }

  /** The splits a create form sends: rows with no category are dropped, then the explicit splits are sent, else the
    * merchant's default category for the full amount. Fails when they don't cover the amount exactly.
    */
  def createSplits(
      amount: BigDecimal,
      splits: List[(Option[UUID], BigDecimal)],
      merchants: List[GetMerchants.Response.Merchant],
      merchantId: Option[UUID]
  ): Either[String, List[CreateExpense.Split]] = {
    val result = chosenSplits(amount, splits, merchants, merchantId).map { case (c, amt) =>
      CreateExpense.Split(c.merge, amt)
    }
    splitsError(amount, result.map(_.amount)).toLeft(result)
  }
}
