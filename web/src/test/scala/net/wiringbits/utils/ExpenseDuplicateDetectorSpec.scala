package net.wiringbits.utils

import net.wiringbits.api.models.expenses.{GetExpenses, MergeShape}
import net.wiringbits.utils.ExpenseDuplicateDetector.{Candidate, Shape, Tier}
import org.scalatest.matchers.must.Matchers.*
import org.scalatest.wordspec.AnyWordSpec

import java.time.{Instant, LocalDate}
import java.util.UUID

class ExpenseDuplicateDetectorSpec extends AnyWordSpec {

  private val baseDate = LocalDate.of(2024, 3, 15)
  private val window = ReconciliationMatcher.MaxDateDifferenceDays

  private def expense(
      amount: BigDecimal = BigDecimal("10.00"),
      date: LocalDate = baseDate,
      merchantId: Option[UUID] = None,
      hasRow: Boolean = false,
      hasReceipt: Boolean = false
  ): GetExpenses.Response.Expense =
    GetExpenses.Response.Expense(
      id = UUID.randomUUID(),
      amount = amount,
      date = date,
      time = None,
      merchantId = merchantId,
      merchantName = None,
      notes = None,
      splits = Nil,
      createdAt = Instant.now(),
      receiptIds = if (hasReceipt) List(UUID.randomUUID()) else Nil,
      rowIds = if (hasRow) List(UUID.randomUUID()) else Nil,
      bankSource = None
    )

  private def survivor(
      amount: BigDecimal = BigDecimal("10.00"),
      date: LocalDate = baseDate,
      merchantId: Option[UUID] = None
  ) = expense(amount, date, merchantId, hasRow = true)

  private def loser(
      amount: BigDecimal = BigDecimal("10.00"),
      date: LocalDate = baseDate,
      merchantId: Option[UUID] = None
  ) = expense(amount, date, merchantId, hasReceipt = true)

  private def orphan(
      amount: BigDecimal = BigDecimal("10.00"),
      date: LocalDate = baseDate,
      merchantId: Option[UUID] = None
  ) = expense(amount, date, merchantId)

