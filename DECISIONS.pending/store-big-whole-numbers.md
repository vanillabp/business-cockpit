### A whole number beyond the range of a `long` is stored as a `Decimal128` - supersedes the last section of decision 130

Decision 130 counts a `BigInteger` among the values MongoDB cannot store, and says that the cockpit
does not turn a `BigInteger` into another type. Jackson makes a `BigInteger` of a whole number of a
JSON body beyond the range of a `long`, so such a report over REST was refused with 422.

The cockpit now writes a `BigInteger` as a `Decimal128` (`BigIntegerWriteConverter`), the type it
already writes a `BigDecimal` as. A `Decimal128` keeps 34 digits, so a whole number of up to 34
digits is stored with all its digits. It is not rounded. A whole number with more digits makes the
`Decimal128` throw, and the report is refused with 422 as before, because it fails every time.

There is no reading half. The stored value comes back as a `BigDecimal` without fraction digits, and
the GUI API writes it to JSON with the same digits. A report over Kafka carries every number as a
decimal already, so it is not touched by this.

The rest of decision 130 stays: a decimal number with more than 34 digits, or with an exponent out of
the range of a `Decimal128`, is refused and not rounded.

Where this decision is referred to:

- `BigIntegerWriteConverter` and `OutcomeOfStoring`, which say it in their own words.
- decision 130, whose last section "What stays as it was" gets "superseded by decision <n>" for the
  sentence about the `BigInteger` when this entry is numbered.

