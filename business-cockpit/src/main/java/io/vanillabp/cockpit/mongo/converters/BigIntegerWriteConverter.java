package io.vanillabp.cockpit.mongo.converters;

import java.math.BigDecimal;
import java.math.BigInteger;

import org.bson.types.Decimal128;
import org.springframework.core.convert.converter.Converter;
import org.springframework.data.convert.WritingConverter;

import com.mongodb.lang.NonNull;

/**
 * Writes a {@link BigInteger} to MongoDB as {@link Decimal128}. Jackson makes a {@code BigInteger}
 * of a whole number in a JSON body which does not fit into a {@code long}, and the driver of
 * MongoDB has no codec for it.
 * <p>
 * A {@code Decimal128} keeps 34 digits, and zeros at the end go into its exponent. A number which
 * needs more digits makes {@link Decimal128} throw a {@link NumberFormatException} instead of
 * rounding it, so such a report is refused as before. There is no reading half: the stored value is
 * read back like any other {@code Decimal128}, as a decimal number without fraction digits.
 */
@WritingConverter
public class BigIntegerWriteConverter implements Converter<BigInteger, Decimal128> {

  /**
   * Creates the converter.
   */
  public BigIntegerWriteConverter() {
  }

  @Override
  public Decimal128 convert(
      @NonNull BigInteger source) {
    return new Decimal128(new BigDecimal(source));
  }

}