  "detect" should {
    "mark a pair with the same merchant as Strong" in {
      val merchantId = Some(UUID.randomUUID())
      val s = survivor(merchantId = merchantId)
      val l = loser(merchantId = merchantId)
      ExpenseDuplicateDetector.detect(List(s, l)) must be(
        List(Candidate(s, l, Shape.Receipt(l.receiptIds.head), Tier.Strong, ambiguous = false))
      )
    }

    "mark a pair with different merchants as Weak" in {
      val s = survivor(merchantId = Some(UUID.randomUUID()))
      val l = loser(merchantId = Some(UUID.randomUUID()))
      ExpenseDuplicateDetector.detect(List(s, l)) must be(
        List(Candidate(s, l, Shape.Receipt(l.receiptIds.head), Tier.Weak, ambiguous = false))
      )
    }

    "mark a pair where only one side has a merchant as Weak" in {
      val s = survivor(merchantId = Some(UUID.randomUUID()))
      val l = loser()
      ExpenseDuplicateDetector.detect(List(s, l)) must be(
        List(Candidate(s, l, Shape.Receipt(l.receiptIds.head), Tier.Weak, ambiguous = false))
      )
    }

    "mark a pair where both merchants are None as Weak" in {
      val s = survivor()
      val l = loser()
      ExpenseDuplicateDetector.detect(List(s, l)) must be(
        List(Candidate(s, l, Shape.Receipt(l.receiptIds.head), Tier.Weak, ambiguous = false))
      )
    }

    "require the exact amount" in {
      val s = survivor(amount = BigDecimal("10.00"))
      val l = loser(amount = BigDecimal("10.01"))
      ExpenseDuplicateDetector.detect(List(s, l)) must be(Nil)
    }

    "match a date difference of 0 days" in {
      val s = survivor()
      val l = loser()
      ExpenseDuplicateDetector.detect(List(s, l)).map(_.loser) must be(List(l))
    }

    "match a date difference of exactly MaxDateDifferenceDays in both directions" in {
      val s = survivor()
      val before = loser(date = baseDate.minusDays(window))
      val after = loser(date = baseDate.plusDays(window))
      ExpenseDuplicateDetector.detect(List(s, before, after)).map(_.loser).toSet must be(Set(before, after))
    }

    "exclude a date difference of MaxDateDifferenceDays + 1 in both directions" in {
      val s = survivor()
      val before = loser(date = baseDate.minusDays(window + 1))
      val after = loser(date = baseDate.plusDays(window + 1))
      ExpenseDuplicateDetector.detect(List(s, before, after)) must be(Nil)
    }

    "exclude pairs where both expenses have a row" in {
      val a = expense(hasRow = true)
      val b = expense(hasRow = true, hasReceipt = true)
      ExpenseDuplicateDetector.detect(List(a, b)) must be(Nil)
    }

    "exclude pairs where neither expense has a row" in {
      val a = expense()
      val b = expense(hasReceipt = true)
      ExpenseDuplicateDetector.detect(List(a, b)) must be(Nil)
    }

    "assign the survivor to the expense with a row regardless of input order" in {
      val s = survivor()
      val l = loser()
      val expected = List(Candidate(s, l, Shape.Receipt(l.receiptIds.head), Tier.Weak, ambiguous = false))
      ExpenseDuplicateDetector.detect(List(s, l)) must be(expected)
      ExpenseDuplicateDetector.detect(List(l, s)) must be(expected)
    }

    "carry the loser's first receipt id" in {
      val s = survivor()
      val receiptId = UUID.randomUUID()
      val l = loser().copy(receiptIds = List(receiptId, UUID.randomUUID()))
      ExpenseDuplicateDetector.detect(List(s, l)).map(_.shape) must be(List(Shape.Receipt(receiptId)))
    }

    "pair a survivor that already has a receipt with a receipt loser as receipt-on-both" in {
      val s = expense(hasRow = true, hasReceipt = true)
      val l = loser()
      ExpenseDuplicateDetector.detect(List(s, l)) must be(
        List(
          Candidate(s, l, Shape.ReceiptOnBoth(s.receiptIds.head, l.receiptIds.head), Tier.Weak, ambiguous = false)
        )
      )
    }

    "mark a receipt-on-both pair with the same merchant as Strong" in {
      val merchantId = Some(UUID.randomUUID())
      val s = expense(merchantId = merchantId, hasRow = true, hasReceipt = true)
      val l = loser(merchantId = merchantId)
      ExpenseDuplicateDetector.detect(List(s, l)) must be(
        List(
          Candidate(s, l, Shape.ReceiptOnBoth(s.receiptIds.head, l.receiptIds.head), Tier.Strong, ambiguous = false)
        )
      )
    }

    "require the exact amount for receipt-on-both pairs" in {
      val s = expense(amount = BigDecimal("10.00"), hasRow = true, hasReceipt = true)
      val l = loser(amount = BigDecimal("10.01"))
      ExpenseDuplicateDetector.detect(List(s, l)) must be(Nil)
    }

    "match receipt-on-both pairs within MaxDateDifferenceDays and exclude them outside it" in {
      val s = expense(hasRow = true, hasReceipt = true)
      val inside = loser(date = baseDate.plusDays(window))
      val before = loser(date = baseDate.minusDays(window + 1))
      val after = loser(date = baseDate.plusDays(window + 1))
      ExpenseDuplicateDetector.detect(List(s, inside, before, after)).map(_.loser) must be(List(inside))
    }

    "flag a loser matching both a receipt-free survivor and a survivor with a receipt as ambiguous" in {
      val free = survivor()
      val withReceipt = expense(hasRow = true, hasReceipt = true)
      val l = loser()
      ExpenseDuplicateDetector.detect(List(free, withReceipt, l)).toSet must be(
        Set(
          Candidate(free, l, Shape.Receipt(l.receiptIds.head), Tier.Weak, ambiguous = true),
          Candidate(
            withReceipt,
            l,
            Shape.ReceiptOnBoth(withReceipt.receiptIds.head, l.receiptIds.head),
            Tier.Weak,
            ambiguous = true
          )
        )
      )
    }

    "flag a survivor with a receipt matching both an orphan and a receipt loser as ambiguous" in {
      val s = expense(hasRow = true, hasReceipt = true)
      val o = orphan()
      val l = loser()
      ExpenseDuplicateDetector.detect(List(s, o, l)).toSet must be(
        Set(
          Candidate(s, o, Shape.Orphan, Tier.Weak, ambiguous = true),
          Candidate(s, l, Shape.ReceiptOnBoth(s.receiptIds.head, l.receiptIds.head), Tier.Weak, ambiguous = true)
        )
      )
    }

    "pair an orphan with the same merchant as Strong, without a receipt id" in {
      val merchantId = Some(UUID.randomUUID())
      val s = survivor(merchantId = merchantId)
      val o = orphan(merchantId = merchantId)
      ExpenseDuplicateDetector.detect(List(s, o)) must be(
        List(Candidate(s, o, Shape.Orphan, Tier.Strong, ambiguous = false))
      )
    }

    "pair an orphan with a different merchant as Weak" in {
      val s = survivor(merchantId = Some(UUID.randomUUID()))
      val o = orphan(merchantId = Some(UUID.randomUUID()))
      ExpenseDuplicateDetector.detect(List(s, o)) must be(
        List(Candidate(s, o, Shape.Orphan, Tier.Weak, ambiguous = false))
      )
    }

    "require the exact amount for orphans" in {
      val s = survivor(amount = BigDecimal("10.00"))
      val o = orphan(amount = BigDecimal("10.01"))
      ExpenseDuplicateDetector.detect(List(s, o)) must be(Nil)
    }

    "match orphans within MaxDateDifferenceDays and exclude them outside it" in {
      val s = survivor()
      val inside = orphan(date = baseDate.minusDays(window))
      val before = orphan(date = baseDate.minusDays(window + 1))
      val after = orphan(date = baseDate.plusDays(window + 1))
      ExpenseDuplicateDetector.detect(List(s, inside, before, after)).map(_.loser) must be(List(inside))
    }

    "pair an orphan with a survivor that already has a receipt" in {
      val s = expense(hasRow = true, hasReceipt = true)
      val o = orphan()
      ExpenseDuplicateDetector.detect(List(s, o)) must be(
        List(Candidate(s, o, Shape.Orphan, Tier.Weak, ambiguous = false))
      )
    }

    "not pair two expenses without a row" in {
      val o = orphan()
      val l = loser()
      ExpenseDuplicateDetector.detect(List(o, l)) must be(Nil)
    }

    "flag a survivor matching both an orphan and a receipt loser as ambiguous" in {
      val s = survivor()
      val o = orphan()
      val l = loser()
      ExpenseDuplicateDetector.detect(List(s, o, l)).toSet must be(
        Set(
          Candidate(s, l, Shape.Receipt(l.receiptIds.head), Tier.Weak, ambiguous = true),
          Candidate(s, o, Shape.Orphan, Tier.Weak, ambiguous = true)
        )
      )
    }

    "order by survivor date descending, then survivor id, then loser id" in {
      val older = survivor(date = baseDate.minusDays(10))
      val newer = survivor()
      val olderLoser = loser(date = older.date)
      val newerLosers = List(loser(), loser())

      val result = ExpenseDuplicateDetector.detect(olderLoser :: older :: newerLosers ::: List(newer))
      result.map(c => (c.survivor, c.loser)) must be(
        newerLosers.sortBy(_.id.toString).map(newer -> _) :+ (older -> olderLoser)
      )
    }

    "return a candidate for each loser and flag them ambiguous when one survivor matches several losers" in {
      val merchantId = Some(UUID.randomUUID())
      val s = survivor(merchantId = merchantId)
      val strong = loser(merchantId = merchantId)
      val weak = loser(date = baseDate.plusDays(1))

      ExpenseDuplicateDetector.detect(List(s, strong, weak)).toSet must be(
        Set(
          Candidate(s, strong, Shape.Receipt(strong.receiptIds.head), Tier.Strong, ambiguous = true),
          Candidate(s, weak, Shape.Receipt(weak.receiptIds.head), Tier.Weak, ambiguous = true)
        )
      )
    }

    "return a candidate for each survivor and flag them ambiguous when one loser matches several survivors" in {
      val s1 = survivor()
      val s2 = survivor(date = baseDate.plusDays(2))
      val l = loser()

      ExpenseDuplicateDetector.detect(List(s1, s2, l)) must be(
        List(
          Candidate(s2, l, Shape.Receipt(l.receiptIds.head), Tier.Weak, ambiguous = true),
          Candidate(s1, l, Shape.Receipt(l.receiptIds.head), Tier.Weak, ambiguous = true)
        )
      )
    }

    "flag every pair ambiguous when two survivors and two losers all match" in {
      val merchantId = Some(UUID.randomUUID())
      val a = survivor(merchantId = merchantId)
      val b = survivor(date = baseDate.plusDays(1), merchantId = merchantId)
      val l1 = loser(merchantId = merchantId)
      val l2 = loser(date = baseDate.plusDays(1), merchantId = merchantId)

      val result = ExpenseDuplicateDetector.detect(List(a, b, l1, l2))
      result.map(c => (c.survivor, c.loser)).toSet must be(Set(a -> l1, a -> l2, b -> l1, b -> l2))
      result.forall(c => c.tier == Tier.Strong && c.ambiguous) must be(true)
    }

    "not flag disjoint pairs as ambiguous" in {
      val s1 = survivor()
      val l1 = loser()
      val s2 = survivor(amount = BigDecimal("20.00"))
      val l2 = loser(amount = BigDecimal("20.00"))

      ExpenseDuplicateDetector.detect(List(s1, l1, s2, l2)).map(_.ambiguous) must be(List(false, false))
    }
  }

