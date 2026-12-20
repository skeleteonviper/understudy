package dev.understudy.bank;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;

/**
 * What a customer applies with. There is no name, age, sex, ethnicity or address here on purpose: none of them may
 * play a part in the decision, so neither the process nor Understudy ever gets to see them.
 *
 * @param income yearly income in thousands; may follow later
 * @param incomeWaived whether the bank decides without the income, as for some business loans
 * @param debtRatio percentage of the income that goes into debt, as in the credit file
 * @param loanToValue all loans on the property as a percentage of its value
 */
public record LoanApplication(
    @NotBlank @Size(max = 64) String id,
    @NotNull @Positive BigDecimal amount,
    BigDecimal income,
    boolean incomeWaived,
    Integer debtRatio,
    BigDecimal loanToValue,
    @NotBlank @Size(max = 32) String purpose,
    @NotBlank @Size(max = 32) String occupancy,
    boolean firstLien,
    boolean creditLine) {}
