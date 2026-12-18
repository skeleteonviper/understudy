package dev.understudy.demo;

/**
 * The claims team's unwritten triage policy: the "ground truth" Understudy has to rediscover
 * from observed decisions alone.
 *
 * <ul>
 *   <li>INVESTIGATE if the amount is above 20,000 or the customer has 3 or more prior claims;
 *   <li>otherwise FAST_TRACK small glass claims (below 2,000) and modest gold-tier claims (below
 *       5,000);
 *   <li>otherwise STANDARD.
 * </ul>
 *
 * <p>With {@code drift} enabled the team has quietly adopted a new rule: claims on policies
 * younger than 3 months are also investigated. A model trained before the change no longer
 * agrees with the team, which is how the demo shows Understudy demoting a graduated decision.
 *
 * <p>This class is a pure function of the claim; human inconsistency is modelled separately in
 * {@link ClaimsTeam}.
 *
 * @param drift whether the new "young policy" rule is in force
 */
record ClaimsTeamPolicy(boolean drift) {

  static final double INVESTIGATION_AMOUNT = 20_000;
  static final int INVESTIGATION_PRIOR_CLAIMS = 3;
  static final double GLASS_FAST_TRACK_LIMIT = 2_000;
  static final double GOLD_FAST_TRACK_LIMIT = 5_000;
  static final int YOUNG_POLICY_MONTHS = 3;

  /** The decision the team's policy prescribes for this claim. */
  TriageDecision decide(Claim claim) {
    if (claim.claimAmount() > INVESTIGATION_AMOUNT
        || claim.priorClaims() >= INVESTIGATION_PRIOR_CLAIMS
        || (drift && claim.policyAgeMonths() < YOUNG_POLICY_MONTHS)) {
      return TriageDecision.INVESTIGATE;
    }
    if ((claim.claimType() == ClaimType.GLASS && claim.claimAmount() < GLASS_FAST_TRACK_LIMIT)
        || (claim.customerTier() == CustomerTier.GOLD
            && claim.claimAmount() < GOLD_FAST_TRACK_LIMIT)) {
      return TriageDecision.FAST_TRACK;
    }
    return TriageDecision.STANDARD;
  }
}