  "isBulkEligible" should {
    val strong = Candidate(survivor(), orphan(), Shape.Orphan, Tier.Strong, ambiguous = false)

    "accept a Strong unambiguous candidate" in {
      ExpenseDuplicateDetector.isBulkEligible(strong) must be(true)
    }

    "reject a Weak candidate" in {
      ExpenseDuplicateDetector.isBulkEligible(strong.copy(tier = Tier.Weak)) must be(false)
    }

    "reject an ambiguous candidate" in {
      ExpenseDuplicateDetector.isBulkEligible(strong.copy(ambiguous = true)) must be(false)
    }

    "accept a Strong unambiguous receipt-on-both candidate" in {
      val merchantId = Some(UUID.randomUUID())
      val s = expense(merchantId = merchantId, hasRow = true, hasReceipt = true)
      val l = loser(merchantId = merchantId)
      ExpenseDuplicateDetector.detect(List(s, l)).map(ExpenseDuplicateDetector.isBulkEligible) must be(List(true))
    }
  }

  "mergeShape" should {
    "map a receipt shape to the receipt merge" in {
      ExpenseDuplicateDetector.mergeShape(Shape.Receipt(UUID.randomUUID())) must be(MergeShape.Receipt)
    }

    "map an orphan shape to the orphan merge" in {
      ExpenseDuplicateDetector.mergeShape(Shape.Orphan) must be(MergeShape.Orphan)
    }

    "map a receipt-on-both shape to the receipt-on-both merge" in {
      ExpenseDuplicateDetector.mergeShape(Shape.ReceiptOnBoth(UUID.randomUUID(), UUID.randomUUID())) must be(
        MergeShape.ReceiptOnBoth
      )
    }
  }
}
