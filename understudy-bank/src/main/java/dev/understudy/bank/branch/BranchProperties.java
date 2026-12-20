package dev.understudy.bank.branch;

import java.nio.file.Path;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * @param bank address of the bank's API
 * @param register file with the HMDA register, as CSV
 * @param lender legal entity identifier of the lender whose applications are sent
 * @param seed order in which the applications arrive
 */
@ConfigurationProperties("branch")
public record BranchProperties(String bank, Path register, String lender, long seed) {}
